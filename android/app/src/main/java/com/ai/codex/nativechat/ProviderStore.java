package com.ai.codex.nativechat;

import static com.ai.codex.nativechat.ProviderProfiles.*;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import android.util.Base64;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;
import org.json.JSONObject;

/** Worker-confined profile catalogue. Login tokens stay with the owning CLI. */
final class ProviderStore {
    private static final String ALIAS = "com.ai.ncode.native.providers.v1";
    private final AtomicFile db;
    private record Sealed(String key, String headers) {
        @Override public String toString() { return "Sealed[private]"; }
    }
    private Map<String, Sealed> encrypted;
    private State state = State.INITIAL;

    ProviderStore(Context context) {
        db = new AtomicFile(new File(context.getNoBackupFilesDir(), "native-providers-v1.json"));
    }

    State load() throws Exception {
        if (!db.getBaseFile().exists()) {
            encrypted = Map.of();
            return state;
        }
        JSONObject root = new JSONObject(new String(db.readFully(), StandardCharsets.UTF_8));
        var entries = new ArrayList<Entry>();
        entries.add(ORIGINAL);
        var keys = new HashMap<String, Sealed>();
        Entry active = ORIGINAL;
        JSONArray rows = root.getJSONArray("entries");
        String selected = root.getString("active");
        for (int i = 0; i < rows.length(); i++) {
            var row = rows.getJSONObject(i);
            // Version 1.0.0.23 had only a sealed API key and a newline-separated model list.
            var specs = new HashMap<String, Spec>();
            var metadata = row.optJSONObject("specs");
            if (metadata != null) {
                var ids = metadata.keys();
                while (ids.hasNext()) {
                    String id = ids.next();
                    var spec = metadata.getJSONObject(id);
                    specs.put(id, new Spec(spec.optString("name", ""), spec.optInt("context", 0),
                            spec.optBoolean("reasoning", false)));
                }
            }
            String headers = row.isNull("sealedHeaders") ? null : row.getString("sealedHeaders");
            var item = checked(row.getString("id"), row.getString("name"),
                    row.getString("endpoint"), row.getString("models"), specs, headers != null);
            if (entries.stream().anyMatch(other -> other.id().equals(item.id()))) throw new IOException();
            if (item.api()) keys.put(item.id(), new Sealed(row.getString("sealed"), headers));
            entries.add(item);
            if (item.id().equals(selected)) active = item;
        }
        if (!active.id().equals(selected)) throw new IOException();
        encrypted = Map.copyOf(keys);
        return state = new State(List.copyOf(entries), active, "", false);
    }

    State selectOriginal() throws Exception {
        return write(state.entries(), ORIGINAL, encrypted);
    }

    // A probe may target a saved inactive channel or an unsaved edit. Never borrow credentials
    // from another channel or decrypt an old endpoint's secrets after a URL change.
    ProviderSecrets resolve(Entry old, String endpoint, ProviderSecrets supplied) throws Exception {
        String target = ProviderProfiles.endpoint(endpoint);
        if (old != null && (!old.api() || !old.equals(state.find(old.id()))))
            throw new IllegalArgumentException("渠道已更新，请重新打开");
        boolean same = old != null && target.equals(old.endpoint());
        String token = supplied.key();
        Map<String, String> headers = supplied.headers();
        if (!same) {
            if (token.isEmpty()) throw new IllegalArgumentException("新增渠道或更改地址时请填写新的 API Key");
            if (headers == null) headers = Map.of();
        } else {
            Sealed saved = encrypted.get(old.id());
            if (saved == null) throw new IOException();
            if (token.isEmpty()) token = unseal(old, saved.key(), false);
            if (headers == null) headers = saved.headers() == null
                    ? Map.of() : ProviderSecrets.parse(unseal(old, saved.headers(), true));
        }
        if (!validKey(token)) throw new IllegalArgumentException("请重新填写 API Key");
        return new ProviderSecrets(token, headers);
    }

