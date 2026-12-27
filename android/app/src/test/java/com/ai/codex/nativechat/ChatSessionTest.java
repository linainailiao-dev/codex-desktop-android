package com.ai.codex.nativechat;

import com.ai.codex.nativechat.provider.Model;

import static com.ai.codex.nativechat.transport.Protocol.*;
import static org.junit.Assert.*;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;

public class ChatSessionTest {
    private static final String PROJECT = "/projects/项目 A";
    private static final String PREFIX = "/data/data/com.ai.ncode/env/usr";
    private final ArrayDeque<String> out = new ArrayDeque<>();
    private long now;
    private boolean readable = true;
    private final ChatSession session = new ChatSession(PREFIX, PROJECT,
            path -> { if (!readable || !PROJECT.equals(path)) throw new IOException(); return path; },
            out::add, () -> now);

    private JSONObject take(String method) throws Exception {
        JSONObject rpc = new JSONObject(out.remove());
        assertEquals(method, str(rpc, "method"));
        return rpc;
    }

    private void reply(JSONObject rpc, JSONObject value) throws Exception {
        session.receive(object("id", rpc.get("id"), "result", value).toString());
    }

    private void notice(String method, JSONObject params) throws Exception {
        session.receive(object("method", method, "params", params).toString());
    }

    private void ask(Object id, String method, JSONObject params) throws Exception {
        session.receive(object("id", id, "method", method, "params", params).toString());
    }

    private JSONObject thread() {
        return object("thread", object("id", "a"), "cwd", PROJECT, "model", "local",
                "approvalPolicy", "on-request", "reasoningEffort", "high");
    }

    private JSONObject turn(String turn) {
        return object("threadId", "a", "turn", object("id", turn, "status", "inProgress"));
    }

    private JSONObject event() {
        return object("threadId", "a", "turnId", "b", "itemId", "msg", "command", "pwd");
    }

    private JSONObject policy(ChatAccess.Mode mode) {
        return object("approvalPolicy", mode.policy, "approvalsReviewer", mode.reviewer,
                "sandboxPolicy", object("type", mode.type));
    }

    private void select(ChatAccess.Mode mode) {
        var state = session.state();
        session.selectAccess(state.threadId(), state.cwd(), state.access(), mode);
    }

    private void openForPermissions() throws Exception {
        session.resume(session.state().history().get(0));
        reply(take("thread/resume"), thread().put("sandbox", object("type", "workspaceWrite"))
                .put("approvalsReviewer", "user"));
        reply(take("thread/turns/list"), object("data", new JSONArray()));
        assertEquals(ChatAccess.Mode.ASK, session.state().access().current());
    }

    @Test public void explicitModeBindsAllFieldsAtThreadCreationWithoutChangingConfig() throws Exception {
        for (var mode : ChatAccess.PRESETS) {
            select(mode);
            assertEquals(mode, session.state().access().current());
            assertTrue(out.isEmpty());
            session.submit("new", "测试");
            var rpc = take("thread/start");
            var params = rpc.getJSONObject("params");
            assertEquals(mode.policy, str(params, "approvalPolicy"));
            assertEquals(mode.reviewer, str(params, "approvalsReviewer"));
            assertEquals(mode.sandbox, str(params, "sandbox"));
            assertFalse(params.has("sandboxPolicy"));
            reply(rpc, thread().put("approvalPolicy", mode.policy).put("approvalsReviewer", mode.reviewer)
                    .put("sandbox", object("type", mode.type)));
            var turn = take("turn/start");
            assertFalse(turn.getJSONObject("params").has("approvalPolicy"));
            session.receive(object("id", turn.get("id"), "error", object("message", "fixture")).toString());
            session.newChat(PROJECT);
            reply(take("thread/unsubscribe"), object());
            assertEquals(ChatAccess.Mode.DEFAULT, session.state().access().current());
        }
        assertTrue(out.isEmpty());
    }

    @Test public void differentPermissionFromBackendCannotSilentlyStartTheTurn() throws Exception {
        select(ChatAccess.Mode.ASK);
        session.submit("draft", "不要丢失");
        reply(take("thread/start"), thread().put("approvalPolicy", "never").put("approvalsReviewer", "user")
                .put("sandbox", object("type", "dangerFullAccess")));
        assertTrue(session.state().ready());
        assertEquals("", session.state().acceptedDraft());
        assertEquals("", session.state().threadId());
        take("thread/unsubscribe");
        assertTrue(out.isEmpty());
        assertTrue(session.state().message().contains("未确认"));
    }

