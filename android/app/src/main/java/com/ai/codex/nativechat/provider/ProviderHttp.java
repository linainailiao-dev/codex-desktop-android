package com.ai.codex.nativechat.provider;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import javax.net.ssl.SSLException;

/** Fixed read-only provider routes. A key never follows a redirect, even across HTTPS origins. */
public final class ProviderHttp {
    public enum Route {
        MODELS("/models"), CODEX("/models?format=codex"), USAGE("/usage");
        final String path;
        Route(String path) { this.path = path; }
    }
    public record Response(String body, String error) {
        @Override public String toString() { return "Provider response[private]"; }
    }

    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private ProviderHttp() { }
    private static Response failure(String message) { return new Response("", message); }

    public static Response get(Route route, String endpoint, String token, Map<String, String> headers) {
        try {
            String base = ProviderProfiles.endpoint(endpoint);
            if (!ProviderProfiles.validKey(token)) return failure("请先填写完整的 API Key");
            var extra = headers == null ? Map.<String, String>of() : ProviderSecrets.checkedHeaders(headers);
            boolean root = route == Route.MODELS && URI.create(base).getRawPath().isEmpty();
            long deadline = System.nanoTime() + 20_000_000_000L;
            Response response = request(route, base + route.path, token, extra, root, deadline);
            // Only ordinary providers with no path retry a missing route at the same origin.
            return response != null ? response : request(route, base + "/v1/models", token, extra, false, deadline);
        } catch (IllegalArgumentException invalid) {
            return failure("请检查 API 基础地址和请求头");
        } catch (SocketTimeoutException timeout) {
            return failure(route == Route.USAGE ? "读取用量超时，请稍后重试" : "获取模型超时，请稍后重试");
        } catch (UnknownHostException offline) {
            return failure("无法解析渠道地址，请检查网络和域名");
        } catch (SSLException tls) {
            return failure("无法建立安全连接，请检查渠道证书和地址");
        } catch (IOException | RuntimeException unavailable) {
            return failure("连接失败，请检查网络和 API 基础地址");
        }
    }

    private static Response request(Route route, String url, String token, Map<String, String> headers,
                                  boolean retryRoot, long deadline) throws IOException {
        if (Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline)
            throw new SocketTimeoutException();
        boolean usage = route == Route.USAGE;
        String tooBig = usage ? "用量数据过大，请稍后重试" : "模型列表过大，请手动添加模型";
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
            if (status == 401 || status == 403) return failure(usage
                    ? "无法读取额度，请检查密钥状态和访问权限" : "认证失败，请检查 API Key 和模型访问权限");
            if (status == 429) return failure("渠道请求过于频繁或额度不足，请稍后重试");
            if (status >= 300 && status < 400) return failure("渠道要求跳转，请填写最终的 API 基础地址");
            if (status == 404 || status == 405)
                return retryRoot ? null : failure(usage ? "此站点未开放 /v1/usage 用量接口"
                        : "找不到模型列表接口，请检查基础地址或手动添加模型");
            if (status != 200) return failure((usage ? "用量" : "模型列表") + "请求失败（HTTP " + status + "）");
            String type = connection.getContentType();
            if (type != null && type.toLowerCase(Locale.ROOT).startsWith("text/html"))
                return retryRoot ? null : failure("渠道返回了网页，请检查 API 基础地址");
            if (connection.getContentLengthLong() > MAX_BYTES) return failure(tooBig);
            var body = new ByteArrayOutputStream();
            try (var input = connection.getInputStream()) {
                byte[] chunk = new byte[8192];
                for (int n; (n = input.read(chunk)) != -1;) {
                    if (Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline)
                        throw new SocketTimeoutException();
                    if (n > MAX_BYTES - body.size()) return failure(tooBig);
                    body.write(chunk, 0, n);
                }
            }
            return new Response(body.toString(StandardCharsets.UTF_8.name()), "");
        } finally { connection.disconnect(); }
    }
}
