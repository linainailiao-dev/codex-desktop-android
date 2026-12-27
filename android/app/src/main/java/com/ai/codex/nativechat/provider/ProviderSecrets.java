package com.ai.codex.nativechat.provider;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Transient credentials for one endpoint. Null headers preserve an existing set, an empty map clears it. */
public record ProviderSecrets(String key, Map<String, String> headers, ProviderJson.Login login, BpsGrant grant) {
    public ProviderSecrets(String key, Map<String, String> headers, ProviderJson.Login login) { this(key, headers, login, null); }
    public ProviderSecrets(String key, Map<String, String> headers) { this(key, headers, null); }
    private static final int MAX_HEADERS = 16, MAX_LENGTH = 8192;
    private static final Set<String> RESERVED = Set.of(
            "host", "authorization", "proxy-authorization", "proxy-authenticate", "www-authenticate",
            "connection", "proxy-connection", "keep-alive", "transfer-encoding", "content-length",
            "trailer", "te", "upgrade", "expect", "content-type", "content-encoding", "content-range",
            "accept", "accept-encoding", "user-agent", "origin", "referer", "cookie", "set-cookie",
            "forwarded", "via", "x-real-ip", "x-http-method-override", "x-original-url", "x-rewrite-url");
    public static final ProviderSecrets KEEP = new ProviderSecrets("", null);

    public ProviderSecrets {
        if ((login != null || grant != null) && (!"".equals(key) || headers != null))
            throw new IllegalArgumentException("不能混用账号和渠道凭据");
        if (key == null || (!key.isEmpty() && !ProviderProfiles.validKey(key)))
            throw new IllegalArgumentException("请输入完整的 API Key");
        if (headers != null) headers = checkedHeaders(headers);
    }

    public static Map<String, String> parse(String text) {
        if (text == null || text.length() > MAX_LENGTH)
            throw new IllegalArgumentException("自定义请求头总长度不能超过 8192 个字符");
        var fields = new LinkedHashMap<String, String>();
        for (String line : text.replace("\r\n", "\n").split("\n", -1)) {
            if (line.isEmpty() || line.chars().allMatch(c -> c == ' ')) continue;
            int colon = line.indexOf(':');
            if (colon < 1) throw new IllegalArgumentException("请按每行“名称: 值”的格式填写请求头");
            if (fields.put(line.substring(0, colon), line.substring(colon + 1)) != null)
                throw new IllegalArgumentException("请求头名称不能重复");
        }
        return checkedHeaders(fields);
    }

    // Validate maps from non-editor callers too, before turning header names into TOML keys.
    static Map<String, String> checkedHeaders(Map<String, String> fields) {
        if (fields.size() > MAX_HEADERS) throw new IllegalArgumentException("最多添加 16 个请求头");
        var names = new HashSet<String>();
        var result = new LinkedHashMap<String, String>();
        int size = 0;
        for (var field : fields.entrySet()) {
            String name = field.getKey(), value = field.getValue();
            if (name == null || !name.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,63}"))
                throw new IllegalArgumentException("请求头名称只支持英文字母、数字、连字符或下划线，最长 64 个字符");
            String normalized = name.toLowerCase(Locale.ROOT).replace('_', '-');
            if (RESERVED.contains(normalized) || normalized.startsWith("sec-") || normalized.startsWith("proxy-")
                    || normalized.startsWith("x-forwarded-"))
                throw new IllegalArgumentException("含有由客户端管理或禁止自定义的请求头");
            if (!names.add(normalized)) throw new IllegalArgumentException("请求头名称不能重复");
            if (value == null || !value.chars().allMatch(c -> c >= 32 && c <= 126))
                throw new IllegalArgumentException("请求头的值只能包含可打印的 ASCII 字符");
            value = value.trim();
            if (value.isEmpty() || value.length() > 4096)
                throw new IllegalArgumentException("每个请求头的值请填写 1 至 4096 个字符");
            size += name.length() + value.length() + 2;
            if (size > MAX_LENGTH) throw new IllegalArgumentException("自定义请求头总长度不能超过 8192 个字符");
            result.put(name, value);
        }
        return Map.copyOf(result);
    }

    @Override public String toString() { return "ProviderSecrets[private]"; }
}
