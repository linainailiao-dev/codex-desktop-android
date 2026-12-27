package com.ai.codex.nativechat.provider;

import static com.ai.codex.nativechat.transport.Protocol.*;

import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Model capabilities shared by provider discovery, selection and turn requests. */
public record Model(String id, String name, List<String> efforts, String defaultEffort, boolean preferred, String fastTier) {
    public Model(String id, String name, List<String> efforts, String defaultEffort, boolean preferred) {
        this(id, name, efforts, defaultEffort, preferred, "");
    }
    public String defaultLevel() {
        if (efforts.contains(defaultEffort)) return defaultEffort;
        return efforts.isEmpty() ? "" : efforts.get(0);
    }

    public String level(String preferredLevel) {
        return efforts.contains(preferredLevel) ? preferredLevel : defaultLevel();
    }

    public static String fastTier(JSONObject row) {
        JSONArray tiers = array(row, "serviceTiers");
        for (int i = 0; i < tiers.length(); i++) {
            var tier = tiers.optJSONObject(i);
            String id = str(tier, "id");
            if (isFast(id) || (str(tier, "name").equalsIgnoreCase("Fast")
                    && id.matches("[a-zA-Z0-9_-]{1,64}") && !id.equals("default"))) return id;
        }
        JSONArray legacy = array(row, "additionalSpeedTiers");
        for (int i = 0; i < legacy.length(); i++)
            if (isFast(legacy.optString(i))) return "priority";
        return "";
    }
    public static boolean isFast(String tier) {
        return "fast".equalsIgnoreCase(tier) || "priority".equalsIgnoreCase(tier);
    }
}
