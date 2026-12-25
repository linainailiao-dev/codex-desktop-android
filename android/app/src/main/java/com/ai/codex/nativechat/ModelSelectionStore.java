package com.ai.codex.nativechat;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import com.ai.codex.nativechat.ProviderProfiles.Choice;
import org.json.JSONException;
import org.json.JSONObject;

/** Worker-only Android preferences. No API credentials, URLs, prompts, or account names. */
final class ModelSelectionStore implements ChatWorkspace.Selections {
    private final SharedPreferences prefs;

    ModelSelectionStore(Context app) {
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

    @Override public void deleteThread(String thread) {
        if (thread.isEmpty()) return;
        String suffix = "/" + Uri.encode(thread);
        var edit = prefs.edit();
        for (String key : prefs.getAll().keySet()) if (key.endsWith(suffix)) edit.remove(key);
        edit.apply();
    }

    void prune(ProviderProfiles.Entry old, ProviderProfiles.Entry next) {
        if (old == null || (next != null && old.modelIds().equals(next.modelIds()))) return;
        String prefix = old.id() + "/";
        var edit = prefs.edit();
        for (var row : prefs.getAll().entrySet()) {
            if (!row.getKey().startsWith(prefix)) continue;
            if (next != null) {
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