    @Test public void updateRequiresMatchingThreadEventAndAcknowledgmentInEitherOrder() throws Exception {
        openForPermissions();
        select(ChatAccess.Mode.AUTO);
        JSONObject update = take("thread/settings/update");
        var params = update.getJSONObject("params");
        assertEquals("a", str(params, "threadId"));
        assertEquals("auto_review", str(params, "approvalsReviewer"));
        assertEquals("on-request", str(params, "approvalPolicy"));
        assertEquals("workspaceWrite", str(params.getJSONObject("sandboxPolicy"), "type"));
        assertFalse(params.has("sandbox"));
        reply(update, object());
        notice("thread/settings/updated", object("threadId", "other", "threadSettings", policy(ChatAccess.Mode.FULL)));
        assertEquals(ChatAccess.Mode.ASK, session.state().access().current());
        assertFalse(session.state().ready());
        session.submit("race", "等待确认");
        assertTrue(out.isEmpty());
        notice("thread/settings/updated", object("threadId", "a", "threadSettings", policy(ChatAccess.Mode.AUTO)));
        assertTrue(session.state().ready());
        assertEquals(ChatAccess.Mode.AUTO, session.state().access().current());
        select(ChatAccess.Mode.READ_ONLY);
        var second = take("thread/settings/update");
        notice("thread/settings/updated", object("threadId", "a", "threadSettings", policy(ChatAccess.Mode.READ_ONLY)));
        assertFalse(session.state().ready());
        reply(second, object());
        assertTrue(session.state().ready());
        assertEquals(ChatAccess.Mode.READ_ONLY, session.state().access().current());
        session.selectAccess("stale", PROJECT, session.state().access(), ChatAccess.Mode.FULL);
        session.selectAccess("a", "/elsewhere", session.state().access(), ChatAccess.Mode.FULL);
        assertTrue(out.isEmpty());
    }

    @Test public void staleCancelCannotRestoreFullAccessAfterQueuedChangeApplied() throws Exception {
        openForPermissions();
        notice("thread/settings/updated", object("threadId", "a", "threadSettings", policy(ChatAccess.Mode.FULL)));
        session.submit("existing", "测试");
        reply(take("turn/start"), turn("b"));
        select(ChatAccess.Mode.READ_ONLY);
        var menu = session.state();
        assertEquals(ChatAccess.Mode.FULL, menu.access().current());
        assertEquals(ChatAccess.Mode.READ_ONLY, menu.access().queued());
        reply(take("turn/interrupt"), object());
        // The turn won the race with interrupt. Apply the mode but do not resubmit.
        notice("turn/completed", turn("b").put("turn", object("id", "b", "status", "completed")));
        reply(take("thread/settings/update"), object());
        reply(take("thread/list"), object("data", new JSONArray().put(thread().getJSONObject("thread"))));
        notice("thread/settings/updated", object("threadId", "a", "threadSettings", policy(ChatAccess.Mode.READ_ONLY)));
        assertTrue(session.state().ready());
        session.selectAccess(menu.threadId(), menu.cwd(), menu.access(), menu.access().current());
        assertEquals(ChatAccess.Mode.READ_ONLY, session.state().access().current());
        assertTrue(out.isEmpty());
    }

    @Test public void rejectedModeDoesNotChangeTheCurrentPolicy() throws Exception {
        openForPermissions();
        select(ChatAccess.Mode.FULL);
        var update = take("thread/settings/update");
        session.receive(object("id", update.get("id"), "error", object("message", "policy restricted")).toString());
        assertTrue(session.state().ready());
        assertEquals(ChatAccess.Mode.ASK, session.state().access().current());
        assertTrue(session.state().message().contains("policy restricted"));
        select(ChatAccess.Mode.AUTO);
        reply(take("thread/settings/update"), object());
        notice("thread/settings/updated", object("threadId", "a", "threadSettings", policy(ChatAccess.Mode.READ_ONLY)));
        assertEquals(ChatAccess.Mode.READ_ONLY, session.state().access().current());
        assertTrue(session.state().message().contains("未采用"));
    }

    @Test public void permissionRestartDeclinesPendingApprovalAndRejectsStaleAnswer() throws Exception {
        openForPermissions();
        session.submit("existing", "测试");
        reply(take("turn/start"), turn("b"));
        ask(22, "item/commandExecution/requestApproval", event());
        var prompt = session.state().prompt();
        assertTrue(session.state().canChangeAccess());
        select(ChatAccess.Mode.READ_ONLY);
        assertNotNull(prompt);
        assertNull(session.state().prompt());
        assertEquals(ChatSession.Phase.STOPPING, session.state().phase());
        assertEquals(ChatAccess.Mode.READ_ONLY, session.state().access().queued());
        assertEquals(ChatAccess.Mode.ASK, session.state().access().current());
        var answer = take("");
        assertEquals(22, answer.getInt("id"));
        assertEquals("decline", answer.getJSONObject("result").getString("decision"));
        reply(take("turn/interrupt"), object());
        session.answer(prompt, true, List.of());
        assertTrue(out.isEmpty());
        notice("turn/completed", turn("b").put("turn", object("id", "b", "status", "interrupted")));
        var change = take("thread/settings/update");
        assertEquals("readOnly", change.getJSONObject("params").getJSONObject("sandboxPolicy").getString("type"));
        assertNull(session.state().access().queued());
        assertTrue(session.state().access().applying());
        assertFalse(session.state().ready());
        reply(take("thread/list"), object("data", new JSONArray().put(thread().getJSONObject("thread"))));
        reply(change, object());
        assertTrue(out.isEmpty());
        notice("thread/settings/updated", object("threadId", "a", "threadSettings", policy(ChatAccess.Mode.READ_ONLY)));
        assertEquals(ChatAccess.Mode.READ_ONLY, session.state().access().current());
        var continuation = take("turn/start");
        assertEquals("继续", continuation.getJSONObject("params").getJSONArray("input").getJSONObject(0).getString("text"));
        assertTrue(out.isEmpty());
    }

