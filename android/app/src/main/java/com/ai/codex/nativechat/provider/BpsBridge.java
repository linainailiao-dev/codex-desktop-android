package com.ai.codex.nativechat.provider;

import static com.ai.codex.nativechat.transport.Protocol.*;
import static com.ai.codex.nativechat.provider.BpsGrant.Problem;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** A process-scoped Responses endpoint for the bundled CLI. The upstream credential never enters its environment. */
public final class BpsBridge implements AutoCloseable {
    private static final int MAX_BODY = 24 * 1024 * 1024;
    private final ServerSocket listener;
    private final String localKey;
    private final BpsClient client;
    private volatile List<String> models;
    private final Set<Socket> active = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, 4, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), runnable -> new Thread(runnable, "bps-request"));

    public BpsBridge(BpsGrant grant, List<String> selected) throws IOException {
        models = List.copyOf(selected);
        client = new BpsClient(grant);
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        localKey = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        listener = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        new Thread(this::accept, "bps-loopback").start();
    }

    String baseUrl() { return "http://127.0.0.1:" + listener.getLocalPort() + "/v1"; }
    public String localKey() { return localKey; }

    // The caller keeps the same grant and CLI. Publish permissions invalidation before the new IDs.
    public synchronized void updateModels(List<String> selected) {
        var next = List.copyOf(selected);
        if (!models.containsAll(next)) client.invalidateCatalog();
        models = next;
    }

    private void accept() {
        while (!listener.isClosed()) {
            Socket peer;
            try { peer = listener.accept(); }
            catch (IOException stopped) { return; }
            active.add(peer);
            var snapshot = models;
            try { workers.execute(() -> serve(peer, snapshot)); }
            catch (RejectedExecutionException busy) { release(peer); }
        }
    }

    private void release(Socket peer) {
        active.remove(peer);
        try { peer.close(); } catch (IOException ignored) { }
    }

    private static String line(InputStream input, int max) throws IOException {
        StringBuilder buffer = new StringBuilder();
        for (int n; buffer.length() < max; ) {
            n = input.read();
            if (n == '\r' && input.read() == '\n') return buffer.toString();
            if (n < 32 || n > 126) throw new IOException();
            buffer.append((char) n);
        }
        throw new IOException();
    }

    private static byte[] readBody(InputStream input, String length, String mode) throws IOException, Problem {
        if (!mode.isEmpty() && (!mode.equalsIgnoreCase("chunked") || length != null)) throw new IOException();
        if (mode.isEmpty() && (length == null || !length.matches("[0-9]{1,9}"))) throw new IOException();
        if (mode.isEmpty()) {
            int size = Integer.parseInt(length);
            if (size > MAX_BODY) throw new Problem(413, "请求过大，请减少图片或缩短对话");
            byte[] raw = new byte[size];
            new java.io.DataInputStream(input).readFully(raw);
            return raw;
        }
        var result = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        while (true) {
            String size = line(input, 16);
            if (!size.matches("[0-9a-fA-F]{1,7}")) throw new IOException();
            int n = Integer.parseInt(size, 16);
            if (n > MAX_BODY - result.size()) throw new Problem(413, "请求过大，请减少图片或缩短对话");
            if (n == 0) {
                if (!line(input, 4).isEmpty()) throw new IOException();
                break;
            }
            while (n > 0) {
                int count = input.read(buffer, 0, Math.min(buffer.length, n));
                if (count < 1) throw new IOException();
                result.write(buffer, 0, count);
                n -= count;
            }
            if (!line(input, 4).isEmpty()) throw new IOException();
        }
        return result.toByteArray();
    }

    private static void headers(OutputStream out, int status, int length) throws IOException {
        String type = length < 0 ? "text/event-stream" : "application/json";
        String lines = "HTTP/1.1 " + status + (status == 200 ? " OK" : " Error") + "\r\nContent-Type: " + type
                + "; charset=utf-8\r\nCache-Control: no-store\r\nConnection: close\r\n"
                + (length < 0 ? "" : "Content-Length: " + length + "\r\n") + "\r\n";
        out.write(lines.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static void json(OutputStream out, int status, JSONObject value) throws IOException {
        byte[] data = value.toString().getBytes(StandardCharsets.UTF_8);
        headers(out, status, data.length);
        out.write(data);
        out.flush();
    }

    private void serve(Socket peer, List<String> selected) {
        try (var call = client.new Call()) {
            peer.setSoTimeout(12000);
            peer.setTcpNoDelay(true);
            var input = new BufferedInputStream(peer.getInputStream());
            var output = peer.getOutputStream();
            if (!peer.getInetAddress().isLoopbackAddress() || listener.isClosed()) return;
            String[] request = line(input, 2048).split(" ");
            if (request.length != 3 || !request[2].equals("HTTP/1.1")) return;
            var fields = new HashMap<String, String>();
            int budget = 65536;
            while (true) {
                String header = line(input, Math.min(16384, budget));
                if (header.isEmpty()) break;
                budget -= header.length() + 2;
                int colon = header.indexOf(':');
                if (colon <= 0 || budget <= 0) return;
                String name = header.substring(0, colon).toLowerCase(Locale.ROOT);
                if (!name.matches("[a-z0-9_-]+")) return;
                if (fields.put(name, header.substring(colon + 1).strip()) != null
                        && Set.of("host", "authorization", "content-length", "transfer-encoding").contains(name)) return;
            }
            if (!("127.0.0.1:" + listener.getLocalPort()).equals(fields.get("host")) || fields.containsKey("origin")
                    || !MessageDigest.isEqual(("Bearer " + localKey).getBytes(StandardCharsets.US_ASCII),
                    fields.getOrDefault("authorization", "").getBytes(StandardCharsets.US_ASCII))) return;
            String path = request[1];
            if (request[0].equals("GET") && (path.equals("/v1/models") || path.startsWith("/v1/models?"))) {
                JSONArray list = new JSONArray();
                for (String id : selected) list.put(object("id", id, "object", "model"));
                json(output, 200, object("object", "list", "data", list));
                return;
            }
            boolean compact = path.equals("/v1/responses/compact");
            if (!request[0].equals("POST") || (!compact && !path.equals("/v1/responses"))) {
                json(output, 404, object("error", object("message", "BPS 直连不支持此接口")));
                return;
            }
            if ("100-continue".equalsIgnoreCase(fields.get("expect"))) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                output.flush();
            }
            BpsStream events = null;
            boolean streaming = false;
            try {
                byte[] raw = readBody(input, fields.get("content-length"), fields.getOrDefault("transfer-encoding", ""));
                JSONObject source = switch (fields.getOrDefault("content-encoding", "").toLowerCase(Locale.ROOT)) {
                    case "", "identity" -> new JSONObject(new String(raw, StandardCharsets.UTF_8));
                    case "gzip" -> {
                        try (var gzip = new GZIPInputStream(new ByteArrayInputStream(raw))) {
                            yield new JSONObject(BpsClient.read(gzip, MAX_BODY));
                        }
                    }
                    default -> throw new Problem(415, "BPS 不支持此请求压缩格式");
                };
                // This server handles exactly one request per connection. Closing the CLI stream cancels HTTPS.
                peer.setSoTimeout(0);
                new Thread(() -> {
                    try { input.read(); } catch (IOException disconnected) { /* socket closed */ }
                    call.close();
                }, "bps-cancel").start();
                var prepared = new BpsRequest(source, compact, fields.getOrDefault("session_id", ""), client, call, selected);
                var upstream = call.start("/responses", "application/json", prepared.body);
                try (var stream = upstream.getInputStream()) {
                    events = new BpsStream(prepared, output);
                    if (prepared.stream) {
                        headers(output, 200, -1);
                        streaming = true;
                    }
                    var terminal = events.read(stream);
                    if (!prepared.stream) json(output, 200, terminal);
                }
            } catch (Exception | StackOverflowError error) {
                String hint = error instanceof Problem p ? p.getMessage()
                        : error instanceof SocketTimeoutException ? "BPS 请求超时，请稍后重试"
                        : error instanceof JSONException ? "BPS 请求或返回的数据格式不正确" : "BPS 连接中断，请检查网络";
                if (streaming && events != null) events.failure(hint);
                else json(output, error instanceof Problem p ? p.status : 502,
                        object("error", object("type", "bps_error", "message", hint)));
            }
        } catch (IOException | RuntimeException ignored) { /* Cancelled or invalid loopback connection. */ }
        finally { release(peer); }
    }

    @Override public void close() {
        try { listener.close(); } catch (IOException ignored) { }
        for (var peer : active) release(peer);
        workers.shutdownNow();
        client.close();
    }
}
