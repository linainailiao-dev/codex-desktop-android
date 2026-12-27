package com.ai.codex.nativechat;

import static com.ai.codex.nativechat.transport.Protocol.*;

import java.net.URI;
import java.util.Set;
import org.json.JSONObject;

/** Credentials and OAuth callbacks belong to the local Codex CLI, never to SharedPreferences. */
final class CodexAccount {
    static final String BROWSER = "chatgpt", DEVICE = "chatgptDeviceCode", KEY = "apiKey";
    record Login(String id, String url, String code) {
        @Override public String toString() { return "Login[private]"; }
    }
    record State(String type, String email, String plan, String workspace, boolean required, boolean loaded,
                 boolean reading, boolean busy, Login login, String status, boolean failed, AccountQuota.State quota) {
        static State empty() { return new State("", "", "", "", true, false, false, false, null, "", false, AccountQuota.State.empty()); }
        boolean signedIn() { return !type.isEmpty(); }
        String planName() {
            return switch (plan) {
                case "self_serve_business_prolite" -> "Business Pro Lite";
                case "self_serve_business_usage_based" -> "Business";
                case "prolite" -> "Pro Lite";
                case "promax" -> "Pro Max";
                case "", "unknown" -> "";
                default -> Character.toUpperCase(plan.charAt(0)) + plan.substring(1).replace('_', ' ');
            };
        }
        String title() {
            if (!loaded) return reading ? "正在读取账号…" : "账号与登录";
            return switch (type) {
                case BROWSER -> email.isEmpty() ? "ChatGPT 账号" : email;
                case KEY -> "OpenAI API Key";
                case "" -> required ? "登录 Codex" : "使用服务商配置";
                default -> type;
            };
        }
        @Override public String toString() { return "Account[loaded=" + loaded + ", busy=" + busy + "]"; }
    }

    private final ChatSession.Rpc rpc;
    private final Runnable modelsChanged;
    private final AccountQuota quota;
    private boolean pendingQuota, forceQuota;
    private String type = "", email = "", plan = "", workspace = "", status = "";
    private boolean required = true, loaded, reading, busy, failed;
    private int revision;
    private Login login;

    CodexAccount(ChatSession.Rpc rpc, Runnable modelsChanged, java.util.function.LongSupplier now) {
        quota = new AccountQuota(rpc, now);
        this.rpc = rpc;
        this.modelsChanged = modelsChanged;
    }

    State state() { return new State(type, email, plan, workspace, required, loaded, reading, busy, login, status, failed, quota.state()); }

    void clearQuota() { quota.clear(); }

    void gateway(String channel, AccountQuota.GatewayReader reader) { quota.gateway(channel, reader); }

    void readQuota(boolean force) {
        if (quota.state().gateway() != null) {
            quota.read(force);
            return;
        }
        if (reading) {
            pendingQuota = true;
            forceQuota |= force;
        } else if (loaded && !busy && !type.isEmpty()) quota.read(force);
    }

    void refresh() {
        int request = ++revision;
        reading = true;
        rpc.call("account/read", object("refreshToken", false), (result, error) -> {
            if (request != revision) return;
            reading = false;
            if (error != null) {
                loaded = false;
                quota.clear();
                pendingQuota = forceQuota = false;
                fail("无法读取账号状态，请刷新重试。");
                return;
            }
            JSONObject account = result.optJSONObject("account");
            String next = str(account, "type"), address = str(account, "email");
            boolean changed = loaded && (!type.equals(next) || !address.equals(email)
                    || !workspace.equals(str(account, "workspaceName")) || !plan.equals(str(account, "planType")));
            if (changed || next.isEmpty()) quota.clear();
            if (!loaded && failed) { status = ""; failed = false; }
            type = next;
            email = address;
            workspace = str(account, "workspaceName");
            plan = str(account, "planType");
            loaded = true;
            required = result.optBoolean("requiresOpenaiAuth", true);
            if (changed) modelsChanged.run();
            if (pendingQuota) readQuota(forceQuota);
            pendingQuota = forceQuota = false;
        });
    }

