package com.ai.codex.nativechat;

import static com.ai.codex.nativechat.transport.Protocol.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** Only retain the data needed for plugin display and app-server actions. */
final class PluginCatalog {
    record Entry(String id, String name, String title, String market, String marketLabel, String path,
                 String category, String developer, String brief, String description, String version,
                 boolean installed, boolean enabled, String restriction, boolean managed, String source) {
        JSONObject address() {
            return path.isEmpty() ? object("pluginName", name, "remoteMarketplaceName", market)
                    : object("pluginName", name, "marketplacePath", path);
        }
        String origin() {
            if (!path.isBlank()) return path;
            return market.equals(marketLabel) ? market : marketLabel + " (" + market + ")";
        }
        String status() {
            if (installed) return enabled ? "已启用" : "已停用";
            return restriction.isEmpty() ? "可安装" : "不可用";
        }
        boolean matches(String query) {
            return query.isEmpty() || (title + " " + name + " " + category + " " + developer + " " + brief
                    + " " + marketLabel).toLowerCase(Locale.ROOT).contains(query);
        }
    }

    record Result(List<Entry> entries, boolean partial) { }

    private static String text(JSONObject obj, String field, int max) {
        String value = limit(str(obj, field).strip(), max);
        StringBuilder out = null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '\n' && (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)) {
                if (out == null) out = new StringBuilder(value);
                out.setCharAt(i, ' ');
            }
        }
        return out == null ? value : out.toString();
    }

    private static String restriction(JSONObject plugin) {
        String message = switch (str(plugin, "disabledReason")) {
            case "disabled_by_admin" -> "管理员已停用此插件";
            case "plan_not_eligible" -> "当前套餐不支持此插件";
            case "required_app_unavailable" -> "所需的应用暂不可用";
            case "unknown" -> "此插件暂不可用";
            default -> "";
        };
        if (!message.isEmpty()) return message;
        if ("DISABLED_BY_ADMIN".equals(str(plugin, "availability"))) return "管理员已停用此插件";
        return "NOT_AVAILABLE".equals(str(plugin, "installPolicy")) ? "当前账号无法安装此插件" : "";
    }

    static Result parse(JSONObject data) {
        var markets = array(data, "marketplaces");
        var entries = new LinkedHashMap<String, Entry>();
        for (int i = 0; i < markets.length(); i++) {
            JSONObject store = markets.optJSONObject(i);
            if (store == null) continue;
            String market = str(store, "name"), path = str(store, "path");
            String label = text(store.optJSONObject("interface"), "displayName", 80);
            var plugins = array(store, "plugins");
            for (int j = 0; j < plugins.length(); j++) {
                JSONObject p = plugins.optJSONObject(j);
                String id = str(p, "id"), name = str(p, "name");
                if (id.isBlank() || name.isBlank() || name.length() > 256 || id.length() > 512) continue;
                JSONObject ui = p.optJSONObject("interface");
                String title = text(ui, "displayName", 100);
                boolean installed = p.optBoolean("installed");
                String version = installed ? text(p, "localVersion", 60) : "";
                if (version.isEmpty()) version = text(p, "version", 60);
                Entry entry = new Entry(id, name, title.isEmpty() ? name : title, market, label.isEmpty() ? market : label,
                        path, text(ui, "category", 60), text(ui, "developerName", 100),
                        text(ui, "shortDescription", 250), text(ui, "longDescription", 2600),
                        version, installed, p.optBoolean("enabled"), restriction(p),
                        "INSTALLED_BY_DEFAULT".equals(str(p, "installPolicy"))
                                && "WORKSPACE_SETTING".equals(str(p, "installPolicySource")),
                        switch (str(p.optJSONObject("source"), "type")) {
                            case "local" -> "本地";
                            case "remote" -> "远程";
                            case "git" -> "Git";
                            case "npm" -> "npm";
                            default -> "";
                        });
                entries.merge(id, entry, (a, b) -> b.installed ? b : a);
            }
        }
        var ordered = new ArrayList<>(entries.values());
        ordered.sort(Comparator.comparing(Entry::installed).reversed().thenComparing(Entry::title, String.CASE_INSENSITIVE_ORDER));
        return new Result(List.copyOf(ordered), data == null || !data.has("marketplaces")
                || array(data, "marketplaceLoadErrors").length() > 0);
    }

    static String names(JSONArray items, String key) {
        var names = new ArrayList<String>();
        for (int i = 0; i < items.length() && names.size() < 20; i++) {
            String name = key.isEmpty() ? limit(items.optString(i, ""), 80) : text(items.optJSONObject(i), key, 80);
            if (!name.isBlank() && !names.contains(name)) names.add(name);
        }
        return String.join("、", names) + (items.length() > 20 ? "…" : "");
    }
}