    @Test public void missingChangeConfirmationDoesNotLeaveAnAmbiguousSendEnabled() throws Exception {
        openForPermissions();
        select(ChatAccess.Mode.READ_ONLY);
        reply(take("thread/settings/update"), object());
        now = 16000;
        assertTrue(session.checkTimeouts());
        assertEquals(ChatSession.Phase.FAILED, session.state().phase());
        assertFalse(session.state().ready());
    }

    @Test public void requirementsDisableIneligibleModesWithoutChangingGlobalSettings() throws Exception {
        var access = new ChatAccess((method, params, callback) -> {
            assertEquals("configRequirements/read", method);
            callback.handle(object("requirements", object(
                    "allowedApprovalPolicies", new JSONArray().put("on-request"),
                    "allowedApprovalsReviewers", new JSONArray().put("user"),
                    "allowedSandboxModes", new JSONArray().put("workspace-write"))), null);
        }, () -> now, text -> { });
        access.loadRequirements();
        assertEquals(List.of(ChatAccess.Mode.ASK), access.state().allowed());
        access.select("", ChatAccess.Mode.FULL, false);
        assertEquals(ChatAccess.Mode.DEFAULT, access.state().current());
        access.select("", ChatAccess.Mode.ASK, false);
        assertEquals(ChatAccess.Mode.ASK, access.state().current());
    }

    private JSONObject sending() throws Exception {
        session.submit("draft1", "你好");
        JSONObject start = take("thread/start");
        JSONObject params = start.getJSONObject("params");
        assertEquals(PROJECT, params.getString("cwd"));
        assertEquals("user", params.getString("approvalsReviewer"));
        for (String field : List.of("sandbox", "approvalPolicy", "config", "developerInstructions"))
            assertFalse(params.has(field));
        reply(start, thread());
        return take("turn/start");
    }

    private void running() throws Exception {
        reply(sending(), turn("b"));
        assertEquals(ChatSession.Phase.RUNNING, session.state().phase());
    }

    @Before public void initializeSession() throws Exception {
        session.connect();
        JSONObject init = take("initialize");
        assertTrue(init.getJSONObject("params").getJSONObject("capabilities").getBoolean("requiredHumanApproval"));
        reply(init, object());
        take("initialized");
        JSONObject list = take("thread/list");
        assertEquals("updated_at", list.getJSONObject("params").getString("sortKey"));
        reply(list, object("data", new JSONArray().put(object("id", "a", "cwd", PROJECT, "preview", "前次会话"))));
        reply(take("project/list"), object("data", new JSONArray()));
        reply(take("config/read"), object("config", object(), "layers", new JSONArray().put(
                object("name", object("type", "user"), "version", "initial"))));
        reply(take("modelProvider/list"), object("data", new JSONArray()));
        reply(take("account/read"), object("requiresOpenaiAuth", true));
        reply(take("configRequirements/read"), object());
        assertTrue(session.state().ready());
        assertTrue(out.isEmpty());
    }

    @Test public void userTextGoesThroughTurnInputAndLiveContextOnly() throws Exception {
        JSONObject request = sending().getJSONObject("params");
        assertEquals("你好", request.getJSONArray("input").getJSONObject(0).getString("text"));
        assertEquals("a", request.getString("threadId"));
        assertTrue(request.getJSONObject("additionalContext").getJSONObject("codex_android_termux_environment")
                .getString("value").contains(PREFIX));
        assertFalse(request.has("developerInstructions"));
        session.submit("duplicate", "你好");
        assertTrue(out.isEmpty());
    }

    @Test public void interleavedTurnsDoNotMergeAndCompletedTextReplacesDeltas() throws Exception {
        running();
        notice("item/agentMessage/delta", event().put("delta", "部分"));
        assertEquals("部分", session.state().rows().get(0).text());
        notice("item/agentMessage/delta", event().put("threadId", "other").put("delta", "wrong"));
        notice("item/agentMessage/delta", event().put("turnId", "other").put("delta", "wrong"));
        assertEquals("部分", session.state().rows().get(0).text());
        notice("item/completed", event().put("item", object("type", "agentMessage", "id", "msg", "text", "完整")));
        notice("item/agentMessage/delta", event().put("delta", "late"));
        notice("turn/completed", turn("b"));
        assertTrue(session.state().ready());
        assertEquals(1, session.state().rows().size());
        assertEquals("完整", session.state().rows().get(0).text());
        take("thread/list");
        session.submit("d2", "继续");
        reply(take("turn/start"), turn("second"));
        notice("item/agentMessage/delta", event().put("turnId", "second").put("delta", "再次"));
        assertEquals(2, session.state().rows().size());
        assertEquals("再次", session.state().rows().get(1).text());
    }

