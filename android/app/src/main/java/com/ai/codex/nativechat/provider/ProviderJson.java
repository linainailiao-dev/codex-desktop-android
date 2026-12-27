package com.ai.codex.nativechat.provider;

import static com.ai.codex.nativechat.provider.ProviderProfiles.*;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Parse local account documents, retaining only fields needed by the selected provider. */
public final class ProviderJson {
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final String CODEX_CLIENT = "app_EMoamEEZ73f0CkXaXp7hrann";
    private static final String ISSUER = "https://auth.openai.com";
    private static final String OTHER_CLIENT = "此登录来自其他客户端，请使用 Codex 或 Excel 授权 JSON。";

    public record Login(String json, boolean temporary, BpsGrant excel, boolean free) {
        public boolean excelOnly() { return json.isEmpty() && excel != null; }
        @Override public String toString() { return "Local login[private]"; }
    }

    public record Account(String label, Login login, String key, String endpoint, List<ProviderDiscovery.Item> models,
                   boolean bps) {
        public String kind() {
            if (login != null && login.excelOnly()) return "Excel / BPS 直连";
            if (login != null) return login.temporary() ? "ChatGPT · 临时登录" : "ChatGPT";
            return bps ? "Sub2API · BPS 兼容" : "API Key";
        }
        @Override public String toString() { return "Local account[private]"; }
    }

    public record Selection(List<Account> accounts, int skipped, String message) {
        @Override public String toString() { return "Local import[private]"; }
    }

    private ProviderJson() { }

    private static String field(JSONObject data, String... names) {
        if (data != null) for (String name : names) {
            if (data.opt(name) instanceof String text && !text.isBlank()) return text.strip();
        }
        return "";
    }

    private static JSONObject nested(JSONObject row, String... names) {
        for (String name : names) {
            JSONObject data = row.optJSONObject(name);
            if (data != null) return data;
        }
        return row;
    }

    public static Selection parse(String text) {
        var accounts = new ArrayList<Account>();
        String message = "请使用 Codex 登录 JSON、Sub2API 账号导出或 API Key 配置";
        int skipped = 0;
        try {
            if (text.length() > MAX_BYTES) return new Selection(List.of(), 0, "JSON 文件不能超过 2 MB");
            JSONTokener reader = new JSONTokener(text);
            Object root = reader.nextValue();
            if (reader.nextClean() != 0) throw new JSONException("JSON");
            if (root instanceof JSONObject wrapper && wrapper.optJSONObject("data") != null
                    && wrapper.optJSONObject("data").has("accounts")) root = wrapper.optJSONObject("data");
            JSONArray rows = root instanceof JSONArray list ? list
                    : root instanceof JSONObject object && object.optJSONArray("accounts") != null
                    ? object.optJSONArray("accounts") : new JSONArray().put(root);
            if (rows.length() > 500) return new Selection(List.of(), 0, "单个文件最多读取 500 个账号，请分批导出");
            for (int i = 0; i < rows.length(); i++) {
                try {
                    var row = rows.optJSONObject(i);
                    if (row == null) { skipped++; continue; }
                    var account = account(row);
                    if (account == null) skipped++;
                    else accounts.add(account);
                } catch (IllegalArgumentException | JSONException invalid) {
                    skipped++;
                    if (invalid instanceof IllegalArgumentException && invalid.getMessage() != null)
                        message = invalid.getMessage();
                }
            }
        } catch (Exception | StackOverflowError invalid) {
            return new Selection(List.of(), 0, "无法读取 JSON，请检查文件内容和格式");
        }
        return new Selection(List.copyOf(accounts), skipped, message);
    }

    private static Account account(JSONObject row) throws JSONException {
        String platform = field(row, "platform").toLowerCase(Locale.ROOT);
        if (!platform.isEmpty() && !List.of("openai", "codex", "chatgpt", "sub2api").contains(platform)) return null;
        JSONObject data = nested(row, "credentials", "tokens", "session_info", "auth");
        data = nested(data, "tokens", "session_info");
        String access = field(data, "access_token", "accessToken");
        String refresh = field(data, "refresh_token", "refreshToken");
        String identity = field(data, "id_token", "idToken");
        String key = field(data, "OPENAI_API_KEY", "api_key", "apiKey", "SUB2API_API_KEY");
        String label = field(row, "name", "label");
        var extra = row.optJSONObject("extra");
        boolean bps = row.optBoolean("bps", false) || row.optBoolean("bpsCompatibility", false)
                || data.optBoolean("bps", false) || data.optBoolean("bpsCompatibility", false)
                || row.optBoolean("openai_excel_bps", false) || data.optBoolean("openai_excel_bps", false)
                || extra != null && extra.optBoolean("openai_excel_bps", false);
        if (!access.isEmpty() || !refresh.isEmpty() || !identity.isEmpty()) {
            if (access.isEmpty()) throw new IllegalArgumentException("缺少 access_token，请使用完整的 Codex 会话 JSON");
            var login = login(row, data, access, refresh, identity);
            if (label.isBlank()) label = field(data, "email");
            return new Account(safeLabel(label, login.excelOnly() ? "Excel BPS" : "ChatGPT", access, refresh, identity),
                    login, "", "", List.of(), bps || login.excelOnly());
        }
        if (key.isEmpty()) return null;
        if (!validKey(key) || key.startsWith("{") || key.startsWith("["))
            throw new IllegalArgumentException("配置中的 API Key 格式无效");
        String address = field(data, "base_url", "baseURL", "baseUrl", "endpoint", "OPENAI_BASE_URL");
        if (address.isEmpty()) address = field(row, "base_url", "baseURL", "baseUrl", "endpoint", "OPENAI_BASE_URL");
        if (!address.isEmpty()) {
            if (address.contains(key)) throw new IllegalArgumentException("请从接口地址中移除密钥");
            String full = address.contains("://") ? address : "https://" + address;
            try { address = endpoint(full); }
            catch (IllegalArgumentException invalid) { address = sub2Endpoint(full); }
        }
        var models = new ArrayList<ProviderDiscovery.Item>();
        String model = field(row, "model", "model_id");
        if (model.isEmpty()) model = field(data, "model", "model_id");
        if (!model.isBlank() && !model.contains(key) && model.matches("[A-Za-z0-9][A-Za-z0-9_./:@+~-]{0,179}"))
            models.add(new ProviderDiscovery.Item(model, model));
        JSONArray ids = row.optJSONArray("models");
        if (ids == null) ids = data.optJSONArray("models");
        if (ids != null) models.addAll(ProviderDiscovery.parse(ids.toString(), key).items());
        return new Account(safeLabel(label, "", key), null, key, address, List.copyOf(models), bps);
    }

