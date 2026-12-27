package com.ai.codex.nativechat;

import com.ai.codex.nativechat.provider.Model;
import com.ai.codex.nativechat.provider.ProviderProfiles;

import static com.ai.codex.nativechat.transport.Protocol.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Only expose editable, non-credential fields. Never retain the config/layers JSON in UI state. */
final class ChatSettings {
    static final String MODEL = "model", EFFORT = "model_reasoning_effort", PROMPT = "developer_instructions";
    static final int PROMPT_LIMIT = 32000;
    static final Map<String, List<String>> OPTIONS = Map.of(
            "web_search", List.of("disabled", "cached", "live"),
            "model_verbosity", List.of("low", "medium", "high"),
            "model_reasoning_summary", List.of("auto", "concise", "detailed", "none"),
            "approval_policy", List.of("untrusted", "on-request"));
    private static final Set<String> FIELDS = Set.of(MODEL, EFFORT, PROMPT, "model_provider", "sandbox_mode", "service_tier",
            "web_search", "model_verbosity", "model_reasoning_summary", "approval_policy", "forced_login_method");
    record Provider(String id, String name) { }
    record State(Map<String, String> values, String version, boolean loaded, boolean loading, boolean saving,
                 List<Provider> providers, boolean canChangeProvider, String status, boolean failed) {
        static State empty() {
            return new State(Map.of(), "", false, false, false, List.of(), false, "", false);
        }
        String get(String key) { return values.getOrDefault(key, ""); }
        String provider() { return values.getOrDefault("model_provider", "openai"); }
        boolean editable() { return loaded && !loading && !saving && !version.isEmpty(); }
        @Override public String toString() { return "Settings[loaded=" + loaded + ", saving=" + saving + "]"; }
    }

    private final ChatSession.Rpc rpc;
    private final Runnable providerChanged;
    private Map<String, String> values = Map.of();
    private List<Provider> providers = List.of();
    private boolean loading, loaded, saving, canChange, failed;
    private int providerRequest;
    private String version = "", status = "";
    private ProviderProfiles.Entry profile = ProviderProfiles.ORIGINAL;
    private Runnable afterRead;

    ChatSettings(ChatSession.Rpc rpc, Runnable providerChanged) {
        this.rpc = rpc;
        this.providerChanged = providerChanged;
    }

    State state() { return new State(values, version, loaded, loading, saving, providers, canChange, status, failed); }

    void updateProfile(ProviderProfiles.Entry entry) { profile = entry; }

    void initialize(ProviderProfiles.Entry entry, Runnable ready) {
        profile = entry;
        afterRead = ready;
        refresh();
    }

    private void initialized() {
        var action = afterRead;
        afterRead = null;
        if (action != null) action.run();
    }

    void refresh() {
        if (loading || saving) return;
        status = "";
        failed = false;
        read();
        readProviders();
    }

    private void readProviders() {
        int request = ++providerRequest;
        rpc.call("modelProvider/list", object(), (result, error) -> {
            if (providerRequest != request) return;
            canChange = error == null && result.optBoolean("canChangeDefault");
            ArrayList<Provider> list = new ArrayList<>();
            JSONArray data = array(result, "data");
            for (int i = 0; i < data.length(); i++) {
                JSONObject row = data.optJSONObject(i);
                String id = str(row, "id");
                String name = str(row, "name");
                if (!id.isBlank()) list.add(new Provider(id, name.isBlank() ? id : name));
            }
            providers = List.copyOf(list);
        });
    }

