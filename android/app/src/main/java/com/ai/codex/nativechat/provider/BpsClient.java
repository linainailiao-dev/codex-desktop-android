package com.ai.codex.nativechat.provider;

import static com.ai.codex.nativechat.transport.Protocol.*;
import static com.ai.codex.nativechat.provider.BpsGrant.Problem;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One authorization, three fixed HTTPS destinations. No client-supplied URL, headers, cookies or redirect. */
public final class BpsClient implements AutoCloseable {
    private static final String ROOT = "https://bps.openai.com/basispoints/api";
    private static final String ACCESS = "/responses/access?include_models=true";
    private static final String DENIED = "当前授权无法使用 BPS，请导入本账号的 Excel 授权 JSON";
    private final BpsGrant grant;
    private final Set<HttpURLConnection> connections = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;
    private volatile Object catalogRevision = new Object();
    private Object loadedRevision;
    private long loadedAt;
    private List<ProviderDiscovery.Item> available;
    private final LinkedHashMap<String, Attachment> images = new LinkedHashMap<>();
    private record Attachment(String id, long created) { }

    BpsClient(BpsGrant grant) { this.grant = grant; }

    public static ProviderDiscovery.Result discover(BpsGrant grant) {
        try (var client = new BpsClient(grant)) {
            return new ProviderDiscovery.Result(client.catalog(), "");
        } catch (Problem e) {
            return new ProviderDiscovery.Result(List.of(), e.getMessage());
        } catch (Exception error) {
            return new ProviderDiscovery.Result(List.of(), "无法连接 BPS 模型目录，请检查网络后重试");
        }
    }

    final class Call implements AutoCloseable {
        private volatile HttpURLConnection pending;
        private volatile boolean cancelled;

        HttpURLConnection start(String route, String type, byte[] body) throws IOException, Problem {
            grant.check();
            if (closed || cancelled) throw new IOException();
            if (!route.equals(ACCESS) && !route.equals("/responses") && !route.equals("/attachments"))
                throw new Problem("不支持的 BPS 接口");
            boolean stream = route.equals("/responses");
            var connection = (HttpURLConnection) new URL(ROOT + route).openConnection();
            pending = connection;
            connections.add(connection);
            try {
                if (closed || cancelled) throw new IOException();
                connection.setUseCaches(false);
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(stream ? 240000 : body == null ? 15000 : 45000);
                connection.setRequestMethod(body == null ? "GET" : "POST");
                connection.setRequestProperty("Accept", stream ? "text/event-stream" : "application/json");
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("User-Agent", "Codex-Native-Android/1");
                connection.setRequestProperty("Authorization", "Bearer " + grant.bearer());
                connection.setRequestProperty("ChatGPT-Account-Id", grant.workspace());
                connection.setRequestProperty("X-OpenAI-Account-Id", grant.workspace());
                connection.setRequestProperty("X-Basispoints-Auth-Mode", "chatgpt");
                connection.setRequestProperty("X-OpenAI-Internal-Basispoints-Client-Agent-Profile", "excel");
                if (!grant.user().isEmpty())
                    connection.setRequestProperty("X-OpenAI-Account-User-Id", grant.user());
                if (body != null) {
                    connection.setRequestProperty("Content-Type", type);
                    connection.setDoOutput(true);
                    connection.setFixedLengthStreamingMode(body.length);
                    try (var out = connection.getOutputStream()) { out.write(body); }
                }
                int status = connection.getResponseCode();
                if (status == 401) throw new Problem(401, "BPS 登录已失效，请重新导入授权 JSON");
                if (status == 403) throw new Problem(403, DENIED);
                if (status == 429) throw new Problem(429, "BPS 已限流或额度不足，请稍后再试");
                if (status == 413) throw new Problem(413, "BPS 请求太大，请减小图片或新建会话");
                if (status == 400 || status == 422)
                    throw new Problem(400, "BPS 不接受当前请求，请检查模型、思考档位或新建会话");
                if (status < 200 || status >= 300)
                    throw new Problem(502, "BPS 服务返回 HTTP " + status);
                if (closed || cancelled) throw new IOException();
                return connection;
            } catch (IOException | Problem | RuntimeException e) {
                release();
                throw e;
            }
        }

        JSONObject json(String route, String type, byte[] body, int limit) throws IOException, Problem {
            try {
                var connection = start(route, type, body);
                if (connection.getContentLengthLong() > limit) throw new Problem("BPS 返回数据过大");
                try (var stream = connection.getInputStream()) {
                    return new JSONObject(read(stream, limit));
                } catch (JSONException | StackOverflowError e) {
                    throw new Problem(502, "BPS 返回的数据格式无效");
                }
            } finally { release(); }
        }

        private void release() {
            var connection = pending;
            pending = null;
            if (connection != null && connections.remove(connection)) connection.disconnect();
        }

        @Override public void close() { cancelled = true; release(); }
    }

