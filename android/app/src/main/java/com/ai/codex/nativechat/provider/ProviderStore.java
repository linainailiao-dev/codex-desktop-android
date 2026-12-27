package com.ai.codex.nativechat.provider;

import com.ai.codex.nativechat.transport.Protocol;

import static com.ai.codex.nativechat.provider.ProviderProfiles.*;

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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;
import org.json.JSONObject;

/** Worker-confined profile catalogue. Login tokens stay with the owning CLI. */
public final class ProviderStore {
    private static final String ALIAS = "com.ai.ncode.native.providers.v1";
    private final AtomicFile db;
    private final Context app;
    private record Sealed(String key, String headers) {
        @Override public String toString() { return "Sealed[private]"; }
    }
    private Map<String, Sealed> encrypted;
    private State state = State.INITIAL;
    private Set<String> pendingDeletes = Set.of();

    public ProviderStore(Context context) {
        app = context.getApplicationContext();
        db = new AtomicFile(new File(context.getNoBackupFilesDir(), "native-providers-v1.json"));
    }

    public State load() throws Exception {
        if (!db.getBaseFile().exists()) {
            encrypted = Map.of();
            return state;
        }
        JSONObject root = new JSONObject(new String(db.readFully(), StandardCharsets.UTF_8));
        var entries = new ArrayList<Entry>();
        var contexts = new HashMap<String, Spec>();
        var primaryContexts = root.optJSONObject("primaryContexts");
        if (primaryContexts != null) {
            for (var names = primaryContexts.keys(); names.hasNext();) {
                String model = names.next();
                contexts.put(model, new Spec("", primaryContexts.getInt(model), false));
            }
        }
        var primaryEfforts = root.optJSONObject("primaryEfforts");
        if (primaryEfforts != null) {
            for (var names = primaryEfforts.keys(); names.hasNext();) {
                String model = names.next();
                int context = contexts.getOrDefault(model, Spec.DEFAULT).context();
                contexts.put(model, new Spec("", context, false, List.of(), "", primaryEfforts.optString(model, "")));
            }
        }
        var original = checked(PRIMARY, ORIGINAL.label(), "", "", contexts, false);
        entries.add(original);
        var keys = new HashMap<String, Sealed>();
        Entry active = original;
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
                    var efforts = new ArrayList<String>();
                    var saved = spec.optJSONArray("efforts");
                    for (int j = 0; saved != null && j < Math.min(16, saved.length()); j++) {
                        String level = saved.optString(j, "");
                        if (level.matches("[a-z0-9_-]{1,32}") && !efforts.contains(level)) efforts.add(level);
                    }
                    specs.put(id, new Spec(spec.optString("name", ""), spec.optInt("context", 0),
                            spec.optBoolean("reasoning", false), efforts, spec.optString("defaultEffort", ""),
                            spec.optString("preferredEffort", "")));
                }
            }
            String headers = row.isNull("sealedHeaders") ? null : row.getString("sealedHeaders");
            var item = checked(row.getString("id"), row.getString("name"),
                    row.getString("endpoint"), row.getString("models"), specs, headers != null,
                    switch (row.optString("gateway", "")) {
                        case "sub2api" -> row.optBoolean("bpsCompatibility", false) ? Gateway.SUB2API_BPS : Gateway.SUB2API;
                        case "bps_direct" -> Gateway.DIRECT_BPS;
                        case "bps_paused" -> Gateway.PAUSED_BPS;
                        default -> Gateway.NONE;
                    });
            if (item.hasBpsGrant()) item = item.expires(row.optLong("bpsExpires", 0));
            for (var other : entries) if (other.id().equals(item.id())) throw new IOException();
            if (item.hasBpsGrant()) keys.put(item.id(), new Sealed(row.getString("sealedBps"), null));
            else if (item.keyed()) keys.put(item.id(), new Sealed(row.getString("sealed"), headers));
            entries.add(item);
            if (item.id().equals(selected)) active = item;
        }
        if (!active.id().equals(selected)) throw new IOException();
        encrypted = Map.copyOf(keys);
        state = new State(List.copyOf(entries), active, "", false);
        var pending = new LinkedHashSet<String>();
        var deleted = root.optJSONArray("pendingDeletes");
        for (int i = 0; deleted != null && i < deleted.length(); i++) {
            String id = deleted.optString(i, "");
            if (id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                    && state.find(id) == null) pending.add(id);
        }
        pendingDeletes = Set.copyOf(pending);
        return state;
    }

    // The deletion marker and removal from the account list commit together. A process exit
    // between that write and private-directory cleanup leaves enough information to retry safely.
    public boolean finishRemovals(ModelSelectionStore selections) {
        if (pendingDeletes.isEmpty()) return true;
        var remaining = new LinkedHashSet<>(pendingDeletes);
        for (String id : pendingDeletes) {
            if (state.find(id) != null) continue;
            try {
                ProviderRuntime.deleteProfile(app, id);
                if (selections.removeChannel(id)) remaining.remove(id);
            } catch (IOException | RuntimeException unavailable) { /* Retry on the next launch. */ }
        }
        if (!remaining.equals(pendingDeletes)) {
            try { write(state.entries(), state.active(), encrypted, remaining); }
            catch (Exception retry) { /* A repeated cleanup of an already removed directory is safe. */ }
        }
        return remaining.isEmpty();
    }

    public State selectOriginal() throws Exception {
        return write(state.entries(), state.find(PRIMARY), encrypted);
    }

    // Called on the engine worker only. A paused grant stays encrypted and scoped to this account.
    public BpsGrant grant(Entry old, ProviderSecrets supplied) throws Exception {
        if (old != null && (old.primary() || old.keyed() || !old.equals(state.find(old.id()))))
            throw new BpsGrant.Problem(BpsGrant.MISMATCH);
        BpsGrant replacement = supplied.grant();
        BpsGrant saved = null;
        if (old != null && old.hasBpsGrant()) {
            saved = BpsGrant.restore(unseal(old, encrypted.get(old.id()).key(), false));
            if (replacement != null) saved.sameAccount(replacement);
        }
        BpsGrant selected = replacement == null ? saved : replacement;
        var login = supplied.login();
        if (login != null && login.free()) throw new BpsGrant.Problem(BpsGrant.FREE);
        String json = login == null ? "" : login.json();
        if (old != null && (selected == null || replacement != null || !old.direct()))
            json = ProviderRuntime.readLogin(app, old);
        if (!json.isBlank()) {
            BpsGrant nativeGrant = BpsGrant.login(json);
            if (selected == null) selected = nativeGrant;
            else {
                nativeGrant.sameAccount(selected);
                if (replacement == null && !BpsGrant.EXCEL.equals(selected.client())
                        && nativeGrant.expiry() > selected.expiry()) selected = nativeGrant;
            }
        }
        if (selected == null) throw new BpsGrant.Problem(BpsGrant.NEED);
        return selected;
    }

    // A probe may target a saved inactive channel or an unsaved edit. Never borrow credentials
    // from another channel or decrypt an old endpoint's secrets after a URL change.
    public ProviderSecrets resolve(Entry old, String endpoint, ProviderSecrets supplied) throws Exception {
        String target = ProviderProfiles.endpoint(endpoint);
        if (old != null && (!old.keyed() || !old.equals(state.find(old.id()))))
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

    public State update(Action action, Entry requested, ProviderSecrets supplied, boolean mayActivate) throws Exception {
        if (encrypted == null) throw new IOException();
        var entries = new ArrayList<>(state.entries());
        var keys = new HashMap<>(encrypted);
        var old = state.find(requested.id());
        var pending = new LinkedHashSet<>(pendingDeletes);
        if (pending.contains(requested.id())) throw new IOException();
        Entry active = state.active();
        if (supplied.login() != null && (action != Action.SAVE || requested.keyed() || requested.primary() || old != null))
            throw new IOException();
        if (supplied.grant() != null && !requested.hasBpsGrant()) throw new IOException();
        if ((action == Action.USE || action == Action.REMOVE) && !requested.equals(old)) throw new IOException();
        if (!mayActivate && (action == Action.USE || action == Action.REMOVE
                || action == Action.SAVE && active.equals(old))) throw new IOException();
        switch (action) {
            case USE -> active = old;
            case REMOVE -> {
                if (old.primary()) throw new IOException();
                pending.add(old.id());
                entries.remove(old);
                keys.remove(old.id());
                if (active.equals(old)) active = state.find(PRIMARY);
            }
            case SAVE_MODEL, ADD_MODELS -> {
                // Neither operation may replace credentials, change the route, or remove existing IDs.
                if (old == null || !ProviderSecrets.KEEP.equals(supplied)) throw new IOException();
                if (action == Action.ADD_MODELS ? !requested.appendsTo(old)
                        : !old.withSpecs(requested.specs()).equals(requested)) throw new IOException();
                var edited = checked(old.id(), old.label(), old.endpoint(), String.join("\n", requested.modelIds()),
                        requested.specs(), old.hasHeaders(), old.gateway()).expires(old.bpsExpires());
                entries.set(entries.indexOf(old), edited);
                if (active.equals(old)) active = edited;
            }
            case SAVE -> {
                Entry entry = checked(requested.id(), requested.label(), requested.endpoint(),
                        String.join("\n", requested.modelIds()), requested.specs(), false, requested.gateway());
                if (old != null && old.keyed() != entry.keyed()) throw new IOException();
                if (entry.hasBpsGrant()) {
                    if (old == null || !old.hasBpsGrant() || supplied.grant() != null || entry.direct() && !old.direct()) {
                        var grant = grant(old, supplied);
                        if (entry.direct()) grant.check();
                        keys.put(entry.id(), new Sealed(seal(entry, grant.serialize(), false), null));
                        entry = entry.expires(grant.expiry());
                    } else entry = entry.expires(old.bpsExpires());
                } else if (entry.keyed()) {
                    var resolved = resolve(old, entry.endpoint(), supplied);
                    boolean hasHeaders = !resolved.headers().isEmpty();
                    entry = new Entry(entry.id(), entry.label(), entry.endpoint(), entry.modelIds(),
                            entry.specs(), hasHeaders, entry.gateway());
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
                if (old != null && old.hasBpsGrant() && !entry.hasBpsGrant()) keys.remove(entry.id());
                if (old != null) entries.set(entries.indexOf(old), entry);
                else entries.add(entry);
                if (active.equals(old)
                        || (mayActivate && old == null && !entry.api() && !entry.hasBpsGrant() && supplied.login() == null)) active = entry;
            }
        }
        // Importing creates a separate inactive account. Only an explicit switch starts its CLI.
        var authFile = supplied.login() == null ? null : ProviderRuntime.importLogin(app, requested, supplied.login());
        try {
            return write(List.copyOf(entries), active, keys, pending);
        } catch (Exception failure) {
            if (authFile != null) java.nio.file.Files.deleteIfExists(authFile);
            throw failure;
        }
    }

    private State write(List<Entry> entries, Entry selected, Map<String, Sealed> keys) throws Exception {
        return write(entries, selected, keys, pendingDeletes);
    }

    private State write(List<Entry> entries, Entry selected, Map<String, Sealed> keys, Set<String> pending) throws Exception {
        if (keys == null) throw new IOException();
        var rows = new JSONArray();
        var primaryContexts = new JSONObject();
        var primaryEfforts = new JSONObject();
        for (var entry : entries) {
            if (entry.primary()) {
                for (var config : entry.specs().entrySet()) {
                    var spec = config.getValue();
                    if (spec.context() > 0) primaryContexts.put(config.getKey(), spec.context());
                    if (!spec.preferredEffort().isEmpty()) primaryEfforts.put(config.getKey(), spec.preferredEffort());
                }
                continue;
            }
            var specs = new JSONObject();
            for (var config : entry.specs().entrySet()) {
                Spec spec = config.getValue();
                specs.put(config.getKey(), Protocol.object("name", spec.name(), "context", spec.context(),
                        "reasoning", spec.reasoning(), "efforts", new JSONArray(spec.efforts()),
                        "defaultEffort", spec.defaultEffort(), "preferredEffort", spec.preferredEffort()));
            }
            var row = Protocol.object("id", entry.id(), "name", entry.label(), "endpoint", entry.endpoint(),
                    "models", String.join("\n", entry.modelIds()), "specs", specs);
            if (entry.hasBpsGrant()) {
                row.put("gateway", entry.direct() ? "bps_direct" : "bps_paused");
                row.put("sealedBps", keys.get(entry.id()).key());
                row.put("bpsExpires", entry.bpsExpires());
            } else if (entry.keyed()) {
                if (entry.sub2api()) row.put("gateway", "sub2api");
                if (entry.bps()) row.put("bpsCompatibility", true);
                Sealed sealed = keys.get(entry.id());
                if (sealed == null || entry.hasHeaders() != (sealed.headers() != null)) throw new IOException();
                row.put("sealed", sealed.key());
                if (entry.hasHeaders()) row.put("sealedHeaders", sealed.headers());
            }
            rows.put(row);
        }
        var root = Protocol.object("active", selected.id(), "entries", rows, "primaryContexts", primaryContexts);
        if (primaryEfforts.length() > 0) root.put("primaryEfforts", primaryEfforts);
        if (!pending.isEmpty()) root.put("pendingDeletes", new JSONArray(pending));
        byte[] bytes = root.toString().getBytes(StandardCharsets.UTF_8);
        var out = db.startWrite();
        try {
            out.write(bytes);
            db.finishWrite(out);
        } catch (Exception failure) {
            db.failWrite(out);
            throw failure;
        }
        encrypted = Map.copyOf(keys);
        pendingDeletes = Set.copyOf(pending);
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
        if (entry.hasBpsGrant()) return ("bps-v1\n" + entry.id() + "\nhttps://bps.openai.com")
                .getBytes(StandardCharsets.UTF_8);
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