    @Test public void stopDuringStartDoesNotSendAnUnwantedTurn() throws Exception {
        session.submit("x", "draft");
        session.stop();
        reply(take("thread/start"), thread());
        assertTrue(out.isEmpty());
        assertTrue(session.state().ready());
        assertTrue(session.state().acceptedDraft().isEmpty());
        assertTrue(session.state().message().contains("草稿已保留"));
        session.submit("retry", "draft");
        reply(take("turn/start"), turn("b"));
        assertEquals("retry", session.state().acceptedDraft());
    }

    @Test public void interruptAcknowledgedWithoutCompletionHasAnExitPath() throws Exception {
        running();
        session.stop();
        reply(take("turn/interrupt"), object());
        assertFalse(session.checkTimeouts());
        now += 60001;
        assertTrue(session.checkTimeouts());
        assertEquals(ChatSession.Phase.FAILED, session.state().phase());
        assertTrue(out.isEmpty());
    }

    @Test public void notificationBeforeReplyCannotReopenFinishedTurnsOrAcknowledgeAnotherDraft() throws Exception {
        JSONObject old = sending();
        notice("turn/started", turn("b"));
        session.stop();
        JSONObject stop = take("turn/interrupt");
        notice("turn/completed", turn("b"));
        reply(take("thread/list"), object("data", new JSONArray()));
        // The persisted selection may live outside the first page.
        var selected = take("thread/list");
        assertEquals("a", selected.getJSONObject("params").getJSONArray("includedThreadIds").getString(0));
        reply(selected, object("data", new JSONArray().put(thread().getJSONObject("thread"))));
        session.submit("next", "第二条");
        JSONObject next = take("turn/start");
        reply(old, turn("b"));
        notice("turn/started", turn("b"));
        assertEquals(ChatSession.Phase.SENDING, session.state().phase());
        assertEquals("draft1", session.state().acceptedDraft());
        reply(next, turn("new"));
        session.receive(object("id", stop.get("id"), "error", object("message", "stale")).toString());
        assertEquals("next", session.state().acceptedDraft());
        assertTrue(session.state().message().isEmpty());
        now += 60001;
        assertFalse(session.checkTimeouts());
        assertEquals(ChatSession.Phase.RUNNING, session.state().phase());
        assertTrue(out.isEmpty());
    }

    @Test public void modelCatalogFiltersHiddenModelsAndValidatesEffort() throws Exception {
        session.loadModels();
        JSONObject visible = object("model", "public", "displayName", "Model",
                "supportedReasoningEfforts", new JSONArray().put(object("reasoningEffort", "medium")),
                "defaultReasoningEffort", "medium");
        reply(take("model/list"), object("data", new JSONArray().put(visible)
                .put(object("model", "private", "hidden", true))));
        assertEquals(1, session.state().models().size());
        var model = session.state().models().get(0);
        session.selectModel(model, "extra");
        assertEquals("", session.state().model());
        session.selectModel(model, "medium");
        session.submit("model-check", "测试");
        JSONObject start = take("thread/start");
        assertEquals("public", start.getJSONObject("params").getString("model"));
        reply(start, thread().put("model", "public"));
        JSONObject params = take("turn/start").getJSONObject("params");
        assertEquals("public", params.getString("model"));
        assertEquals("medium", params.getString("effort"));
    }

    @Test public void interruptIsSentOnceEvenWhenStartedNotificationPrecedesRpc() throws Exception {
        JSONObject request = sending();
        session.stop();
        notice("turn/started", turn("b"));
        reply(request, turn("b"));
        session.stop();
        JSONObject interrupt = take("turn/interrupt");
        assertEquals("b", interrupt.getJSONObject("params").getString("turnId"));
        assertTrue(out.isEmpty());
        reply(interrupt, object());
        assertFalse(session.state().ready());
        notice("turn/completed", object("threadId", "a", "turn", object("status", "interrupted", "id", "b")));
        assertTrue(session.state().ready());
        assertEquals("已停止生成", session.state().rows().get(0).text());
    }

