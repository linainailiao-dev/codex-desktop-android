package com.ai.codex.nativechat.skydive;

import com.ai.codex.nativechat.transport.Protocol;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Locale;
import org.json.JSONObject;

/** The realtime computer session has its own supported subset of the chat effort levels. */
public enum SkydiveEffort {
    LOW("low"), MEDIUM("medium"), HIGH("high"), XHIGH("xhigh");

    private static final String KEY = "skydiveReasoningEffort";
    public final String wire;
    SkydiveEffort(String wire) { this.wire = wire; }

    public String label() { return Protocol.effortLabel(wire); }

    private static SharedPreferences settings(Context context) {
        return context.getSharedPreferences("skydive-controls", Context.MODE_PRIVATE);
    }

    private static SkydiveEffort parse(String value) {
        if (value == null) return null;
        String code = value.strip().toLowerCase(Locale.ROOT);
        for (var effort : values()) if (effort.wire.equals(code)) return effort;
        return null;
    }

    public static SkydiveEffort read(Context context) {
        var value = parse(settings(context).getString(KEY, null));
        return value == null ? HIGH : value;
    }

    public void save(Context context) {
        settings(context).edit().putString(KEY, wire).apply();
    }

    public static SkydiveEffort fromSession(JSONObject session) {
        if (session == null) return null;
        return parse(Protocol.str(session.optJSONObject("computer"), "reasoning_effort"));
    }
}