    public static String read(InputStream in, int limit) throws IOException, Problem {
        var output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = in.read(buffer)) >= 0;) {
            if (n > limit - output.size()) throw new Problem("数据超过大小限制");
            output.write(buffer, 0, n);
        }
        return output.toString(StandardCharsets.UTF_8.name());
    }

    // Never take the network worker's monitor from the engine queue. An in-flight response
    // remains tagged with its original revision, so it cannot undo a newer invalidation.
    void invalidateCatalog() { catalogRevision = new Object(); }

    private synchronized List<ProviderDiscovery.Item> catalog() throws IOException, Problem {
        grant.check();
        var revision = catalogRevision;
        if (loadedRevision == revision && SystemClock.elapsedRealtime() - loadedAt < 60000) return available;
        try (var call = new Call()) {
            var data = call.json(ACCESS, "", null, 1024 * 1024);
            available = parseCatalog(data);
            loadedAt = SystemClock.elapsedRealtime();
            loadedRevision = revision;
            return available;
        }
    }

    static List<ProviderDiscovery.Item> parseCatalog(JSONObject data) throws Problem {
        if (!Boolean.TRUE.equals(data.opt("allowed"))) throw new Problem(403, DENIED);
        var catalog = data.optJSONObject("model_catalog");
        var restricted = array(catalog, "restricted_models");
        var excluded = new HashSet<String>();
        for (int i = 0; i < restricted.length(); i++) excluded.add(restricted.optString(i));
        var models = array(catalog, "models");
        var items = new ArrayList<ProviderDiscovery.Item>();
        for (int i = 0; i < models.length() && items.size() < 100; i++) {
            var model = models.optJSONObject(i);
            String id = str(model, "id");
            if (model == null || !id.matches("[A-Za-z0-9][A-Za-z0-9_./:@+~-]{0,179}") || excluded.contains(id)
                    || !model.optBoolean("available", true) || !model.optBoolean("enabled", true)
                    || !model.optBoolean("model_picker_enabled", true)) continue;
            String policy = str(model.optJSONObject("policy"), "state");
            if ("disabled".equals(policy) || "unconfigured".equals(policy) || "restricted".equals(policy)) continue;
            excluded.add(id);
            String label = str(model, "label").strip();
            if (label.isEmpty() || label.length() > 100 || label.codePoints().anyMatch(c ->
                    Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)) label = id;
            var levels = new ArrayList<String>();
            JSONArray efforts = array(model, "efforts");
            for (int j = 0; j < efforts.length(); j++) {
                String value = efforts.opt(j) instanceof String ? efforts.optString(j)
                        : str(efforts.optJSONObject(j), "value");
                if (List.of("low", "medium", "high", "xhigh").contains(value) && !levels.contains(value))
                    levels.add(value);
            }
            String preferred = str(model, "default_effort");
            if (!levels.contains(preferred)) preferred = levels.contains("medium") ? "medium"
                    : levels.isEmpty() ? "" : levels.get(0);
            int size = model.optInt("context_window", 0);
            if (size < 1024 || size > 2_000_000) size = 0;
            items.add(new ProviderDiscovery.Item(id, label, size, List.copyOf(levels), preferred));
        }
        if (items.isEmpty()) throw new Problem(403, "此授权没有可用的 BPS 模型");
        return List.copyOf(items);
    }

    ProviderDiscovery.Item model(String id) throws IOException, Problem {
        for (var item : catalog()) if (item.id().equals(id)) return item;
        throw new Problem(403, "此模型未获 BPS 授权，请重新读取模型目录");
    }

    String upload(Call call, String session, String mime, byte[] bytes) throws IOException, Problem {
        String suffix = switch (mime) {
            case "image/jpeg" -> "jpg";
            case "image/png" -> "png";
            case "image/webp" -> "webp";
            case "image/gif" -> "gif";
            default -> throw new Problem("BPS 不支持此图片类型");
        };
        String digest;
        try {
            digest = session + "/" + java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IOException(); }
        long now = SystemClock.elapsedRealtime();
        synchronized (images) {
            var previous = images.get(digest);
            if (previous != null && now - previous.created() < 20 * 60000) return previous.id();
        }
        String boundary = "BpsUpload" + UUID.randomUUID().toString().replace("-", "");
        var start = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"image." + suffix
                + "\"\r\nContent-Type: " + mime + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        var end = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII);
        var body = new ByteArrayOutputStream(start.length + bytes.length + end.length);
        body.write(start);
        body.write(bytes);
        body.write(end);
        String id = str(call.json("/attachments", "multipart/form-data; boundary=" + boundary,
                body.toByteArray(), 65536), "openai_file_id");
        if (!id.matches("file-[A-Za-z0-9_-]{1,180}")) throw new Problem("BPS 未返回有效的图片附件");
        synchronized (images) {
            if (images.size() >= 128) images.remove(images.keySet().iterator().next());
            images.put(digest, new Attachment(id, now));
        }
        return id;
    }

    @Override public void close() {
        closed = true;
        for (var connection : connections) if (connections.remove(connection)) connection.disconnect();
        synchronized (images) { images.clear(); }
    }
}