    @Test public void approvalOnlyAnswersTheMatchingRequestOnce() throws Exception {
        running();
        ask(5, "item/commandExecution/requestApproval", event());
        UserRequest first = session.state().prompt();
        assertTrue(first.actionable);
        ask("perm", "item/permissions/requestApproval", event().put("permissions", object("network", object("enabled", true))));
        assertTrue(out.isEmpty());
        session.answer(first, true, List.of());
        JSONObject command = take("");
        assertEquals(5, command.getInt("id"));
        assertEquals("accept", command.getJSONObject("result").getString("decision"));
        session.answer(first, true, List.of());
        assertTrue(out.isEmpty());
        session.answer(session.state().prompt(), false, List.of());
        JSONObject permissions = take("");
        assertEquals("perm", permissions.getString("id"));
        assertEquals("turn", permissions.getJSONObject("result").getString("scope"));
        assertEquals(0, permissions.getJSONObject("result").getJSONObject("permissions").length());
        assertNull(session.state().prompt());
    }

    @Test public void staleResolvedForeignAndUnsupportedRequestsCannotBeApproved() throws Exception {
        running();
        ask("q", "item/commandExecution/requestApproval", event());
        UserRequest prompt = session.state().prompt();
        notice("serverRequest/resolved", object("threadId", "a", "requestId", "q"));
        session.answer(prompt, true, List.of());
        assertTrue(out.isEmpty());
        ask(72, "item/commandExecution/requestApproval", event().put("threadId", "other"));
        assertEquals("decline", take("").getJSONObject("result").getString("decision"));
        ask(73, "item/tool/call", event());
        assertEquals(-32601, take("").getJSONObject("error").getInt("code"));
        ask(74, "item/fileChange/requestApproval", event());
        assertFalse(session.state().prompt().actionable);
        session.answer(session.state().prompt(), true, List.of());
        assertEquals("decline", take("").getJSONObject("result").getString("decision"));
    }

    @Test public void patchShownBeforeApprovalAndPendingQuestionsAreClearedOnStop() throws Exception {
        running();
        JSONArray changes = new JSONArray().put(object("kind", object("type", "update"),
                "path", "测试.txt", "diff", "+Hello"));
        notice("item/fileChange/patchUpdated", event().put("changes", changes));
        ask(5, "item/fileChange/requestApproval", event());
        assertTrue(session.state().prompt().details.contains("测试.txt\n+Hello"));
        assertTrue(session.state().prompt().actionable);
        ask("u", "item/tool/requestUserInput", event().put("questions", new JSONArray()
                .put(object("id", "one", "question", "Which?"))));
        session.stop();
        assertEquals("decline", take("").getJSONObject("result").getString("decision"));
        assertEquals(0, take("").getJSONObject("result").getJSONObject("answers").length());
        take("turn/interrupt");
        assertNull(session.state().prompt());
    }

    @Test public void changedDiffInvalidatesAnOpenApprovalDialog() throws Exception {
        running();
        JSONArray before = new JSONArray().put(object("path", "A", "diff", "+one"));
        JSONArray after = new JSONArray().put(object("path", "B", "diff", "+two"));
        notice("item/fileChange/patchUpdated", event().put("changes", before));
        ask(27, "item/fileChange/requestApproval", event());
        UserRequest previous = session.state().prompt();
        notice("item/fileChange/patchUpdated", event().put("changes", after));
        session.answer(previous, true, List.of());
        assertTrue(out.isEmpty());
        assertTrue(session.state().prompt().details.contains("B\n+two"));
        notice("item/fileChange/patchUpdated", event().put("changes", new JSONArray()));
        assertFalse(session.state().prompt().actionable);
        session.answer(session.state().prompt(), true, List.of());
        assertEquals("decline", take("").getJSONObject("result").getString("decision"));
    }

    @Test public void pagedHistoryKeepsChronologyAndSkipsInternalItems() throws Exception {
        session.resume(session.state().history().get(0));
        JSONObject resume = take("thread/resume");
        assertTrue(resume.getJSONObject("params").getBoolean("excludeTurns"));
        reply(resume, thread());
        JSONObject list = take("thread/turns/list");
        assertEquals("desc", list.getJSONObject("params").getString("sortDirection"));
        JSONObject recent = object("id", "2", "items", new JSONArray()
                .put(object("id", "i", "type", "agentMessage", "text", "后"))
                .put(object("id", "secret", "type", "reasoning", "text", "hidden")));
        reply(list, object("data", new JSONArray().put(recent), "nextCursor", "older"));
        session.earlier();
        list = take("thread/turns/list");
        assertEquals("older", list.getJSONObject("params").getString("cursor"));
        JSONObject old = object("id", "1", "items", new JSONArray().put(object("id", "i", "type", "userMessage",
                "content", new JSONArray().put(object("type", "text", "text", "前")))));
        reply(list, object("data", new JSONArray().put(old)));
        assertFalse(session.state().moreTurns());
        assertEquals(2, session.state().rows().size());
        assertEquals("前", session.state().rows().get(0).text());
        assertEquals("后", session.state().rows().get(1).text());
        session.newChat(PROJECT);
        take("thread/unsubscribe");
        assertTrue(session.state().rows().isEmpty());
    }