    private void read() {
        loading = true;
        rpc.call("config/read", object("includeLayers", true), (result, error) -> {
            loading = false;
            JSONObject config = result == null ? null : result.optJSONObject("config");
            if (error != null || config == null) {
                loaded = false;
                fail("无法读取配置，请刷新后重试。");
                initialized();
                return;
            }
            String previous = state().provider();
            Map<String, String> filtered = new LinkedHashMap<>();
            for (String key : FIELDS) {
                if (config.opt(key) instanceof String text && !text.isEmpty()) filtered.put(key, text);
            }
            if (!profile.primary()) filtered.put("model_provider", profile.providerId());
            if (profile.api() && !profile.modelIds().contains(filtered.getOrDefault(MODEL, ""))) {
                filtered.put(MODEL, profile.modelIds().get(0));
                filtered.remove(EFFORT);
            }
            if (profile.direct()) {
                var spec = profile.spec(filtered.getOrDefault(MODEL, ""));
                if (!spec.efforts().contains(filtered.getOrDefault(EFFORT, ""))) filtered.remove(EFFORT);
                filtered.remove("service_tier");
            }
            values = Map.copyOf(filtered);
            version = "";
            JSONArray layers = array(result, "layers");
            for (int i = 0; i < layers.length(); i++) {
                JSONObject layer = layers.optJSONObject(i);
                if (layer != null && "user".equals(str(layer.optJSONObject("name"), "type"))) {
                    version = str(layer, "version");
                    break;
                }
            }
            if (version.isEmpty()) fail("未取得用户配置版本，当前只能查看。");
            boolean changed = loaded && !previous.equals(state().provider());
            loaded = true;
            if (changed) providerChanged.run();
            initialized();
        });
    }

    private void fail(String text) { failed = true; status = text; }

    void setProvider(Provider provider) {
        if (!profile.primary() || !state().editable() || !canChange || !providers.contains(provider)
                || provider.id().equals(state().provider())) return;
        startSave();
        rpc.call("modelProvider/default/set", object("providerId", provider.id()), (result, error) -> {
            saved(result, error);
            readProviders();
        });
    }

    void prompt(String expected, String text) {
        if (text.length() > PROMPT_LIMIT || text.indexOf(0) >= 0) { fail("系统提示词过长或包含无效字符。"); return; }
        write(expected, Map.of(PROMPT, text.isBlank() ? "" : text));
    }

    void option(String expected, String key, String value) {
        if (!OPTIONS.containsKey(key) || (!value.isEmpty() && !OPTIONS.get(key).contains(value))
                || ("approval_policy".equals(key) && value.isEmpty())) return;
        write(expected, Map.of(key, value));
    }

    void model(String expected, List<Model> available, String id, String effort) {
        if (id.isEmpty() && effort.isEmpty()) {
            write(expected, Map.of(MODEL, "", EFFORT, ""));
            return;
        }
        for (var model : available) {
            if ((id.isEmpty() ? model.preferred() : model.id().equals(id))
                    && (effort.isEmpty() || model.efforts().contains(effort))) {
                write(expected, id.isEmpty() ? Map.of(EFFORT, effort) : Map.of(MODEL, id, EFFORT, effort));
                return;
            }
        }
        fail("请从当前服务商支持的模型和思考强度中选择。");
    }

    private void startSave() {
        saving = true;
        status = "";
        failed = false;
    }

    private void write(String expected, Map<String, String> changes) {
        if (!state().editable() || !version.equals(expected)) {
            fail("配置已变化，请重新打开设置项确认。");
            return;
        }
        JSONArray edits = new JSONArray();
        for (var entry : changes.entrySet()) {
            edits.put(object("keyPath", entry.getKey(), "mergeStrategy", "replace",
                    "value", entry.getValue().isEmpty() ? JSONObject.NULL : entry.getValue()));
        }
        startSave();
        rpc.call("config/batchWrite", object("edits", edits, "expectedVersion", version,
                "reloadUserConfig", true), this::saved);
    }

    private void saved(JSONObject result, String error) {
        saving = false;
        if (error != null || result == null) fail("未能保存。配置可能已在别处修改，请检查刷新后的值。");
        else if ("okOverridden".equals(str(result, "status"))) fail("已写入，但有效值由更高优先级的配置决定。");
        else status = "已保存，新会话将使用更新后的设置。";
        read();
    }
}
