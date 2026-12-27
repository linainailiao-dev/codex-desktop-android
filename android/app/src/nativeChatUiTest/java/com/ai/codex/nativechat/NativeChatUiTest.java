package com.ai.codex.nativechat;

import com.ai.codex.nativechat.provider.Model;
import com.ai.codex.nativechat.provider.ProviderProfiles;
import com.ai.codex.nativechat.timeline.Timeline;
import com.ai.codex.nativechat.usage.TokenUsage;

import static com.ai.codex.nativechat.transport.Protocol.object;
import static org.junit.Assert.*;
import static org.robolectric.shadows.ShadowLooper.idleMainLooper;
import static org.robolectric.util.ReflectionHelpers.getField;
import static org.robolectric.util.ReflectionHelpers.setField;

import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Insets;
import android.os.Handler;
import android.provider.DocumentsContract.Root;
import android.view.View;
import android.view.WindowInsets;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.view.ViewGroup;
import android.view.WindowManager;
import java.util.Map;
import com.ai.codex.CodexActivity;
import com.ai.codex.CodexDocumentsProvider;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowLooper;

/** Real Android views bound to a service receiving controlled snapshots. No CLI or account. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {34, 35}, qualifiers = "zh-rCN-w393dp-h852dp-xxhdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
public class NativeChatUiTest {
    private ServiceController<NativeChatService> service;
    private ActivityController<NativeChatActivity> controller;
    private NativeChatActivity activity;
    private ChatScreen screen;
    private ImageButton send;
    private MessageList messages;

    private void display(List<Timeline.Row> rows, UserRequest prompt) {
        String cwd = "/projects/中文项目";
        service.get().changed(new ChatSession.State(prompt == null ? ChatSession.Phase.READY : ChatSession.Phase.RUNNING,
                "", cwd, rows.isEmpty() ? "" : "a", rows.isEmpty() ? "" : "工作区", "test", "high", ChatAccess.State.initial(),
                "", rows, List.of(new ChatSession.ThreadInfo("a", "历史会话", cwd, 1, "")), false, false, false, false,
                List.of(new Model("test", "测试模型", List.of("high"), "high", true)), false, prompt,
                "project-a", new ProjectCatalog.State(List.of(new ProjectCatalog.Project("project-a", "中文项目",
                List.of(cwd))), false, false, false, ""),
                new ChatSettings.State(Map.of("model", "test", "model_reasoning_effort", "high",
                "developer_instructions", "默认用中文"), "test-version", true, false, false,
                List.of(new ChatSettings.Provider("openai", "OpenAI")), true, "", false),
                new CodexAccount.State("", "", "", "", true, true, false, false, null, "", false, AccountQuota.State.empty()),
                "等待模型响应", "", "", "", false, 0L,
                prompt == null ? Map.of() : Map.of("a", ChatWorkspace.Task.WAITING), false, ProviderProfiles.State.INITIAL, TokenUsage.Context.EMPTY,
                ComposerPrediction.State.EMPTY));
        idleMainLooper();
    }

    @Before public void create() {
        service = Robolectric.buildService(NativeChatService.class).create();
        var app = RuntimeEnvironment.getApplication();
        // Avoid loading unrelated shadowOf overloads for APIs removed from SDK 37.
        ShadowApplication shadowApp = Shadow.extract(app);
        shadowApp.setComponentNameAndServiceForBindService(new ComponentName(app, NativeChatService.class),
                service.get().onBind(new Intent(app, NativeChatService.class)));
        controller = Robolectric.buildActivity(NativeChatActivity.class, new Intent(app, NativeChatActivity.class)
                .putExtra("prompt", "injected").putExtra("cwd", "/outside")).setup();
        activity = controller.get();
        idleMainLooper();
        screen = getField(activity, "screen");
        send = getField(screen, "send");
        messages = getField(screen, "messages");
        display(List.of(), null);
    }

    @After public void destroy() {
        controller.pause().stop().destroy();
        service.destroy();
    }

    private void checkKeyboard() {
        assertEquals(0, screen.input.length());
        assertFalse(send.isEnabled());
        screen.input.setText("检查环境\n检查版本\n多行草稿\n继续");
        idleMainLooper();
        assertTrue(send.isEnabled());
        assertTrue(send.getWidth() > 0);
        assertTrue(screen.input.getHeight() > 0);
        LinearLayout page = getField(screen, "page");
        int keyboard = (int) (page.getHeight() * .42f);
        WindowInsets insets = new WindowInsets.Builder().setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, keyboard))
                .setVisible(WindowInsets.Type.ime(), true).build();
        page.dispatchApplyWindowInsets(insets);
        page.measure(View.MeasureSpec.makeMeasureSpec(page.getWidth(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(page.getHeight(), View.MeasureSpec.EXACTLY));
        page.layout(0, 0, page.getWidth(), page.getHeight());
        int[] location = new int[2];
        send.getLocationOnScreen(location);
        assertTrue(location[1] >= 0);
        assertTrue("IME overlaps send", location[1] + send.getHeight() <= page.getHeight() - keyboard);
        TextView permissions = getField(screen, "permissions");
        View model = (View) screen.picker.button.getParent();
        assertTrue(permissions.isShown() && permissions.isEnabled());
        assertTrue("Permissions collide with model", model.getWidth() > 0 && permissions.getRight() <= model.getLeft());
        assertTrue("Model collides with send", model.getRight() <= send.getLeft());
        assertTrue("Permissions collide with send", permissions.getWidth() > 0 && permissions.getRight() <= send.getLeft());
        permissions.getLocationOnScreen(location);
        assertTrue("IME overlaps mode picker", location[1] + permissions.getHeight() <= page.getHeight() - keyboard);
        assertTrue(screen.input.isShown());
        page.dispatchApplyWindowInsets(new WindowInsets.Builder().build());
        assertEquals(5, screen.input.getMaxLines());
    }

    @Test public void launcherAndConfigurationRootIdentifyThisInstallation() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        var manager = app.getPackageManager();
        assertEquals("com.ai.ncode", app.getPackageName());
        assertEquals("Codex Native", app.getApplicationInfo().loadLabel(manager).toString());
        Intent launch = manager.getLaunchIntentForPackage(app.getPackageName());
        assertNotNull(launch);
        assertEquals(new ComponentName(app, CodexActivity.class), launch.getComponent());
        var info = manager.resolveContentProvider("com.ai.ncode.documents", 0);
        assertNotNull(info);
        assertEquals(app.getPackageName(), info.packageName);
        assertEquals(CodexDocumentsProvider.class.getName(), info.name);
        // Only the test application's temporary files directory is populated.
        var guest = app.getFilesDir().toPath().resolve("debian");
        var etc = Files.createDirectories(guest.resolve("etc"));
        Files.createDirectories(guest.resolve("home/codex/.codex"));
        Files.writeString(etc.resolve("codex-user"), "codex\n");
        Files.writeString(etc.resolve("passwd"), "codex:x:12345:12345::/home/codex:/bin/bash\n");
        Files.writeString(etc.resolve("group"), "codex:x:12345:\n");
        var provider = Robolectric.buildContentProvider(CodexDocumentsProvider.class).create(info);
        try (var roots = provider.get().queryRoots(new String[]{Root.COLUMN_TITLE})) {
            assertTrue(roots.moveToFirst());
            assertEquals("Codex Native", roots.getString(0));
        } finally {
            Handler handler = getField(provider.get(), "closeHandler");
            handler.getLooper().quitSafely();
            provider.shutdown();
        }
    }

    @Test public void portrait() { checkKeyboard(); }

    @Test public void composerModePickerChangesOnlyThisDraftAndRequiresConfirmationForFullAccess() throws Exception {
        ArrayList<String> wire = new ArrayList<>();
        ChatSession session = new ChatSession("/test", "/projects/中文项目", path -> path, wire::add, () -> 0L);
        session.connect();
        session.receive(object("id", 1, "result", object()).toString());
        wire.clear();
        ChatDialogs dialogs = new ChatDialogs(getField(activity, "ui"), change -> {
            change.accept(session);
            service.get().changed(session.state());
        });
        setField(activity, "dialogs", dialogs);
        service.get().changed(session.state());
        idleMainLooper();
        TextView selector = getField(screen, "permissions");
        screen.input.setText("保留我的草稿");
        assertEquals("默认权限", selector.getText().toString());
        for (String option : List.of("请求批准", "帮我批准", "只读", "请求批准")) {
            assertTrue(selector.performClick());
            idleMainLooper();
            var choices = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(choices.isShowing());
            tap(choices.getWindow().getDecorView(), option);
            assertFalse(choices.isShowing());
            assertEquals(option, selector.getText().toString());
        }
        for (boolean confirm : List.of(false, true)) {
            selector.performClick();
            idleMainLooper();
            var choices = ShadowAlertDialog.getLatestAlertDialog();
            tap(choices.getWindow().getDecorView(), "完全访问");
            var warning = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(warning.isShowing());
            assertTrue(warning.getButton(AlertDialog.BUTTON_POSITIVE).getFilterTouchesWhenObscured());
            assertEquals("请求批准", selector.getText().toString());
            warning.getButton(confirm ? AlertDialog.BUTTON_POSITIVE : AlertDialog.BUTTON_NEGATIVE).performClick();
            idleMainLooper();
            assertEquals(confirm ? "完全访问" : "请求批准", selector.getText().toString());
        }
        assertEquals("保留我的草稿", screen.input.getText().toString());
        assertTrue("No credentials, config writes, commands or approval replies", wire.isEmpty());
        session.newChat(session.state().cwd());
        service.get().changed(session.state());
        idleMainLooper();
        assertEquals("默认权限", selector.getText().toString());
    }

    @Test public void activeTurnSeparatesNextModeFromThePendingDecision() {
        var prompt = UserRequest.parse(95, "item/commandExecution/requestApproval", object("command", "pwd"), "");
        display(List.of(new Timeline.Row("cmd", Timeline.Kind.TOOL, "命令", "pwd", false)), prompt);
        TextView selector = getField(screen, "permissions");
        assertTrue(selector.isEnabled());
        selector.performClick();
        idleMainLooper();
        var options = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(find(options.getWindow().getDecorView(), "请求批准"));
        assertNull(find(options.getWindow().getDecorView(), "默认权限"));
        options.dismiss();
        idleMainLooper();
        activity.banner();
        idleMainLooper();
        var review = ShadowAlertDialog.getLatestAlertDialog();
        assertEquals("仅允许一次", review.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
        assertEquals("拒绝", review.getButton(AlertDialog.BUTTON_NEGATIVE).getText().toString());
    }

    private static View find(View root, String label) {
        if (root instanceof TextView text && label.contentEquals(text.getText())) return root;
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            View view = find(group.getChildAt(i), label);
            if (view != null) return view;
        }
        return null;
    }

    private static EditText editor(View root) {
        if (root instanceof EditText edit) return edit;
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            var found = editor(group.getChildAt(i));
            if (found != null) return found;
        }
        return null;
    }

    private static void tap(View root, String label) {
        View item = find(root, label);
        assertNotNull("Missing " + label, item);
        while (!item.isClickable()) item = (View) item.getParent();
        assertTrue("Disabled " + label, item.isEnabled());
        assertTrue(item.performClick());
        idleMainLooper();
    }

    private void finishDrawerAnimation() {
        // Legacy Robolectric does not draw each invalidated frame. Drive the same
        // scroll calculations that Android invokes during a real draw pass.
        androidx.drawerlayout.widget.DrawerLayout drawer = getField(screen.sidebar, "drawer");
        for (int i = 0; i < 45; i++) {
            ShadowLooper.idleMainLooper(16, java.util.concurrent.TimeUnit.MILLISECONDS);
            drawer.computeScroll();
        }
        idleMainLooper();
    }

    @Test public void sidebarGroupsAndFiltersWithoutRecreatingTheComposer() {
        screen.input.setText("未发送");
        activity.history();
        finishDrawerAnimation();
        assertTrue(screen.sidebar.visible());
        ListView list = getField(screen.sidebar, "list");
        assertTrue(list.getHeight() > 0);
        assertNotNull(find(list, "中文项目"));
        assertNotNull(find(list, "历史会话"));
        EditText search = getField(screen.sidebar, "search");
        int all = list.getAdapter().getCount();
        search.setText("not-present");
        idleMainLooper();
        assertTrue(all > list.getAdapter().getCount());
        assertNotNull(find(list, "没有匹配的对话"));
        search.setText("会话");
        idleMainLooper();
        assertNotNull(find(list, "历史会话"));
        assertEquals("未发送", screen.input.getText().toString());
    }

    @Test public void attachmentRoundTripBindsToItsRequestAndOnlyAppendsOnce() {
        screen.input.setText("草稿");
        activity.pick(false);
        ShadowActivity caller = Shadow.extract(activity);
        var request = caller.getNextStartedActivityForResult();
        assertEquals("com.ai.codex.picker.SystemPickerActivity", request.intent.getComponent().getClassName());
        assertEquals("refs", request.intent.getStringExtra("mode"));
        var files = new ArrayList<>(List.of("/projects/一.txt", "/projects/two.md"));
        Intent result = new Intent().putStringArrayListExtra("paths", files).putExtra("id", "wrong");
        activity.onActivityResult(request.requestCode, android.app.Activity.RESULT_OK, result);
        assertEquals("草稿", screen.input.getText().toString());
        result.putExtra("id", request.intent.getStringExtra("id"));
        activity.onActivityResult(request.requestCode, android.app.Activity.RESULT_OK, result);
        activity.onActivityResult(request.requestCode, android.app.Activity.RESULT_OK, result);
        assertEquals("草稿\n/projects/一.txt\n/projects/two.md\n", screen.input.getText().toString());
    }

    @Test public void settingsExposeModelsAndInstructionsAndNeverSaveKeyEditor() {
        activity.settings();
        idleMainLooper();
        SettingsSheet sheet = getField(activity, "preferences");
        assertTrue(sheet.showing());
        LinearLayout options = getField(sheet, "content");
        for (String name : List.of("模型与供应商", "联网搜索", "命令审批", "回复详细程度", "思考摘要",
                "模型", "桌面显示与输入")) assertNotNull(name, find(options, name));
        tap(options, "系统提示词");
        AlertDialog prompt = ShadowAlertDialog.getLatestAlertDialog();
        var text = editor(prompt.getWindow().getDecorView());
        assertEquals("默认用中文", text.getText().toString());
        prompt.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        assertTrue(prompt.isShowing());
        assertEquals(0, text.length());
        prompt.dismiss();
        tap(options, "模型与供应商");
        ProviderScreen providers = getField(activity, "providers");
        android.app.Dialog channels = getField(providers, "dialog");
        View root = channels.getWindow().getDecorView();
        tap(root, "OpenAI");
        assertNotNull(find(root, "使用 ChatGPT 登录"));
        assertNotNull(find(root, "使用设备码登录"));
        assertEquals(0, channels.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE);
        providers.back();
        tap(root, "添加 OpenAI API Key");
        assertEquals(0, channels.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE);
        ProviderEditor form = getField(providers, "editor");
        EditText input = getField(form, "token");
        assertNotNull(input.getTransformationMethod());
        assertFalse(input.isSaveEnabled());
        assertTrue(input.getFilterTouchesWhenObscured());
        input.setText("fake token with spaces");
        tap(root, "保存");
        assertNotNull(input.getError());
        assertTrue(channels.isShowing());
        providers.back();
        idleMainLooper();
        assertEquals(0, input.length());
        assertEquals(0, screen.input.length());
        providers.close();
        sheet.close();
    }
    @Test @Config(qualifiers = "zh-rCN-w320dp-h540dp-hdpi") public void compact() { checkKeyboard(); }
    @Test @Config(qualifiers = "zh-rCN-w740dp-h360dp-land-night-xhdpi") public void landscape() {
        checkKeyboard();
    }

    @Test public void draftsSurviveRecreationAndLaunchExtrasAreIgnored() {
        assertEquals("", screen.input.getText().toString());
        ChatSession.State state = getField(activity, "state");
        assertEquals("/projects/中文项目", state.cwd());
        screen.input.setText("未发送的草稿");
        controller.recreate();
        idleMainLooper();
        ChatScreen restored = getField(controller.get(), "screen");
        assertEquals("未发送的草稿", restored.input.getText().toString());
        assertEquals(NativeChatActivity.class, NativeChatService.currentActivity());
    }

    @Test public void backgroundUpdatesRenderOnceOnReturnAndPromptsReleaseWakeLock() {
        var rows = List.of(new Timeline.Row("x", Timeline.Kind.ASSISTANT, "", "正在处理", true));
        var prompt = UserRequest.parse(88, "item/commandExecution/requestApproval", object("command", "pwd"), "");
        android.os.PowerManager.WakeLock wake = getField(service.get(), "wake");
        controller.pause().stop();
        display(rows, prompt);
        assertFalse(wake.isHeld());
        assertEquals(0, messages.getCount());
        display(List.of(rows.get(0), new Timeline.Row("done", Timeline.Kind.ASSISTANT, "", "完成", false)), null);
        assertEquals(0, messages.getCount());
        controller.restart().start().resume().visible();
        idleMainLooper();
        assertEquals(2, messages.getCount());
        assertFalse(wake.isHeld());
    }

    @Test public void staleApprovalsCloseAndConnectionFailuresDisableSending() {
        activity.history();
        finishDrawerAnimation();
        assertTrue(screen.sidebar.visible());
        activity.onBackPressed();
        finishDrawerAnimation();
        assertFalse(screen.sidebar.visible());
        screen.picker.button.performClick();
        idleMainLooper();
        assertTrue(screen.picker.isShown());
        activity.onBackPressed();
        assertFalse(screen.picker.isShown());
        AlertDialog dialog;
        var rows = List.of(new Timeline.Row("u", Timeline.Kind.USER, "", "你好", false),
                new Timeline.Row("cmd", Timeline.Kind.TOOL, "命令", "pwd", false),
                new Timeline.Row("reply", Timeline.Kind.ASSISTANT, "", "**Hello**", true));
        display(rows, UserRequest.parse(100, "item/commandExecution/requestApproval", object("command", "pwd"), ""));
        assertEquals(3, messages.getCount());
        assertEquals("停止生成", send.getContentDescription());
        activity.banner();
        idleMainLooper();
        dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog.isShowing());
        assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).getFilterTouchesWhenObscured());
        display(rows, null);
        assertFalse(dialog.isShowing());
        activity.render(null, "测试连接失败", false);
        idleMainLooper();
        assertFalse(send.isShown());
        assertFalse(send.isEnabled());
    }

    @Test public void prependingHistoryKeepsVisibleRowEvenWhenLoadingFrameWasCoalesced() {
        var rows = new ArrayList<Timeline.Row>();
        for (int i = 0; i < 70; i++) rows.add(new Timeline.Row("row" + i, Timeline.Kind.USER, "", "行 " + i, false));
        display(List.copyOf(rows), null);
        messages.setSelectionFromTop(20, -12);
        idleMainLooper();
        int first = messages.getFirstVisiblePosition();
        assertTrue(first > 0 && first < rows.size() - 1);
        int top = messages.getChildAt(0).getTop();
        rows.add(0, new Timeline.Row("older", Timeline.Kind.ASSISTANT, "", "之前的消息", false));
        display(List.copyOf(rows), null);
        assertEquals(first + 1, messages.getFirstVisiblePosition());
        assertEquals(top, messages.getChildAt(0).getTop());
    }

    @Test public void latestReachesLastLineOfTallReply() {
        display(List.of(new Timeline.Row("long", Timeline.Kind.ASSISTANT, "", "长回复\n".repeat(120), false)), null);
        messages.latest();
        idleMainLooper();
        assertEquals(1, messages.getChildCount());
        View row = messages.getChildAt(0);
        assertTrue(row.getHeight() > messages.getHeight());
        assertTrue("Last line must be visible", row.getBottom() <= messages.getHeight());
    }
}