    @Test public void missingDirectoryAndChangedBackendCwdBlockDispatch() throws Exception {
        readable = false;
        session.submit("d", "x");
        session.resume(session.state().history().get(0));
        assertTrue(out.isEmpty());
        readable = true;
        session.submit("d", "x");
        reply(take("thread/start"), thread().put("cwd", "/different"));
        assertTrue(out.isEmpty());
        assertTrue(session.state().ready());
        assertFalse(session.state().message().isEmpty());
    }

    @Test public void timeoutNeverRetriesMutatingRequests() throws Exception {
        JSONObject request = sending();
        now += 60001;
        session.checkTimeouts();
        reply(request, turn("late"));
        assertEquals(ChatSession.Phase.FAILED, session.state().phase());
        assertTrue(out.isEmpty());
    }

    @Test public void errorsAllowRetryWithoutPrematurelyClearingDraft() throws Exception {
        JSONObject request = sending();
        session.receive(object("id", request.get("id"), "error", object("code", 1, "message", "失败")).toString());
        assertTrue(session.state().ready());
        assertTrue(session.state().message().contains("失败"));
        assertTrue(session.state().acceptedDraft().isEmpty());
        session.submit("retry", "你好");
        reply(take("turn/start"), turn("b"));
        assertEquals("retry", session.state().acceptedDraft());
    }

    @Test public void projectsUseServerIdentityAndRegroupLegacyHistory() throws Exception {
        session.addProject(PROJECT, "项目");
        JSONObject create = take("project/create");
        assertFalse(session.state().ready());
        JSONObject params = create.getJSONObject("params");
        assertEquals(PROJECT, params.getJSONArray("roots").getJSONObject(0).getString("path"));
        assertFalse(str(params, "idempotencyKey").isEmpty());
        JSONObject data = object("id", "project-id", "name", "项目", "roots", params.get("roots"));
        notice("project/changed", object("projectId", "project-id"));
        assertTrue(out.isEmpty());
        reply(create, object("project", data));
        reply(take("project/list"), object("data", new JSONArray().put(data)));
        assertTrue(session.state().ready());
        assertEquals("project-id", session.state().projectId());
        assertEquals("项目", session.state().projectName());
        session.addProject(PROJECT, "重复选择");
        assertTrue(out.isEmpty());
        var rows = SidebarRows.build(session.state(), "前次", java.util.Set.of());
        assertEquals(1, rows.stream().filter(SidebarRows.Row::nested).count());
        assertEquals(1, rows.stream().filter(r -> r.kind() == SidebarRows.Kind.CHAT).count());
        session.submit("draft", "项目测试");
        assertEquals("project-id", take("thread/start").getJSONObject("params").getString("projectId"));
    }

    @Test public void olderHistoryDeduplicatesRowsAndNeverHidesUngroupedChats() throws Exception {
        session.history(false);
        reply(take("thread/list"), object("nextCursor", "2", "data", new JSONArray()
                .put(object("id", "a", "name", "Cover", "cwd", PROJECT, "projectId", "missing"))));
        session.history(true);
        JSONObject page = take("thread/list");
        assertEquals("2", page.getJSONObject("params").getString("cursor"));
        reply(page, object("nextCursor", "2", "data", new JSONArray().put(object("id", "a", "name", "Cover", "cwd", PROJECT))
                .put(object("id", "b", "name", "第二个", "cwd", "/other"))));
        assertFalse(session.state().moreHistory());
        assertEquals(2, session.state().history().size());
        var rows = SidebarRows.build(session.state(), "cOvEr", java.util.Set.of());
        assertEquals(1, rows.stream().filter(r -> r.kind() == SidebarRows.Kind.CHAT).count());
        assertEquals(2, SidebarRows.build(session.state(), "", java.util.Set.of()).stream()
                .filter(r -> r.kind() == SidebarRows.Kind.CHAT).count());
    }

    @Test public void invalidProjectIsNeverRegisteredOrOpened() {
        readable = false;
        session.addProject(PROJECT, "失效");
        assertTrue(out.isEmpty());
        assertFalse(session.state().message().isEmpty());
        assertTrue(session.state().ready());
    }

    @Test public void settingsOnlySendEditableKeysWithExpectedVersionAndDoNotExposeCredentials() throws Exception {
        session.settings.prompt("initial", "一条全局指令");
        JSONObject save = take("config/batchWrite");
        JSONObject params = save.getJSONObject("params");
        assertTrue(params.getBoolean("reloadUserConfig"));
        assertEquals("initial", params.getString("expectedVersion"));
        JSONObject edit = params.getJSONArray("edits").getJSONObject(0);
        assertEquals("developer_instructions", edit.getString("keyPath"));
        assertEquals("一条全局指令", edit.getString("value"));
        assertFalse(session.state().ready());
        reply(save, object("status", "ok"));
        reply(take("config/read"), object("config", object("developer_instructions", "一条全局指令",
                "secret", "SHOULD_NOT_LEAK", "model", "first"), "layers",
                new JSONArray().put(object("name", object("type", "user"), "version", "v2"))));
        assertEquals("first", session.state().model());
        assertFalse(session.state().settings().values().containsKey("secret"));
        assertFalse(session.state().toString().contains("一条全局指令"));
        session.settings.option("v2", "approval_policy", "never");
        session.settings.option("v2", "secret", "value");
        session.settings.option("v2", "web_search", "unsupported");
        session.settings.prompt("initial", "stale");
        assertTrue(session.state().settings().failed());
        assertTrue(out.isEmpty());
        session.settings.prompt("v2", "");
        assertTrue(take("config/batchWrite").getJSONObject("params").getJSONArray("edits").getJSONObject(0).isNull("value"));
    }

