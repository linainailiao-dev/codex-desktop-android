package com.ai.codex.nativechat.provider;

import static com.ai.codex.nativechat.transport.Protocol.*;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.json.JSONException;
import org.json.JSONObject;

/** Only the selected access grant is used for BPS. Never rotate a Codex or another client's refresh token. */
public record BpsGrant(String bearer, String workspace, String user, String client, long expiry, boolean free) {
    // Identifier used to recognize an existing Excel grant, never to initiate a login as that client.
    static final String EXCEL = "app_fnr0pYvVwwFDocDumLG3H2Bp";
    public static final String NEED = "缺少 BPS 授权，请选择自己的 Excel 授权 JSON";
    public static final String FREE = "Free 账号不支持 BPS 直连";
    public static final String EXPIRED = "BPS 授权已过期，请重新导入同一账号的授权 JSON";
    public static final String MISMATCH = "授权与当前账号或工作区不匹配，请检查 JSON";
    public static final String INVALID = "授权信息不完整，请检查 JSON 中的工作区和登录令牌";

    public static final class Problem extends Exception {
        final int status;
        Problem(String hint) { this(400, hint); }
        Problem(int status, String hint) { super(hint); this.status = status; }
    }

    @Override public String toString() { return "BPS[private]"; }

    static JSONObject claims(String token) throws JSONException {
        if (token.length() > 65536 || !token.matches("[A-Za-z0-9_-]+[.][A-Za-z0-9_-]+[.][A-Za-z0-9_-]+"))
            throw new JSONException("Invalid grant");
        String payload = token.substring(token.indexOf('.') + 1, token.lastIndexOf('.'));
        try { return new JSONObject(new String(Base64.getUrlDecoder().decode(payload), StandardCharsets.UTF_8)); }
        catch (IllegalArgumentException bad) { throw new JSONException("Invalid grant"); }
    }

    static String client(JSONObject claims) {
        return str(claims, "client_id").isBlank() ? str(claims, "azp") : str(claims, "client_id");
    }

    // Claims are used for consistency checks and routing only. The remote permission check is mandatory.
    static BpsGrant from(String token, String declaredWorkspace, String declaredClient, String plan) throws Problem {
        try {
            var claims = claims(token);
            String client = client(claims);
            if (!declaredClient.isEmpty() && !client.isEmpty() && !client.equals(declaredClient)) throw new Problem(MISMATCH);
            if (client.isEmpty()) client = declaredClient;
            var details = claims.optJSONObject("https://api.openai.com/auth");
            String workspace = str(details, "chatgpt_account_id");
            if (workspace.isEmpty()) workspace = declaredWorkspace;
            if (!declaredWorkspace.isEmpty() && !workspace.equals(declaredWorkspace)) throw new Problem(MISMATCH);
            String user = str(details, "chatgpt_user_id");
            if (user.isEmpty()) user = str(details, "user_id");
            if (!workspace.matches("[a-zA-Z0-9_-]{1,160}") || !user.matches("[a-zA-Z0-9_-]{0,160}"))
                throw new Problem(INVALID);
            long expiry = claims.optLong("exp", 0);
            if (expiry <= 0) throw new Problem(INVALID);
            boolean free = "free".equalsIgnoreCase(plan.strip())
                    || "free".equalsIgnoreCase(str(details, "chatgpt_plan_type").strip());
            return new BpsGrant(token, workspace, user, client, expiry, free);
        } catch (JSONException invalid) { throw new Problem(INVALID); }
    }

    public static BpsGrant login(String json) throws Problem {
        try {
            var tokens = new JSONObject(json).optJSONObject("tokens");
            if (tokens == null) throw new Problem(NEED);
            return from(str(tokens, "access_token"), str(tokens, "account_id"), "", "");
        } catch (JSONException invalid) { throw new Problem(NEED); }
    }

    public void check() throws Problem {
        if (free) throw new Problem(FREE);
        if (expiry <= System.currentTimeMillis() / 1000L) throw new Problem(401, EXPIRED);
    }

    public void sameAccount(BpsGrant other) throws Problem {
        if (other.free || free) throw new Problem(FREE);
        if (!workspace.equals(other.workspace) || (!user.isEmpty() && !other.user.isEmpty() && !user.equals(other.user)))
            throw new Problem(MISMATCH);
    }

    String serialize() {
        return object("access", bearer, "workspace", workspace, "client", client).toString();
    }

    static BpsGrant restore(String encoded) throws JSONException, Problem {
        var data = new JSONObject(encoded);
        return from(data.getString("access"), data.getString("workspace"), data.getString("client"), "");
    }
}