    State update(Action action, Entry requested, ProviderSecrets supplied, CodexAccount.State account) throws Exception {
        if (encrypted == null) throw new IOException();
        var entries = new ArrayList<>(state.entries());
        var keys = new HashMap<>(encrypted);
        var old = state.find(requested.id());
        Entry active = state.active();
        if (action != Action.SAVE && action != Action.SAVE_AND_USE && !requested.equals(old)) throw new IOException();
        switch (action) {
            case USE -> active = old;
            case REMOVE -> {
                if (old.primary() || (!old.api() && (!old.equals(active) || !account.loaded()
                        || account.reading() || account.signedIn() || account.login() != null)))
                    throw new IOException();
                entries.remove(old);
                keys.remove(old.id());
                if (active.equals(old)) active = ORIGINAL;
            }
            case SAVE, SAVE_AND_USE -> {
                Entry entry = checked(requested.id(), requested.label(), requested.endpoint(),
                        String.join("\n", requested.modelIds()), requested.specs(), false);
                if (old != null && old.api() != entry.api()) throw new IOException();
                if (entry.api()) {
                    var resolved = resolve(old, entry.endpoint(), supplied);
                    boolean hasHeaders = !resolved.headers().isEmpty();
                    entry = new Entry(entry.id(), entry.label(), entry.endpoint(), entry.modelIds(),
                            entry.specs(), hasHeaders);
                    String sealedKey = supplied.key().isEmpty() ? keys.get(entry.id()).key()
                            : seal(entry, resolved.key(), false);
                    String sealedHeaders = null;
                    if (hasHeaders) {
                        if (supplied.headers() == null) sealedHeaders = keys.get(entry.id()).headers();
                        else {
                            var text = new StringBuilder();
                            resolved.headers().forEach((k, v) -> text.append(k).append(':').append(v).append('\n'));
                            sealedHeaders = seal(entry, text.toString(), true);
                        }
                    }
                    keys.put(entry.id(), new Sealed(sealedKey, sealedHeaders));
                }
                if (old != null) entries.set(entries.indexOf(old), entry);
                else entries.add(entry);
                if (action == Action.SAVE_AND_USE || active.equals(old) || (old == null && !entry.api())) active = entry;
            }
        }
        return write(List.copyOf(entries), active, keys);
    }

    private State write(List<Entry> entries, Entry selected, Map<String, Sealed> keys) throws Exception {
        if (keys == null) throw new IOException();
        var rows = new JSONArray();
        for (var entry : entries) {
            if (entry.primary()) continue;
            var specs = new JSONObject();
            for (var config : entry.specs().entrySet()) {
                Spec spec = config.getValue();
                specs.put(config.getKey(), Protocol.object("name", spec.name(), "context", spec.context(),
                        "reasoning", spec.reasoning()));
            }
            var row = Protocol.object("id", entry.id(), "name", entry.label(), "endpoint", entry.endpoint(),
                    "models", String.join("\n", entry.modelIds()), "specs", specs);
            if (entry.api()) {
                Sealed sealed = keys.get(entry.id());
                if (sealed == null || entry.hasHeaders() != (sealed.headers() != null)) throw new IOException();
                row.put("sealed", sealed.key());
                if (entry.hasHeaders()) row.put("sealedHeaders", sealed.headers());
            }
            rows.put(row);
        }
        byte[] bytes = Protocol.object("active", selected.id(), "entries", rows)
                .toString().getBytes(StandardCharsets.UTF_8);
        var out = db.startWrite();
        try {
            out.write(bytes);
            db.finishWrite(out);
        } catch (Exception failure) {
            db.failWrite(out);
            throw failure;
        }
        encrypted = Map.copyOf(keys);
        return state = new State(entries, selected, "", false);
    }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) return (SecretKey) store.getKey(ALIAS, null);
        if (!create) throw new IOException();
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build());
        return generator.generateKey();
    }

    private static byte[] identity(Entry entry, boolean headers) {
        // Keep the original key AAD for compatibility. Header ciphertext is never valid as an API key.
        return ((headers ? "v1:headers\n" : "v1\n") + entry.id() + "\n" + entry.endpoint())
                .getBytes(StandardCharsets.UTF_8);
    }

    private static String seal(Entry entry, String token, boolean headers) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(true));
        cipher.updateAAD(identity(entry, headers));
        byte[] raw = token.getBytes(StandardCharsets.US_ASCII);
        try {
            return Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + "."
                    + Base64.encodeToString(cipher.doFinal(raw), Base64.NO_WRAP);
        } finally { Arrays.fill(raw, (byte) 0); }
    }

    private static String unseal(Entry entry, String sealed, boolean headers) throws Exception {
        var parts = sealed.split("\\.", -1);
        if (parts.length != 2) throw new IOException();
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
        cipher.updateAAD(identity(entry, headers));
        byte[] raw = cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP));
        try { return new String(raw, StandardCharsets.US_ASCII); }
        finally { Arrays.fill(raw, (byte) 0); }
    }
}
