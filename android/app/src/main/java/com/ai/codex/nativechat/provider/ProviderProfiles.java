package com.ai.codex.nativechat.provider;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Only display-safe metadata crosses the worker/UI boundary. Keys are never part of a snapshot. */
public final class ProviderProfiles {
    public static final String PRIMARY = "primary";
    public static final String OPENAI_URL = "https://api.openai.com/v1";
    public static final String API_PROVIDER = "native_api";
    public static final String BPS_SPEC = "$bps/";
    public enum Gateway {
        NONE, SUB2API, SUB2API_BPS, DIRECT_BPS, PAUSED_BPS;
        public boolean sub2() { return this == SUB2API || this == SUB2API_BPS; }
        public boolean localBps() { return this == DIRECT_BPS || this == PAUSED_BPS; }
    }
    public enum Action { USE, SAVE, SAVE_MODEL, ADD_MODELS, REMOVE }
    public record Choice(String channel, String model, String level) { }
    // defaultEffort comes from the catalogue. preferredEffort is the user's independent model setting.
    public record Spec(String name, int context, boolean reasoning, List<String> efforts, String defaultEffort,
                String preferredEffort) {
        public Spec(String name, int context, boolean reasoning, List<String> efforts, String defaultEffort) {
            this(name, context, reasoning, efforts, defaultEffort, "");
        }
        public Spec(String name, int context, boolean reasoning) { this(name, context, reasoning, List.of(), ""); }
        public static final Spec DEFAULT = new Spec("", 0, false);
        public Spec {
            efforts = List.copyOf(efforts);
            if (!efforts.contains(defaultEffort)) defaultEffort = "";
            if (preferredEffort == null || !preferredEffort.matches("[a-zA-Z0-9_-]{0,32}")) preferredEffort = "";
            if (name == null || name.codePoints().anyMatch(c -> Character.isISOControl(c)
                    || Character.getType(c) == Character.FORMAT))
                throw new IllegalArgumentException("模型名称不能含控制字符");
            name = name.strip();
            if (name.length() > 100) throw new IllegalArgumentException("模型名称最多 100 个字符");
            if (context != 0 && (context < 1024 || context > 2_000_000))
                throw new IllegalArgumentException("上下文长度请填写 1024 至 2000000，或填 0 使用默认值");
        }
    }
    public record Entry(String id, String label, String endpoint, List<String> modelIds,
                 Map<String, Spec> specs, boolean hasHeaders, Gateway gateway, long bpsExpires) {
        public Entry(String id, String label, String endpoint, List<String> modelIds,
              Map<String, Spec> specs, boolean hasHeaders, Gateway gateway) {
            this(id, label, endpoint, modelIds, specs, hasHeaders, gateway, 0);
        }
        public Entry {
            if (gateway.sub2() && endpoint.isEmpty()) throw new IllegalArgumentException("Sub2API 需要站点地址");
            if (gateway.localBps() && (!endpoint.isEmpty() || PRIMARY.equals(id) || hasHeaders || modelIds.isEmpty()))
                throw new IllegalArgumentException("直连账号配置不完整");
            modelIds = List.copyOf(modelIds);
            specs = Map.copyOf(specs);
        }
        public Entry(String id, String label, String endpoint, List<String> modelIds,
              Map<String, Spec> specs, boolean hasHeaders) {
            this(id, label, endpoint, modelIds, specs, hasHeaders, Gateway.NONE);
        }
        public Entry(String id, String label, String endpoint, List<String> modelIds) {
            this(id, label, endpoint, modelIds, Map.of(), false);
        }
        public Entry withCatalog(List<String> ids, Map<String, Spec> edited) {
            return new Entry(id, label, endpoint, ids, edited, hasHeaders, gateway, bpsExpires);
        }
        public Entry withSpecs(Map<String, Spec> edited) { return withCatalog(modelIds, edited); }

        // An additive edit keeps the complete previous catalogue (including order and overrides).
        public boolean appendsTo(Entry previous) {
            if (previous == null || !previous.api()) return false;
            int size = previous.modelIds().size();
            if (modelIds.size() <= size || !modelIds.subList(0, size).equals(previous.modelIds())) return false;
            var retained = new java.util.LinkedHashMap<>(specs);
            for (int i = size; i < modelIds.size(); i++) retained.remove(specKey(modelIds.get(i)));
            return previous.equals(withCatalog(previous.modelIds(), retained));
        }
        public String specKey(String modelId) { return direct() ? BPS_SPEC + modelId : modelId; }
        public Spec spec(String modelId) { return specs.getOrDefault(specKey(modelId), Spec.DEFAULT); }
        public boolean primary() { return PRIMARY.equals(id); }
        public boolean keyed() { return !endpoint.isEmpty(); }
        public boolean direct() { return gateway == Gateway.DIRECT_BPS; }
        public boolean hasBpsGrant() { return gateway.localBps(); }
        public Entry expires(long seconds) {
            return new Entry(id, label, endpoint, modelIds, specs, hasHeaders, gateway, seconds);
        }
        public boolean expired() { return hasBpsGrant() && bpsExpires > 0 && bpsExpires <= System.currentTimeMillis() / 1000L; }
        public boolean api() { return keyed() || direct(); }
        public boolean sub2api() { return gateway.sub2(); }
        public boolean bps() { return direct() || gateway == Gateway.SUB2API_BPS; }
        String bpsProviderId() { return "bps_" + id.replace("-", ""); }
        public String providerId() { return direct() ? bpsProviderId() : keyed() ? API_PROVIDER + "_" + id.replace("-", "") : "openai"; }
        public String type() { return direct() ? "BPS 直连" : bps() ? "Sub2API · BPS 兼容" : sub2api() ? "Sub2API" : api() ? "API Key" : primary() ? "原有配置" : "ChatGPT"; }
        @Override public String toString() { return "Provider[" + type() + "]"; }
    }
    public static final Entry ORIGINAL = new Entry(PRIMARY, "原有账号", "", List.of());
    public record State(List<Entry> entries, Entry active, String notice, boolean error) {
        public static final State INITIAL = new State(List.of(ORIGINAL), ORIGINAL, "", false);
        public State message(String text, boolean failed) { return new State(entries, active, text, failed); }
        public Entry find(String id) {
            for (var entry : entries) if (entry.id().equals(id)) return entry;
            return null;
        }
        public boolean api() { return active.api(); }
        public String provider(String configured) { return active.primary() ? configured : active.providerId(); }
    }

