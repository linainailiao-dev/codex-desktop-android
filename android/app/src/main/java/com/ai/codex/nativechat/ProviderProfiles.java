package com.ai.codex.nativechat;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Only display-safe metadata crosses the worker/UI boundary. Keys are never part of a snapshot. */
final class ProviderProfiles {
    static final String PRIMARY = "primary";
    static final String OPENAI_URL = "https://api.openai.com/v1";
    static final String API_PROVIDER = "native_api";
    enum Action { USE, SAVE, SAVE_AND_USE, REMOVE }
    record Choice(String channel, String model, String level) { }
    record Spec(String name, int context, boolean reasoning) {
        static final Spec DEFAULT = new Spec("", 0, false);
        Spec {
            if (name == null || name.codePoints().anyMatch(c -> Character.isISOControl(c)
                    || Character.getType(c) == Character.FORMAT))
                throw new IllegalArgumentException("模型名称不能含控制字符");
            name = name.strip();
            if (name.length() > 100) throw new IllegalArgumentException("模型名称最多 100 个字符");
            if (context != 0 && (context < 1024 || context > 2_000_000))
                throw new IllegalArgumentException("上下文长度请填写 1024 至 2000000，或填 0 使用默认值");
        }
    }
    record Entry(String id, String label, String endpoint, List<String> modelIds,
                 Map<String, Spec> specs, boolean hasHeaders) {
        Entry {
            modelIds = List.copyOf(modelIds);
            specs = Map.copyOf(specs);
        }
        Entry(String id, String label, String endpoint, List<String> modelIds) {
            this(id, label, endpoint, modelIds, Map.of(), false);
        }
        Spec spec(String modelId) { return specs.getOrDefault(modelId, Spec.DEFAULT); }
        boolean primary() { return PRIMARY.equals(id); }
        boolean api() { return !endpoint.isEmpty(); }
        String providerId() { return api() ? API_PROVIDER + "_" + id.replace("-", "") : "openai"; }
        String type() { return api() ? "API Key" : primary() ? "原有配置" : "ChatGPT"; }
        @Override public String toString() { return "Provider[" + type() + "]"; }
    }
    static final Entry ORIGINAL = new Entry(PRIMARY, "原有账号", "", List.of());
    record State(List<Entry> entries, Entry active, String notice, boolean error) {
        static final State INITIAL = new State(List.of(ORIGINAL), ORIGINAL, "", false);
        State message(String text, boolean failed) { return new State(entries, active, text, failed); }
        Entry find(String id) {
            for (var entry : entries) if (entry.id().equals(id)) return entry;
            return null;
        }
        boolean api() { return active.api(); }
        String provider(ChatSettings.State config) { return active.primary() ? config.provider() : active.providerId(); }
    }

    private ProviderProfiles() { }

    static String name(String value) {
        String clean = value.strip();
        if (clean.isEmpty() || clean.length() > 60 || clean.codePoints().anyMatch(c ->
                Character.isISOControl(c) || Character.getType(c) == Character.FORMAT))
            throw new IllegalArgumentException("请输入 1 至 60 个字符的名称");
        return clean;
    }

    static String endpoint(String value) {
        String error = "请输入完整的 HTTPS 接口地址，不能带账号、查询参数或片段";
        URI uri;
        String url = value.strip();
        try { uri = URI.create(url); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException(error); }
        String host = uri.getHost();
        if (url.length() > 1024 || host == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null || uri.getPort() == 0 || uri.getPort() > 65535
                || url.contains("'") || url.contains("\\") || !uri.normalize().equals(uri))
            throw new IllegalArgumentException(error);
        boolean local = host.equalsIgnoreCase("localhost") || "127.0.0.1".equals(host) || "[::1]".equals(host);
        if (!"https".equalsIgnoreCase(uri.getScheme()) && !(local && "http".equalsIgnoreCase(uri.getScheme())))
            throw new IllegalArgumentException(error);
        url = uri.toASCIIString();
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        if (url.toLowerCase(Locale.ROOT).endsWith("/responses"))
            throw new IllegalArgumentException("请填写基础地址，去掉末尾的 /responses");
        return url;
    }

    static List<String> models(String text) {
        var ids = new LinkedHashSet<String>();
        for (var raw : text.split("[\\r\\n,，]+")) {
            var id = raw.strip();
            if (id.isEmpty()) continue;
            if (id.length() > 180 || !id.matches("[A-Za-z0-9][A-Za-z0-9_./:@+~-]*"))
                throw new IllegalArgumentException("模型 ID 格式有误，请每行填写一个模型 ID");
            ids.add(id);
        }
        if (ids.isEmpty() || ids.size() > 100) throw new IllegalArgumentException("请填写 1 至 100 个模型 ID");
        return List.copyOf(ids);
    }

    static boolean validKey(String key) {
        return !key.isEmpty() && key.length() <= 4096 && key.chars().allMatch(c -> c >= 33 && c <= 126);
    }

    static Entry checked(String id, String label, String endpoint, String models) {
        return checked(id, label, endpoint, models, Map.of(), false);
    }

    static Entry checked(String id, String label, String endpoint, String models,
                         Map<String, Spec> specs, boolean hasHeaders) {
        if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException("无效的账号编号");
        if (endpoint.isEmpty()) return new Entry(id, name(label), "", List.of());
        var ids = models(models);
        var retained = new java.util.LinkedHashMap<String, Spec>();
        for (String modelId : ids) if (specs.containsKey(modelId)) retained.put(modelId, specs.get(modelId));
        return new Entry(id, name(label), endpoint(endpoint), ids, retained, hasHeaders);
    }

    static List<ChatSession.Model> catalog(Entry entry, List<ChatSession.Model> returned) {
        if (!entry.api()) return List.copyOf(returned);
        var result = new ArrayList<ChatSession.Model>();
        for (String id : entry.modelIds()) {
            ChatSession.Model match = null;
            for (var item : returned) if (item.id().equals(id)) { match = item; break; }
            Spec spec = entry.spec(id);
            String name = spec.name();
            if (name.isEmpty()) name = match == null || match.name().isBlank() ? id : match.name();
            List<String> levels = match == null ? List.of() : match.efforts();
            String preferred = match == null ? "" : match.defaultEffort();
            if (levels.isEmpty() && spec.reasoning()) {
                levels = List.of("low", "medium", "high");
                preferred = "medium";
            }
            result.add(new ChatSession.Model(id, name, levels, preferred, result.isEmpty(),
                    match == null ? "" : match.fastTier()));
        }
        return List.copyOf(result);
    }
}
