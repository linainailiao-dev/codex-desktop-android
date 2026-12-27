package com.ai.codex.nativechat;

import static com.ai.codex.nativechat.transport.Protocol.*;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

/** Per-conversation permissions. Changing these never writes the user's config or resolves a pending approval. */
final class ChatAccess {
    enum Mode {
        DEFAULT("默认权限", "沿用现有的项目与用户配置，由后端在首次发送时确认读写范围。", "", "user", "", ""),
        ASK("请求批准", "允许在工作区内操作。需要额外权限时，由你批准或拒绝。", "on-request", "user",
                "workspace-write", "workspaceWrite"),
        AUTO("帮我批准", "由 Codex 自动审核符合条件的请求。仍可能需要你亲自确认。", "on-request", "auto_review",
                "workspace-write", "workspaceWrite"),
        READ_ONLY("只读", "按只读策略运行，超出只读范围的操作需要请求批准。", "on-request", "user",
                "read-only", "readOnly"),
        FULL("完全访问", "允许在应用可访问的范围内读写文件、执行命令和联网，通常无需逐次批准。", "never", "user",
                "danger-full-access", "dangerFullAccess"),
        CUSTOM("自定义", "当前权限由后端的其他策略控制。", "", "", "", "");

        final String label, detail, policy, reviewer, sandbox, type;

        Mode(String label, String detail, String policy, String reviewer, String sandbox, String type) {
            this.label = label;
            this.detail = detail;
            this.policy = policy;
            this.reviewer = reviewer;
            this.sandbox = sandbox;
            this.type = type;
        }

        static Mode read(JSONObject settings, String sandboxField) {
            String type = str(settings.optJSONObject(sandboxField), "type");
            String policy = str(settings, "approvalPolicy");
            String reviewer = str(settings, "approvalsReviewer");
            if ("guardian_subagent".equals(reviewer)) reviewer = "auto_review";
            for (Mode mode : PRESETS) {
                if (mode.type.equals(type) && mode.policy.equals(policy) && mode.reviewer.equals(reviewer)) return mode;
            }
            return CUSTOM;
        }
    }

    static final List<Mode> PRESETS = List.of(Mode.ASK, Mode.AUTO, Mode.READ_ONLY, Mode.FULL);

    record State(Mode current, Mode queued, boolean applying, List<Mode> allowed, String description) {
        static State initial() { return new State(Mode.DEFAULT, null, false, PRESETS, Mode.DEFAULT.detail); }
        Mode selected() { return queued == null ? current : queued; }
        boolean canSelect(Mode mode, boolean draft) {
            return !applying && (mode == Mode.DEFAULT ? draft : allowed.contains(mode));
        }
    }

    private final ChatSession.Rpc rpc;
    private final LongSupplier now;
    private final Consumer<String> warn;
    private Mode current = Mode.DEFAULT, queued, updating;
    static final class Requirements { List<Mode> allowed = PRESETS; }
    private final Requirements requirements;
    private String description = Mode.DEFAULT.detail;
    private boolean acknowledged, notified;
    private long deadline;
    private Runnable confirmed;

    ChatAccess(ChatSession.Rpc rpc, LongSupplier now, Consumer<String> warn) {
        this(rpc, now, warn, new Requirements());
    }

    ChatAccess(ChatSession.Rpc rpc, LongSupplier now, Consumer<String> warn, Requirements requirements) {
        this.rpc = rpc;
        this.now = now;
        this.warn = warn;
        this.requirements = requirements;
    }

    boolean applying() { return updating != null; }
    State state() { return new State(current, queued, applying(), requirements.allowed, description); }

    void loadRequirements() { loadRequirements(rpc); }

    void loadRequirements(ChatSession.Rpc shared) {
        shared.call("configRequirements/read", object(), (result, error) -> {
            // Older servers may omit requirements. The server still enforces every change.
            if (result == null || error != null) return;
            JSONObject rules = result.optJSONObject("requirements");
            if (rules == null) return;
            var permitted = new ArrayList<Mode>();
            for (Mode mode : PRESETS) {
                if (permits(rules, "allowedApprovalPolicies", mode.policy)
                        && permits(rules, "allowedApprovalsReviewers", mode.reviewer)
                        && permits(rules, "allowedSandboxModes", mode.sandbox)) permitted.add(mode);
            }
            requirements.allowed = List.copyOf(permitted);
        });
    }