    private static String safeLabel(String value, String fallback, String... secrets) {
        for (String secret : secrets) if (!secret.isEmpty() && value.contains(secret)) return fallback;
        try { return name(value); }
        catch (IllegalArgumentException invalid) { return fallback; }
    }

    // This is a format check only. Account identity and permission are verified by the login service.
    private static void checkJwt(String token) {
        String error = "会话令牌格式无效，请重新导出登录 JSON";
        if (token.length() > 65536 || !token.matches("[A-Za-z0-9_-]+[.][A-Za-z0-9_-]+[.][A-Za-z0-9_-]+"))
            throw new IllegalArgumentException(error);
        try {
            String payload = token.substring(token.indexOf('.') + 1, token.lastIndexOf('.'));
            new JSONObject(new String(Base64.getUrlDecoder().decode(payload), java.nio.charset.StandardCharsets.UTF_8));
        } catch (IllegalArgumentException | JSONException invalid) { throw new IllegalArgumentException(error); }
    }

    private static Login login(JSONObject row, JSONObject data, String access, String refresh, String identity)
            throws JSONException {
        var source = data.optJSONObject("oauth_provenance");
        checkJwt(access);
        JSONObject claims = BpsGrant.claims(access);
        String clientId = BpsGrant.client(claims);
        boolean declared = false;
        // Never redirect a refresh to an issuer from an imported document.
        for (var part : new JSONObject[]{row, data, source}) {
            String issuer = field(part, "issuer");
            String client = field(part, "client_id", "clientId");
            if (!issuer.isEmpty() && !issuer.equals(ISSUER) && !issuer.equals(ISSUER + "/"))
                throw new IllegalArgumentException(OTHER_CLIENT);
            if (!client.isEmpty()) {
                declared = true;
                if (!clientId.isEmpty() && !clientId.equals(client)) throw new IllegalArgumentException(BpsGrant.MISMATCH);
                clientId = client;
            }
        }
        boolean excel = BpsGrant.EXCEL.equals(clientId);
        if (!excel && !clientId.isEmpty() && !clientId.equals(CODEX_CLIENT) && (declared || !refresh.isEmpty()))
            throw new IllegalArgumentException(OTHER_CLIENT);
        if (!identity.isEmpty()) checkJwt(identity);
        if (refresh.length() > 16384 || !refresh.chars().allMatch(c -> c >= 33 && c <= 126))
            throw new IllegalArgumentException("刷新令牌格式无效，请重新导出");
        String workspace = field(data, "chatgpt_account_id", "account_id", "accountId");
        if (workspace.isEmpty()) workspace = field(row, "chatgpt_account_id", "account_id", "accountId");
        if (workspace.isEmpty()) workspace = field(row.optJSONObject("account"), "id");
        var auth = claims.optJSONObject("https://api.openai.com/auth");
        if (workspace.isBlank()) workspace = field(auth, "chatgpt_account_id");
        boolean free = "free".equalsIgnoreCase(field(row, "plan_type")) || "free".equalsIgnoreCase(field(data, "plan_type"))
                || "free".equalsIgnoreCase(field(auth, "chatgpt_plan_type"));
        if (excel) {
            try {
                BpsGrant grant = BpsGrant.from(access, workspace, clientId, free ? "free" : "");
                return new Login("", true, grant, free);
            } catch (BpsGrant.Problem error) { throw new IllegalArgumentException(error.getMessage()); }
        }
        if (!workspace.isEmpty() && !workspace.matches("[a-zA-Z0-9_-]{1,160}"))
            throw new IllegalArgumentException("账号的工作区编号无效");
        // Access-only sessions follow Codex's external-token format and cannot refresh automatically.
        boolean temporary = refresh.isEmpty();
        if (temporary && workspace.isEmpty()) throw new IllegalArgumentException("临时登录还需要 account_id 工作区编号");
        String last = field(row, "last_refresh");
        if (last.isBlank()) last = field(data, "last_refresh");
        Instant refreshed;
        try { refreshed = last.isEmpty() ? Instant.now() : Instant.parse(last); }
        catch (DateTimeParseException invalid) { throw new IllegalArgumentException("last_refresh 时间无效"); }
        var tokens = new JSONObject().put("id_token", identity.isEmpty() ? access : identity)
                .put("access_token", access).put("refresh_token", refresh);
        if (!workspace.isEmpty()) tokens.put("account_id", workspace);
        if (source != null && !temporary) tokens.put("oauth_provenance",
                new JSONObject().put("issuer", ISSUER).put("client_id", CODEX_CLIENT));
        String document = new JSONObject().put("auth_mode", temporary ? "chatgptAuthTokens" : "chatgpt")
                .put("tokens", tokens).put("last_refresh", refreshed.toString()).toString();
        return new Login(document, temporary, null, free);
    }
}