    @Test public void foreignLoginResultsIgnoredAndDeviceCodesStayOutOfSnapshotsToString() throws Exception {
        session.account.begin(CodexAccount.DEVICE, "", session.settings.state());
        JSONObject login = take("account/login/start");
        assertEquals("chatgptDeviceCode", login.getJSONObject("params").getString("type"));
        reply(login, object("type", "chatgptDeviceCode", "loginId", "one", "userCode", "ABCD-EFGH",
                "verificationUrl", "https://auth.openai.com/codex/device"));
        assertNotNull(session.state().account().login());
        assertFalse(session.state().toString().contains("ABCD-EFGH"));
        notice("account/login/completed", object("loginId", "foreign", "success", true));
        assertTrue(out.isEmpty());
        notice("account/login/completed", object("loginId", "one", "success", true));
        assertNull(session.state().account().login());
        reply(take("account/read"), object("account", object("type", "chatgpt", "email", "test@example.invalid")));
        assertEquals("test@example.invalid", session.state().account().title());
        session.account.logout();
        reply(take("account/logout"), object());
        reply(take("account/read"), object("account", JSONObject.NULL));
        assertFalse(session.state().account().signedIn());
    }

    @Test public void browserLoginOnlyAcceptsOfficialHttpsAndCanBeCanceled() throws Exception {
        for (String url : List.of("https://auth.openai.com.bad.test/foo", "file:///tmp", "https://auth.openai.com@evil.test/",
                "http://auth.openai.com", "https://auth.openai.com:1234/authorize", "intent://test", "https://user@auth.openai.com/"))
            assertFalse(url, CodexAccount.allowedUrl(url));
        assertTrue(CodexAccount.allowedUrl("https://auth.openai.com/oauth/authorize?test=example"));
        session.account.begin(CodexAccount.BROWSER, "", session.settings.state());
        reply(take("account/login/start"), object("type", "chatgpt", "loginId", "bad", "authUrl", "https://bad.test/"));
        assertTrue(session.state().account().failed());
        assertNull(session.state().account().login());
        reply(take("account/login/cancel"), object("status", "canceled"));
        session.account.begin(CodexAccount.BROWSER, "", session.settings.state());
        reply(take("account/login/start"), object("type", "chatgpt", "loginId", "two", "authUrl",
                "https://auth.openai.com/oauth/authorize?state=secret-state"));
        assertFalse(session.state().toString().contains("secret-state"));
        session.account.cancel();
        JSONObject cancel = take("account/login/cancel");
        assertEquals("two", cancel.getJSONObject("params").getString("loginId"));
        reply(cancel, object("status", "canceled"));
        reply(take("account/read"), object());
        notice("account/login/completed", object("loginId", "two", "success", true));
        assertFalse(session.state().account().signedIn());
        assertTrue(out.isEmpty());
    }

    @Test public void credentialErrorsAreSanitizedAndWrongProviderIsRejected() throws Exception {
        String fake = "sk-synthetic-local-value";
        session.account.begin(CodexAccount.KEY, fake, session.settings.state());
        JSONObject start = take("account/login/start");
        assertEquals(fake, start.getJSONObject("params").getString("apiKey"));
        session.receive(object("id", start.get("id"), "error", object("message", "Rejected " + fake)).toString());
        assertTrue(session.state().account().failed());
        assertFalse(session.state().account().status().contains(fake));
        assertFalse(session.state().message().contains(fake));
        session.settings.refresh();
        reply(take("config/read"), object("config", object("model_provider", "custom")));
        reply(take("modelProvider/list"), object());
        reply(take("account/read"), object("requiresOpenaiAuth", false));
        session.account.begin(CodexAccount.KEY, fake, session.settings.state());
        assertTrue(session.state().account().failed());
        assertTrue(out.isEmpty());
    }

    @Test public void idleIsDisarmedAndHiddenTurnsKeepRecoveryAndRpcDeadlines() throws Exception {
        var workspace = session.workspace;
        assertEquals(Long.MAX_VALUE, workspace.nextDeadline(true));
        var request = sending();
        assertEquals(60_000L, workspace.nextDeadline(false));
        reply(request, turn("b"));
        assertEquals(3_000L, workspace.nextDeadline(true));
        assertEquals(20_000L, workspace.nextDeadline(false));
        now = 2500;
        String delta = object("method", "item/agentMessage/delta", "params", event().put("delta", "后台进度")).toString();
        assertFalse(workspace.receive(delta, false));
        assertEquals(5500L, workspace.nextDeadline(true));
        assertEquals(22_500L, workspace.nextDeadline(false));
        var rows = session.state().rows();
        assertEquals("后台进度", rows.get(rows.size() - 1).text());
        now = 22_500;
        workspace.checkProgress();
        take("thread/read");
        assertEquals(now + 60_000L, workspace.nextDeadline(false));
        session.stop();
        assertEquals(now + 15_000L, workspace.nextDeadline(false));
    }