    private static boolean permits(JSONObject rules, String key, String value) {
        JSONArray choices = rules.optJSONArray(key);
        if (choices == null) return true;
        for (int i = 0; i < choices.length(); i++) {
            String option = choices.optString(i);
            if (value.equals(option) || ("auto_review".equals(value) && "guardian_subagent".equals(option))) return true;
        }
        return false;
    }

    void reset() {
        current = Mode.DEFAULT;
        description = current.detail;
        queued = updating = null;
        confirmed = null;
        deadline = 0;
    }

    void select(String thread, Mode choice, boolean running) {
        if (updating != null) return;
        if (choice == current) { queued = null; return; }
        if (!state().canSelect(choice, thread.isEmpty())) {
            warn.accept("当前配置不允许使用此权限模式。");
            return;
        }
        if (thread.isEmpty()) {
            current = choice;
            description = choice.detail;
        } else if (running) {
            queued = choice;
        } else {
            apply(thread, choice, null);
        }
    }

    void cancelQueued() { queued = null; }

    void applyQueued(String thread, Runnable success) {
        Mode target = queued;
        queued = null;
        if (target == null || thread.isEmpty()) return;
        if (!state().canSelect(target, false)) { warn.accept("无法确认新权限，已停止自动继续。"); return; }
        apply(thread, target, success);
    }

    // A fresh draft has no backend thread. Bind the exact preset when creating it.
    JSONObject start(String cwd, String projectId, String model) {
        boolean useDefault = current == Mode.DEFAULT;
        return object("cwd", cwd, "projectId", projectId.isEmpty() ? null : projectId,
                "model", model.isEmpty() ? null : model, "approvalsReviewer", current.reviewer,
                "approvalPolicy", useDefault ? null : current.policy, "sandbox", useDefault ? null : current.sandbox);
    }

    boolean matchesStart(JSONObject result) {
        return current == Mode.DEFAULT || current == Mode.read(result, "sandbox");
    }

    void configured(JSONObject result) {
        reset();
        read(result, "sandbox");
    }

    private void read(JSONObject settings, String sandboxField) {
        current = Mode.read(settings, sandboxField);
        description = current.detail;
        if (current == Mode.CUSTOM) {
            String sandbox = switch (str(settings.optJSONObject(sandboxField), "type")) {
                case "dangerFullAccess" -> "完全访问";
                case "workspaceWrite" -> "工作区可写";
                case "readOnly" -> "只读";
                case "externalSandbox" -> "外部沙箱";
                default -> "后端配置";
            };
            String policy = switch (str(settings, "approvalPolicy")) {
                case "untrusted" -> "非受信操作请求批准";
                case "never" -> "不请求批准";
                case "on-request" -> "按需请求批准";
                default -> "自定义审批策略";
            };
            description = sandbox + " · " + policy;
        }
    }

    private void apply(String thread, Mode target, Runnable success) {
        updating = target;
        confirmed = success;
        acknowledged = notified = false;
        deadline = now.getAsLong() + 15000;
        rpc.call("thread/settings/update", object("threadId", thread,
                "approvalPolicy", target.policy, "approvalsReviewer", target.reviewer,
                "sandboxPolicy", object("type", target.type)), (result, error) -> {
            if (updating != target) return;
            if (error != null) {
                updating = null;
                confirmed = null;
                warn.accept("无法切换权限模式 · " + limit(error, 180));
                return;
            }
            acknowledged = true;
            finishUpdate();
        });
    }

    // The reply is empty. Only the matching thread/settings/updated notification
    // reports the actual policy, and it can be delivered before or after the reply.
    void updated(JSONObject settings) {
        if (settings == null || settings.optJSONObject("sandboxPolicy") == null || !settings.has("approvalPolicy")) return;
        read(settings, "sandboxPolicy");
        if (updating == null) return;
        notified = true;
        finishUpdate();
    }

    private void finishUpdate() {
        if (!acknowledged || !notified) return;
        boolean matched = current == updating;
        Runnable next = confirmed;
        confirmed = null;
        updating = null;
        if (!matched) warn.accept("后端未采用所选权限，已显示实际生效的模式。");
        else if (next != null) next.run();
    }

    long nextDeadline() { return updating == null ? Long.MAX_VALUE : deadline; }

    boolean expired() { return updating != null && now.getAsLong() >= deadline; }
}