    private ProviderProfiles() { }

    public static String name(String value) {
        String clean = value.strip();
        if (clean.isEmpty() || clean.length() > 60 || clean.codePoints().anyMatch(c ->
                Character.isISOControl(c) || Character.getType(c) == Character.FORMAT))
            throw new IllegalArgumentException("请输入 1 至 60 个字符的名称");
        return clean;
    }

    public static String endpoint(String value) {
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

    // Normalize the discovery, generation and usage URLs to the very same gateway prefix.
    // Only an explicitly selected Sub2API channel opts in to this rewrite.
    public static String sub2Endpoint(String value) {
        String url = value.strip();
        String error = "请填写 Sub2API 站点地址或 /v1 基础地址";
        if (url.isEmpty() || url.startsWith("/") || url.contains("?") || url.contains("#"))
            throw new IllegalArgumentException(error);
        if (!url.contains("://")) url = "https://" + url;
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        String path;
        try { path = URI.create(url).getRawPath(); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException(error); }
        if (path == null) throw new IllegalArgumentException(error);
        for (String suffix : List.of("/responses", "/models", "/usage", "/chat/completions")) {
            if (path.endsWith(suffix)) {
                url = url.substring(0, url.length() - suffix.length());
                path = path.substring(0, path.length() - suffix.length());
                break;
            }
        }
        String direct = "/backend-api/codex";
        if (path.endsWith(direct)) {
            url = url.substring(0, url.length() - direct.length());
            path = path.substring(0, path.length() - direct.length());
        }
        if (!path.endsWith("/v1")) url += "/v1";
        return endpoint(url);
    }

    // Decimal suffixes match the model picker labels. Reject rounding, exponents and integer overflow.
    public static int contextTokens(String value) {
        String raw = value.strip().toLowerCase(Locale.ROOT);
        if (raw.isEmpty() || raw.equals("0")) return 0;
        if (raw.length() > 24 || !raw.matches("[0-9]+(?:[.][0-9]+)?[ ]*[km]?"))
            throw new IllegalArgumentException("请填整数 Token 或带 K、M 的长度，例如 200K、1.5M");
        int power = raw.endsWith("k") ? 3 : raw.endsWith("m") ? 6 : 0;
        if (power != 0) raw = raw.substring(0, raw.length() - 1).strip();
        try {
            int result = new java.math.BigDecimal(raw).movePointRight(power).intValueExact();
            if (result >= 1024 && result <= 2_000_000) return result;
        } catch (NumberFormatException | ArithmeticException invalid) { /* Report the range below. */ }
        throw new IllegalArgumentException("请输入 1,024 至 2,000,000 个完整 Token，或留空使用默认值");
    }

    public static List<String> models(String text) {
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

    public static boolean validKey(String key) {
        return !key.isEmpty() && !key.startsWith("{") && !key.startsWith("[") && key.length() <= 4096 && key.chars().allMatch(c -> c >= 33 && c <= 126);
    }

    public static Entry checked(String id, String label, String endpoint, String models) {
        return checked(id, label, endpoint, models, Map.of(), false);
    }

    public static Entry checked(String id, String label, String endpoint, String models,
                         Map<String, Spec> specs, boolean hasHeaders) {
        return checked(id, label, endpoint, models, specs, hasHeaders, Gateway.NONE);
    }

    public static Entry checked(String id, String label, String endpoint, String models,
                         Map<String, Spec> specs, boolean hasHeaders, Gateway gateway) {
        if (gateway.sub2()) endpoint = sub2Endpoint(endpoint);
        if (PRIMARY.equals(id)) {
            if (!endpoint.isEmpty() || !ORIGINAL.label().equals(label)) throw new IllegalArgumentException("无效的账号配置");
        } else if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException("无效的账号编号");
        if (gateway.localBps()) {
            if (!endpoint.isEmpty() || PRIMARY.equals(id) || hasHeaders) throw new IllegalArgumentException("无效的直连账号");
            var selected = models(models);
            var retained = new java.util.LinkedHashMap<>(specs);
            retained.keySet().removeIf(key -> key.startsWith(BPS_SPEC) && !selected.contains(key.substring(BPS_SPEC.length())));
            return new Entry(id, name(label), "", selected, retained, false, gateway);
        }
        if (endpoint.isEmpty()) {
            var contexts = new java.util.LinkedHashMap<String, Spec>();
            for (var config : specs.entrySet()) {
                String model = config.getKey();
                if (model.startsWith(BPS_SPEC)) continue;
                if (model.isBlank() || model.length() > 256 || model.chars().anyMatch(Character::isISOControl))
                    throw new IllegalArgumentException("无效的模型名称");
                var spec = config.getValue();
                if (spec.context() > 0 || !spec.preferredEffort().isEmpty())
                    contexts.put(model, new Spec("", spec.context(), false, List.of(), "", spec.preferredEffort()));
            }
            return new Entry(id, name(label), "", List.of(), contexts, false);
        }
        var ids = models(models);
        var retained = new java.util.LinkedHashMap<String, Spec>();
        for (String modelId : ids) if (specs.containsKey(modelId)) retained.put(modelId, specs.get(modelId));
        return new Entry(id, name(label), endpoint(endpoint), ids, retained, hasHeaders, gateway);
    }

    public static List<Model> catalog(Entry entry, List<Model> returned) {
        if (!entry.api()) return List.copyOf(returned);
        var result = new ArrayList<Model>();
        for (String id : entry.modelIds()) {
            Model match = null;
            if (!entry.direct()) for (var item : returned) if (item.id().equals(id)) { match = item; break; }
            Spec spec = entry.spec(id);
            String name = spec.name();
            if (name.isEmpty()) name = match == null || match.name().isBlank() ? id : match.name();
            List<String> levels = match == null ? List.of() : match.efforts();
            String preferred = match == null ? "" : match.defaultEffort();
            if (spec.reasoning() && !spec.efforts().isEmpty()) {
                levels = spec.efforts();
                preferred = spec.defaultEffort();
            } else if (levels.isEmpty() && spec.reasoning()) {
                levels = List.of("low", "medium", "high");
                preferred = "medium";
            }
            result.add(new Model(id, name, levels, preferred, result.isEmpty(),
                    match == null ? "" : match.fastTier()));
        }
        return List.copyOf(result);
    }
}