    private String tokenEvent(int output, int limit) throws Exception {
        JSONObject counts = object("totalTokens", 32 + output, "inputTokens", 32, "outputTokens", output);
        return object("method", "thread/tokenUsage/updated", "params",
                event().put("tokenUsage", object("modelContextWindow", limit, "total", counts, "last", counts))).toString();
    }

    @Test public void hiddenOutputAccumulatesWithoutSnapshotsAndStillPublishesCompletion() throws Exception {
        running();
        var workspace = session.workspace;
        JSONObject message = object("id", "msg", "type", "agentMessage", "text", "");
        assertFalse(workspace.receive(object("method", "item/started", "params",
                event().put("item", message)).toString(), false));
        for (int i = 1; i <= 128; i++) {
            now += 100;
            assertFalse(workspace.receive(tokenEvent(i, 200000), false));
        }
        assertEquals(now + 20000L, workspace.nextDeadline(false));
        message.put("text", "后台回复🙂");
        assertFalse(workspace.receive(object("method", "item/completed", "params",
                event().put("item", message)).toString(), false));
        var state = session.state();
        assertEquals(160, state.usage().total().tokens());
        assertEquals(200000, state.usage().limit());
        assertEquals("后台回复🙂", state.rows().get(state.rows().size() - 1).text());
        assertTrue(workspace.receive(object("method", "turn/completed", "params",
                object("threadId", "a", "turn", object("id", "b", "status", "completed"))).toString(), false));
        assertFalse(session.state().working());
    }

    @Test public void visibleDuplicateCountersAreQuietButWindowChangesAndRetryRecoveryAreDelivered() throws Exception {
        running();
        var workspace = session.workspace;
        assertTrue(workspace.receive(tokenEvent(2, 200000), true));
        assertFalse(workspace.receive(tokenEvent(2, 200000), true));
        assertTrue(workspace.receive(tokenEvent(2, 400000), true));
        assertEquals(400000, session.state().usage().limit());
        notice("error", event().put("error", object("message", "network timeout")).put("willRetry", true));
        assertFalse(session.state().retry().isEmpty());
        assertTrue(workspace.receive(tokenEvent(8, 400000), false));
        assertTrue(session.state().retry().isEmpty());
        assertFalse(workspace.receive(tokenEvent(9, 400000), false));
    }

    @Test public void hiddenApprovalAndResolutionStillNotifyTheService() throws Exception {
        running();
        var workspace = session.workspace;
        assertTrue(workspace.receive(object("method", "item/commandExecution/requestApproval",
                "id", 12, "params", event()).toString(), false));
        assertNotNull(session.state().prompt());
        assertTrue(workspace.receive(object("method", "serverRequest/resolved",
                "params", event().put("requestId", 12)).toString(), false));
        assertNull(session.state().prompt());
    }

    @Test public void idleApprovalDoesNotSpinOrMissItsAnswer() throws Exception {
        running();
        ask(31, "item/commandExecution/requestApproval", event());
        assertEquals(Long.MAX_VALUE, session.workspace.nextDeadline(true));
        now = 900_000L;
        session.answer(session.state().prompt(), false, List.of());
        assertEquals(now + 3_000L, session.workspace.nextDeadline(true));
        assertEquals(now + 20_000L, session.workspace.nextDeadline(false));
    }

    @Test public void duplicateThinkingSignalsPostponeRecoveryWithoutRepainting() throws Exception {
        running();
        var workspace = session.workspace;
        String signal = object("method", "item/reasoning/textDelta", "params",
                event().put("delta", "private-fixture")).toString();
        assertTrue(workspace.receive(signal, true));
        for (int i = 0; i < 200; ++i) {
            now += 200;
            assertFalse(workspace.receive(signal, true));
        }
        assertEquals(now + 20_000, workspace.nextDeadline(false));
        assertEquals(now + 3_000, workspace.nextDeadline(true));
        assertEquals("正在思考", session.state().progress());
        assertTrue(session.state().rows().isEmpty());
        assertTrue(out.isEmpty());
        now += 3100;
        assertTrue(workspace.receive(signal, true));
        assertFalse(workspace.receive(signal, false));
        assertTrue(workspace.receive(object("method", "thread/status/changed", "params", object(
                "threadId", "a", "status", object("type", "idle"))).toString(), false));
        assertEquals(now + 1200, workspace.nextDeadline(false));
    }
}
