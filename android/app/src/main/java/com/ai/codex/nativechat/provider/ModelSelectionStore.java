package com.ai.codex.nativechat.provider;

import com.ai.codex.nativechat.transport.Protocol;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import com.ai.codex.nativechat.provider.ProviderProfiles.Choice;
import org.json.JSONException;
import org.json.JSONObject;

/** Worker-only Android preferences. No API credentials, URLs, prompts, or account names. */
public final class ModelSelectionStore implements ModelSelections {
    private final SharedPreferences prefs;

    public ModelSelectionStore(Context app) {
        prefs = app.getSharedPreferences("native-model-selections-v1", Context.MODE_PRIVATE);
    }

    private static String key(String channel, String provider, String thread) {
        return channel + "/" + Uri.encode(provider) + "/" + Uri.encode(thread);
    }

    @Override public Choice read(String channel, String provider, String thread) {
        String raw = prefs.getString(key(channel, provider, thread), null);
        if (raw == null) return null;
        try {
            var json = new JSONObject(raw);
            String model = json.getString("model");
            return model.isBlank() ? null : new Choice(channel, model, json.optString("effort", ""));
        } catch (JSONException invalid) { return null; }
    }

    @Override public boolean write(String channel, String provider, String thread, Choice choice, boolean rememberLast) {
        var edit = prefs.edit();
        String value = choice == null ? null :
                Protocol.object("model", choice.model(), "effort", choice.level()).toString();
        if (rememberLast) edit.putString(key(channel, provider, ""), value);
        if (!thread.isEmpty()) edit.putString(key(channel, provider, thread), value);
        // The engine is already off the UI thread. Commit both keys before acknowledging the change.
        return edit.commit();
    }

    // Separate keys allow the default model to remain unpinned. A slash inside a
    // thread ID is percent encoded, so these cannot collide with model choices.
    private static String fastKey(String channel, String provider, String thread) {
        return key(channel, provider, "") + "fast/" + Uri.encode(thread);
    }

    @Override public Boolean readFast(String channel, String provider, String thread) {
        String name = fastKey(channel, provider, thread);
        return prefs.contains(name) ? prefs.getBoolean(name, false) : null;
    }

    @Override public boolean writeFast(String channel, String provider, String thread, boolean fast, boolean rememberLast) {
        var edit = prefs.edit();
        if (rememberLast) edit.putBoolean(fastKey(channel, provider, ""), fast);
        if (!thread.isEmpty()) edit.putBoolean(fastKey(channel, provider, thread), fast);
        return edit.commit();
    }

    @Override public void deleteThread(String thread) {
        if (thread.isEmpty()) return;
        String suffix = "/" + Uri.encode(thread);
        var edit = prefs.edit();
        for (String key : prefs.getAll().keySet()) if (key.endsWith(suffix)) edit.remove(key);
        edit.apply();
    }

    boolean removeChannel(String channel) {
        String prefix = channel + "/";
        var edit = prefs.edit();
        for (String name : prefs.getAll().keySet()) if (name.startsWith(prefix)) edit.remove(name);
        return edit.commit();
    }

    public void prune(ProviderProfiles.Entry old, ProviderProfiles.Entry next) {
        if (old == null || (next != null && old.modelIds().equals(next.modelIds()))) return;
        // A direct BPS catalogue has no authority over the same account's ordinary Codex selection.
        String prefix = next != null && (old.hasBpsGrant() || next.hasBpsGrant())
                ? key(old.id(), old.bpsProviderId(), "") : old.id() + "/";
        var edit = prefs.edit();
        for (var row : prefs.getAll().entrySet()) {
            if (!row.getKey().startsWith(prefix)) continue;
            if (next != null) {
                // Speed is a conversation preference, independent of the catalogue.
                if (row.getValue() instanceof Boolean) continue;
                try {
                    var model = new JSONObject(row.getValue().toString()).getString("model");
                    if (next.modelIds().contains(model)) continue;
                } catch (JSONException ignored) { }
            }
            edit.remove(row.getKey());
        }
        edit.apply();
    }
}
