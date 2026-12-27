package com.ai.codex.nativechat.skydive;

import com.ai.codex.nativechat.provider.BpsClient;
import com.ai.codex.nativechat.provider.BpsGrant;
import com.ai.codex.nativechat.provider.ProviderProfiles;
import com.ai.codex.nativechat.provider.ProviderRuntime;

import android.content.Context;
import com.ai.codex.BuildConfig;
import com.ai.codex.CodexStoragePaths;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;
import static com.ai.codex.nativechat.transport.Protocol.*;

/** One explicitly selected ChatGPT profile. The service never receives a bearer in an Intent. */
public final class SkydiveLink {
    public static final class Problem extends IOException {
        Problem(String hint) { super(hint); }
    }

    private final Context app;
    private final ProviderProfiles.Entry profile;
    public final SkydiveEffort requested;
    public final SkydiveOptions.Speed speed;
    private volatile SkydiveOptions.Speed reportedSpeed;
    private volatile SkydiveEffort reported;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private volatile HttpsURLConnection inFlight;

    public SkydiveLink(Context app, ProviderProfiles.Entry profile, SkydiveOptions options) {
        this.app = app.getApplicationContext();
        this.profile = profile;
        this.requested = options.effort();
        this.speed = options.speed();
    }

    public void observeSession(JSONObject session) {
        var level = SkydiveEffort.fromSession(session);
        if (level != null) reported = level;
        if (session != null && session.has("model")) reportedSpeed = SkydiveOptions.Speed.reported(session);
    }

    public SkydiveEffort reported() { return reported; }
    public SkydiveOptions.Speed reportedSpeed() { return reportedSpeed; }

    public void stopSending() { cancelled.set(true); }

    public void cancel() {
        stopSending();
        var connection = inFlight;
        if (connection != null) connection.disconnect();
    }

    private BpsGrant credentials() throws Problem {
        if (profile == null || profile.api()) throw new Problem("请先切换到已登录的 ChatGPT 账号。");
        try {
            String login;
            if (!profile.primary()) login = ProviderRuntime.readLogin(app, profile);
            else {
                var path = CodexStoragePaths.codexHome(app).resolve("auth.json");
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 1048576)
                    throw new IOException();
                try (var in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                    login = BpsClient.read(in, 1048576);
                }
            }
            // Parse only the selected Codex OAuth login. Never use a separate BPS grant or refresh token.
            var grant = BpsGrant.login(login);
            if (grant.expiry() <= System.currentTimeMillis() / 1000L)
                throw new Problem("ChatGPT 登录已过期，请刷新登录后再连接。");
            return grant;
        } catch (Problem problem) { throw problem; }
        catch (Exception unavailable) { throw new Problem("当前账号没有可用的 ChatGPT 登录，请在「模型与供应商」重新登录。"); }
    }

    private JSONObject session(String offer) {
        // The computer field selects a desktop key/gesture vocabulary. Map Windows-style shortcuts on Android.
        var timing = object("client_monotonic", true, "client_action_freshness", true, "sleep_mode", "relative");
        var computer = object("timing", timing, "drawing", object("supported", new JSONArray()),
                "previews", new JSONArray(), "reasoning_effort", requested.wire, "platform", "windows",
                "command_extensions", new JSONArray().put("confirm").put("hangup"));
        return object("transport", object("sdp", offer, "type", "webrtc"),
                "session", object("type", "skydive", "computer", computer, "model", speed.model));
    }

    /** Only send the offer and credentials to the fixed HTTPS endpoint. No redirects or error-body logging. */
    String exchange(String offer) throws IOException {
        if (cancelled.get()) throw new IOException();
        var login = credentials();
        var bytes = session(offer).toString().getBytes(StandardCharsets.UTF_8);
        var c = (HttpsURLConnection) new URL("https://chatgpt.com/realtime/sd").openConnection();
        inFlight = c;
        try {
            if (cancelled.get()) throw new IOException();
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(12000);
            c.setReadTimeout(25000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(bytes.length);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("User-Agent", "Codex-Native/" + BuildConfig.VERSION_NAME + " (Android)");
            c.setRequestProperty("X-Skydive-Preview", "1");
            c.setRequestProperty("Authorization", "Bearer " + login.bearer());
            c.setRequestProperty("ChatGPT-Account-ID", login.workspace());
            try (var out = c.getOutputStream()) {
                if (cancelled.get()) throw new IOException();
                out.write(bytes);
            }
            int status = c.getResponseCode();
            if (status < 200 || status >= 300) throw new Problem(switch (status) {
                case 400, 422 -> speed == SkydiveOptions.Speed.FAST
                        ? "服务器拒绝了本次会话参数（" + status + "），可关闭快速模式后重试。"
                        : "服务器拒绝了本次会话参数（" + status + "）。";
                case 401 -> "登录凭据无效或过期（401），请重新登录 ChatGPT。";
                case 403 -> "服务端拒绝访问 Skydive（403），请核对账号、工作区权限和可用地区。";
                case 404 -> "服务端未开放此 Skydive 接口（404）。";
                case 429 -> "服务请求过多或额度不足（429），请稍后重试。";
                default -> "Skydive 会话协商失败（HTTP " + status + "）。";
            });
            try (var in = c.getInputStream()) {
                var response = new JSONObject(BpsClient.read(in, 1048576));
                observeSession(response.optJSONObject("session"));
                String answer = str(response.optJSONObject("transport"), "sdp");
                if (!str(response.optJSONObject("session"), "id").isBlank() && answer.startsWith("v=0")
                        && answer.contains("m=application ") && answer.contains("m=video ")
                        && answer.toUpperCase(java.util.Locale.ROOT).contains("H264/90000")
                        && !answer.contains("m=video 0 ")) return answer;
            } catch (org.json.JSONException | BpsGrant.Problem invalid) { /* Only show a bounded error. */ }
            throw new Problem("服务端未返回可用的 H.264 视频和控制通道。");
        } finally {
            inFlight = null;
            c.disconnect();
        }
    }
}
