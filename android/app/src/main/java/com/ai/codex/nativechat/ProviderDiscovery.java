package com.ai.codex.nativechat;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.net.ssl.SSLException;

/** One explicit, worker-thread model lookup. Never surface a server body or exception text. */
final class ProviderDiscovery {
    record Item(String id, String name) { }
    record Result(List<Item> items, String error) { }

    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_MODELS = 2000;
    private static final Pattern MODEL = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_./:@+~-]{0,179}");
    private static final Set<String> RESERVED = Set.of("authorization", "host", "connection",
            "transfer-encoding", "content-length", "proxy-authorization", "accept-encoding", "upgrade");

    private ProviderDiscovery() { }

    private static Result failure(String message) { return new Result(List.of(), message); }

    static Result fetch(String endpoint, String token, Map<String, String> headers) {
        try {
            String base = ProviderProfiles.endpoint(endpoint);
            if (!ProviderProfiles.validKey(token)) return failure("请先填写完整的 API Key");
            var extra = headers == null ? Map.<String, String>of() : Map.copyOf(headers);
            for (var field : extra.entrySet()) {
                String key = field.getKey(), value = field.getValue();
                if (!key.matches("[A-Za-z0-9_-]{1,128}") || RESERVED.contains(key.toLowerCase(Locale.ROOT))
                        || value.length() > 4096 || !value.chars().allMatch(c -> c >= 32 && c <= 126))
                    return failure("请检查自定义请求头的名称和值");
            }
            boolean root = URI.create(base).getRawPath().isEmpty();
            long deadline = System.nanoTime() + 20_000_000_000L;
            Result result = request(base + "/models", token, extra, root, deadline);
            // Only retry a missing route at the same origin. Never forward credentials on redirect.
            return result != null ? result : request(base + "/v1/models", token, extra, false, deadline);
        } catch (IllegalArgumentException invalid) {
            return failure("请检查 API 基础地址和请求头");
        } catch (SocketTimeoutException timeout) {
            return failure("获取模型超时，请稍后重试");
        } catch (UnknownHostException offline) {
            return failure("无法解析渠道地址，请检查网络和域名");
        } catch (SSLException tls) {
            return failure("无法建立安全连接，请检查渠道证书和地址");
        } catch (IOException | RuntimeException unavailable) {
            return failure("连接失败，请检查网络和 API 基础地址");
        }
    }

    private static Result request(String url, String token, Map<String, String> headers,
                                  boolean retryRoot, long deadline) throws IOException {
        if (Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline)
            throw new SocketTimeoutException();
        var target = URI.create(url).toURL();
        var connection = (HttpURLConnection) ("http".equalsIgnoreCase(target.getProtocol())
                ? target.openConnection(Proxy.NO_PROXY) : target.openConnection());
        try {
            connection.setUseCaches(false);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(7000);
            connection.setReadTimeout(9000);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Accept", "application/json");
            for (var field : headers.entrySet()) connection.setRequestProperty(field.getKey(), field.getValue());
            connection.setRequestProperty("Authorization", "Bearer " + token);
            int status = connection.getResponseCode();
            if (status == 401 || status == 403) return failure("认证失败，请检查 API Key 和模型访问权限");
            if (status == 429) return failure("渠道请求过于频繁或额度不足，请稍后重试");
            if (status >= 300 && status < 400) return failure("渠道要求跳转，请填写最终的 API 基础地址");
            if (status == 404 || status == 405)
                return retryRoot ? null : failure("找不到模型列表接口，请检查基础地址或手动添加模型");
            if (status != 200) return failure("模型列表请求失败（HTTP " + status + "）");
            String type = connection.getContentType();
            if (type != null && type.toLowerCase(Locale.ROOT).startsWith("text/html"))
                return retryRoot ? null : failure("渠道返回了网页，请检查 API 基础地址");
            if (connection.getContentLengthLong() > MAX_BYTES) return failure("模型列表过大，请手动添加模型");
            var body = new ByteArrayOutputStream();
            try (var input = connection.getInputStream()) {
                byte[] chunk = new byte[8192];
                for (int n; (n = input.read(chunk)) != -1;) {
                    if (Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline)
                        throw new SocketTimeoutException();
                    if (n > MAX_BYTES - body.size()) return failure("模型列表过大，请手动添加模型");
                    body.write(chunk, 0, n);
                }
            }
            return parse(body.toString(StandardCharsets.UTF_8.name()), token);
        } finally { connection.disconnect(); }
    }

    private static Result parse(String json, String token) {
        var items = new LinkedHashMap<String, Item>();
        boolean found = false;
        try (var in = new JsonReader(new StringReader(json))) {
            boolean object = in.peek() == JsonToken.BEGIN_OBJECT;
            if (object) in.beginObject();
            while (!object || in.hasNext()) {
                String key = object ? in.nextName() : "data";
                if ((key.equals("data") || key.equals("models")) && in.peek() == JsonToken.BEGIN_ARRAY) {
                    found = true;
                    in.beginArray();
                    while (in.hasNext()) {
                        Item item = readItem(in, token);
                        if (item != null) items.putIfAbsent(item.id(), item);
                        if (items.size() > MAX_MODELS) return failure("模型数量过多，请手动添加模型");
                    }
                    in.endArray();
                } else in.skipValue();
                if (!object) break;
            }
            if (object) in.endObject();
            if (!found || in.peek() != JsonToken.END_DOCUMENT) return failure("未识别模型列表，请检查 API 基础地址");
        } catch (IOException | RuntimeException malformed) {
            return failure("渠道返回的模型列表格式有误，可手动添加模型");
        }
        return items.isEmpty() ? failure("渠道已连接，未返回可用模型，可手动添加")
                : new Result(List.copyOf(items.values()), "");
    }

    private static Item readItem(JsonReader in, String token) throws IOException {
        String id = "", name = "";
        if (in.peek() == JsonToken.STRING) id = in.nextString();
        else if (in.peek() == JsonToken.BEGIN_OBJECT) {
            in.beginObject();
            while (in.hasNext()) {
                String key = in.nextName();
                if (in.peek() != JsonToken.STRING) { in.skipValue(); continue; }
                switch (key) {
                    case "id" -> id = in.nextString();
                    case "display_name", "displayName" -> name = in.nextString();
                    case "name" -> { if (name.isBlank()) name = in.nextString(); else in.skipValue(); }
                    default -> in.skipValue();
                }
            }
            in.endObject();
        } else in.skipValue();
        id = id.strip();
        if (!MODEL.matcher(id).matches() || id.equals(token) || (token.length() >= 8 && id.contains(token))) return null;
        name = name.strip();
        if (name.isEmpty() || name.length() > 120 || name.contains(token)
                || name.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT))
            name = id;
        return new Item(id, name);
    }
}