    static boolean allowedUrl(String value) {
        try {
            URI uri = URI.create(value);
            return value.length() <= 8192 && "https".equals(uri.getScheme()) && uri.getRawUserInfo() == null
                    && (uri.getPort() == -1 || uri.getPort() == 443) && uri.getHost() != null
                    && Set.of("auth.openai.com", "chatgpt.com", "auth0.openai.com").contains(uri.getHost());
        } catch (IllegalArgumentException invalid) { return false; }
    }

    private void start() { busy = true; failed = false; status = ""; quota.clear(); }
    private void fail(String message) { failed = true; status = message; }

    void begin(String method, String key, ChatSettings.State settings) {
        if (busy || login != null || !Set.of(BROWSER, DEVICE, KEY).contains(method)) return;
        if (!settings.loaded() || !settings.provider().equals("openai")) {
            fail("请先将默认服务商设为 OpenAI。");
            return;
        }
        boolean api = KEY.equals(method);
        String forced = settings.get("forced_login_method");
        if (api && "chatgpt".equals(forced) || !api && "api".equals(forced)) {
            fail("当前配置限制了可用的登录方式。");
            return;
        }
        if (api && (key.isBlank() || key.length() > 4096 || key.codePoints().anyMatch(c ->
                Character.isWhitespace(c) || Character.isISOControl(c)))) {
            fail("请输入完整的 API Key，不能包含空格或换行。");
            return;
        }
        start();
        rpc.call("account/login/start", object("type", method, "apiKey", api ? key : null), (result, error) -> {
            busy = false;
            if (error != null || !method.equals(str(result, "type"))) {
                fail(api ? "API Key 未能保存，请检查账号配置。" : "启动登录失败，请检查网络或尝试另一种登录方式。");
                return;
            }
            if (api) {
                status = "API Key 已交给本地 Codex 保存，首次请求时验证可用性。";
                modelsChanged.run();
                refresh();
                return;
            }
            boolean device = DEVICE.equals(method);
            String id = str(result, "loginId");
            String url = str(result, device ? "verificationUrl" : "authUrl");
            String code = device ? str(result, "userCode") : "";
            if (id.isEmpty() || !allowedUrl(url) || (device && !code.matches("[a-zA-Z0-9-]{4,32}"))) {
                if (!id.isEmpty()) rpc.call("account/login/cancel", object("loginId", id), (r, e) -> { });
                fail("无法确认登录地址，请重试。");
                return;
            }
            login = new Login(id, url, code);
            status = "请在浏览器中完成登录，再返回这里。";
        });
    }

    void cancel() {
        if (login == null || busy) return;
        String id = login.id();
        start();
        rpc.call("account/login/cancel", object("loginId", id), (result, error) -> {
            busy = false;
            if (login == null || !id.equals(login.id())) return;
            if (error != null) { fail("无法取消登录，请重试。"); return; }
            login = null;
            status = "登录流程已结束。";
            refresh();
        });
    }

    void logout() {
        if (busy || login != null || !loaded || type.isEmpty()) return;
        start();
        rpc.call("account/logout", object(), (result, error) -> {
            busy = false;
            if (error != null) { fail("未能退出账号，请检查登录状态。"); return; }
            status = "已请求退出登录。";
            modelsChanged.run();
            refresh();
        });
    }

    void notification(String method, JSONObject params) {
        if ("account/rateLimits/updated".equals(method)) {
            if (loaded && !busy && !reading && !type.isEmpty()) quota.update(params);
            return;
        }
        if ("account/updated".equals(method)) {
            quota.clear();
            refresh();
        }
        if (!"account/login/completed".equals(method) || login == null
                || !login.id().equals(str(params, "loginId"))) return;
        login = null;
        failed = false;
        if (params.optBoolean("success")) {
            status = "登录成功。";
            modelsChanged.run();
        } else fail("登录已取消、失败或过期，请重试。");
        refresh();
    }
}
