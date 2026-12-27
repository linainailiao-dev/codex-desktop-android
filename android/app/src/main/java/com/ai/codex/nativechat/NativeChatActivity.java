package com.ai.codex.nativechat;

import com.ai.codex.nativechat.files.ChatFiles;
import com.ai.codex.nativechat.provider.ProviderDiscovery;
import com.ai.codex.nativechat.provider.ProviderProfiles;
import com.ai.codex.nativechat.provider.ProviderSecrets;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.IBinder;
import android.widget.EditText;
import android.widget.PopupMenu;
import android.widget.LinearLayout;
import android.text.InputFilter;
import android.app.AlertDialog;
import com.ai.codex.AndroidToolsActivity;
import com.ai.codex.CodexDesktopActivity;
import com.ai.codex.phone.PhoneControl;
import com.ai.codex.picker.NativePickerActivity;
import com.ai.codex.picker.SystemPickerActivity;
import java.util.ArrayList;
import java.util.UUID;
import java.util.function.Consumer;

/** Launcher shortcut. Never interprets prompts, paths, credentials or actions from launch intents. */
public final class NativeChatActivity extends Activity implements NativeChatService.Listener {
    private static final int PROJECT = 301, REFERENCES = 302, ACCOUNT_JSON = 303, SOURCE = 304;
    private Consumer<android.net.Uri> jsonResult;
    private static volatile boolean visible;
    public static boolean isVisible() { return visible; }

    private ChatStyle ui;
    private ChatScreen screen;
    private ChatDialogs dialogs;
    private ThreadActions threadActions;
    private QuotaDialog quotaDialog;
    private SettingsSheet preferences;
    private ProviderScreen providers;
    private String restoreProviders;
    private boolean restoreSettings, restoreSidebar;
    private ChatSession.State state;
    private NativeChatService service;
    private boolean bound, closing, openDesktop, resumed, attached, stopped;
    private String failure = "", pickerId = "", pendingDraft = "", submitted = "";
    private String draftThread = "";
    private ArrayList<String> deferredPick;
    private boolean[] pickedFolders;
    private String pickerThread = "";
    private long pickerSelection, pendingSelection;
    private int deferredMode;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (!(binder instanceof NativeChatService.Local local)) { onServiceDisconnected(name); return; }
            service = local.service();
            service.attach(NativeChatActivity.this);
            service.visible(NativeChatActivity.this, !stopped);
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            service = null;
            render(null, "后台服务已停止，请重新连接后检查会话。", false);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        setTheme(ChatStyle.night(this) ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(saved);
        // Register before onResume even when checking the runtime takes several frames.
        com.ai.codex.phone.AppVisibility.INSTANCE.register(getApplication());
        ui = new ChatStyle(this);
        dialogs = new ChatDialogs(ui, this::act);
        threadActions = new ThreadActions(ui, this);
        quotaDialog = new QuotaDialog(this, ui);
        screen = new ChatScreen(this, ui);
        preferences = new SettingsSheet(this, ui);
        providers = new ProviderScreen(this, ui);
        if (saved != null) {
            pickerId = saved.getString("picker", "");
            pickerThread = saved.getString("pickerThread", "");
            pickerSelection = saved.getLong("pickerSelection");
            pendingSelection = saved.getLong("pendingSelection");
            pickedFolders = saved.getBooleanArray("pickedFolders");
            pendingDraft = saved.getString("pending", "");
            submitted = saved.getString("submitted", "");
            openDesktop = saved.getBoolean("desktop");
            restoreSidebar = saved.getBoolean("sidebar");
            if (restoreSidebar) screen.sidebar.restore(saved);
            screen.workbench.restore(saved);
            restoreSettings = saved.getBoolean("settings");
            restoreProviders = saved.getString("providerPage");
            deferredPick = saved.getStringArrayList("picked");
            deferredMode = saved.getInt("pickedMode");
            draftThread = saved.getString("draftThread", "");
            var files = saved.getStringArrayList("draftFiles");
            screen.draft(new ChatScreen.Draft(saved.getString("draft", ""), files == null ? java.util.List.of() : files));
        }
        connect();
    }

    void connect() {
        render(null, "", false);
        try {
            Intent start = new Intent(this, NativeChatService.class).setAction(NativeChatService.OPEN);
            startForegroundService(start);
            if (!bound) bound = bindService(start, connection, BIND_AUTO_CREATE);
            if (!bound) render(null, "无法连接本地服务，请重新打开。", false);
        } catch (RuntimeException denied) {
            render(null, "系统未允许启动前台服务，请在前台重试。", false);
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // Reopening a failed session can follow a desktop shutdown. Never replace a live thread.
        if (!closing && !failure.isEmpty()) connect();
    }

    @Override protected void onStart() {
        super.onStart();
        if (service != null) service.visible(this, true);
        if (preferences != null) preferences.phone.hostVisible(true);
        if (stopped) {
            stopped = false;
            render(state, failure, closing);
        }
        screen.workbench.foregrounded();
    }

    @Override protected void onStop() {
        screen.closeModelPicker();
        screen.backgrounded();
        stopped = true;
        if (service != null) service.visible(this, false);
        if (preferences != null) preferences.phone.hostVisible(false);
        super.onStop();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        updateHost();
    }

    private void updateHost() {
        boolean next = resumed && !closing && state != null && failure.isEmpty();
        if (next != attached) {
            attached = next;
            PhoneControl.get(this).getPrompts().attachActivity(this, attached ? this : null);
        }
        visible = attached && hasWindowFocus();
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        visible = attached && focus;
        if (screen != null) screen.predictions.focus(focus && !stopped && !closing);
    }

    boolean sharingPanelFocused() {
        return resumed && !closing && preferences != null && preferences.phone.focused();
    }

    boolean predictionsEnabled() { return screen.predictions.enabled(); }
    void predictionsEnabled(boolean on) { screen.predictions.enabled(on); }

    @Override protected void onPause() {
        if (preferences != null) preferences.phone.backgrounded();
        resumed = false;
        updateHost();
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putString("draft", screen.input.getText().toString());
        out.putString("draftThread", draftThread);
        out.putStringArrayList("draftFiles", new ArrayList<>(screen.draft().files()));
        out.putString("pending", pendingDraft);
        out.putString("submitted", submitted);
        out.putString("picker", pickerId);
        out.putString("pickerThread", pickerThread);
        out.putLong("pickerSelection", pickerSelection);
        out.putLong("pendingSelection", pendingSelection);
        out.putBooleanArray("pickedFolders", pickedFolders);
        out.putBoolean("desktop", openDesktop);
        out.putBoolean("sidebar", screen.sidebar.visible());
        if (screen.sidebar.visible()) screen.sidebar.save(out);
        screen.workbench.save(out);
        out.putBoolean("settings", preferences.showing());
        if (providers.showing()) out.putString("providerPage", providers.route());
        if (deferredPick != null) {
            out.putStringArrayList("picked", deferredPick);
            out.putInt("pickedMode", deferredMode);
        }
        super.onSaveInstanceState(out);
    }

    @Override protected void onDestroy() {
        if (service != null) service.detach(this);
        if (bound) unbindService(connection);
        dialogs.close();
        threadActions.close();
        quotaDialog.close();
        screen.closeModelPicker();
        screen.predictions.focus(false);
        screen.workbench.release();
        screen.sidebar.release();
        providers.close();
        preferences.close();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (screen.sidebar.visible()) screen.sidebar.back();
        else if (!screen.picker.back() && !screen.workbench.back()) super.onBackPressed();
    }

    @Override public void render(ChatSession.State next, String error, boolean exiting) {
        if (isFinishing() || isDestroyed()) return;
        if (exiting) SkydiveService.control("exit");
        else if (next != null) {
            if (state != null && state.account().loaded() && next.account().loaded()
                    && (!next.account().email().equals(state.account().email()) ||
                    !next.account().type().equals(state.account().type()) ||
                    !next.account().workspace().equals(state.account().workspace()))) SkydiveService.control("account");
            SkydiveService.profileChanged(next.profiles().active().id());
        }
        state = next;
        closing = exiting;
        failure = error;
        if (stopped) return; // Render only the newest snapshot when this window is visible again.
        updateHost();
        if (next != null && next.phase() != ChatSession.Phase.CONNECTING && pendingSelection != next.selection())
            submitted = pendingDraft = "";
        if (next != null && next.phase() != ChatSession.Phase.CONNECTING && next.phase() != ChatSession.Phase.OPENING
                && !exiting && service != null
                && !draftThread.equals(next.threadId())) {
            // The initial thread/start only assigns an ID. Keep the submitted draft until turn/start is acknowledged.
            if (!draftThread.isEmpty()) {
                var draft = screen.draft();
                if (!draft.empty()) service.drafts.put(draftThread, draft);
                else service.drafts.remove(draftThread);
                var restored = service.drafts.remove(next.threadId());
                screen.draft(restored == null ? ChatScreen.Draft.EMPTY : restored);
            } else if (pendingDraft.isEmpty() && screen.draft().empty()) {
                var restored = service.drafts.remove(next.threadId());
                if (restored != null) screen.draft(restored);
            }
            draftThread = next.threadId();
        }
        if (!pendingDraft.isEmpty() && state != null) {
            if (pendingDraft.equals(state.acceptedDraft())) {
                if (submitted.equals(screen.draft().message())) screen.draft(ChatScreen.Draft.EMPTY);
                submitted = pendingDraft = "";
            } else if (state.ready() || pendingDraft.equals(state.rejectedDraft())) {
                submitted = pendingDraft = "";
            }
        }
        if (!error.isEmpty()) submitted = pendingDraft = "";
        screen.show(next, error, exiting);
        dialogs.changed(exiting || !error.isEmpty() ? null : next);
        if (exiting || !error.isEmpty() || next == null) {
            threadActions.close();
            quotaDialog.close();
        } else quotaDialog.changed(next.account(), next.usage());
        preferences.changed(exiting || !error.isEmpty() ? null : next);
        providers.changed(exiting || !error.isEmpty() ? null : next);
        if (next != null && next.phase() != ChatSession.Phase.CONNECTING && !exiting && error.isEmpty()) {
            if (restoreSidebar) screen.sidebar.open();
            if (restoreSettings) settings();
            if (restoreProviders != null) {
                providers.open(next, restoreProviders);
                restoreProviders = null;
            }
            restoreSettings = restoreSidebar = false;
        }
        if (deferredPick != null && state != null && state.phase() != ChatSession.Phase.CONNECTING
                && !closing && failure.isEmpty() && (deferredMode != PROJECT || canNavigate())) {
            var paths = deferredPick;
            deferredPick = null;
            applyPick(deferredMode, paths);
        }
    }

    private boolean ready() { return state != null && state.ready() && failure.isEmpty() && !closing; }
    private boolean canNavigate() {
        return state != null && state.canNavigate() && pendingDraft.isEmpty() && failure.isEmpty() && !closing;
    }
    private boolean canAttach() {
        return ready() || (state != null && !state.steerTurn().isEmpty() && failure.isEmpty() && !closing);
    }

    void act(Consumer<ChatSession> action) {
        if (service != null && state != null && !closing && failure.isEmpty()) service.act(state.selection(), action);
    }

    void batch(long expected, ChatSession.BatchAction action, java.util.List<ChatSession.ThreadInfo> items,
               ChatSession.BatchReply reply) {
        if (service != null && state != null && !closing && failure.isEmpty())
            service.batch(expected, action, items, reply);
        else reply.complete(false, "当前连接不可用，请稍后重试");
    }

    void sendOrStop() {
        if (state == null || closing) return;
        if (state.working()) { act(ChatSession::stop); return; }
        if (!ready() || !pendingDraft.isEmpty()) return;
        String prompt = screen.draft().message();
        if (prompt.isBlank()) return;
        if (prompt.length() > 64000) { ui.toast("文字和附件路径合计超过 64000 个字符，请分批发送"); return; }
        var active = state.profiles().active();
        if (active.direct() && active.expired()) {
            ui.toast("BPS 授权已过期，更新授权后可继续发送");
            providers.open(state, active.id());
            return;
        }
        if (!state.profiles().api() && state.account().loaded() && state.account().required() && !state.account().signedIn()
                && state.settings().provider().equals("openai")) {
            providers();
            return;
        }
        String id = UUID.randomUUID().toString();
        pendingDraft = id;
        pendingSelection = state.selection();
        submitted = prompt;
        act(s -> s.submit(id, prompt));
    }

    void steer() {
        if (state == null || state.steerTurn().isEmpty() || closing || !failure.isEmpty()
                || !pendingDraft.isEmpty()) return;
        String text = screen.draft().message();
        if (text.isBlank()) return;
        if (text.length() > 64000) { ui.toast("文字和附件路径合计超过 64000 个字符，请分批发送"); return; }
        String id = UUID.randomUUID().toString();
        String target = state.steerTurn();
        pendingDraft = id;
        pendingSelection = state.selection();
        submitted = text;
        act(s -> s.steer(target, id, text));
    }

    TerminalSessions terminals() { return service == null ? null : service.terminals; }

    void openSource(String path, java.util.List<ChatFiles.Spot> locations) {
        if (!closing) screen.workbench.openSource(path, locations);
    }

    void preview(android.net.Uri uri) { screen.workbench.preview(uri); }

    void history() { if (state != null && !closing) screen.sidebar.open(); }
    void providers() {
        if (state == null || closing || !failure.isEmpty() || state.phase() == ChatSession.Phase.CONNECTING) {
            ui.toast("请等待后端连接");
            return;
        }
        providers.open(state, "");
    }

    void profile(ProviderProfiles.Action action, ProviderProfiles.Entry item, ProviderSecrets input, Consumer<String> reply) {
        if (service != null && state != null && !closing && failure.isEmpty() && state.canEditCatalog())
            service.profile(state.selection(), action, item, input, reply);
        else reply.accept("请等待连接或登录操作完成后重试");
    }

    void discoverBps(ProviderProfiles.Entry old, ProviderSecrets input, Consumer<ProviderDiscovery.Result> reply) {
        if (service != null && !closing && failure.isEmpty()) service.discoverBps(old, input, reply);
        else reply.accept(new ProviderDiscovery.Result(java.util.List.of(), "请重新连接后重试"));
    }

    void discover(ProviderProfiles.Entry old, String endpoint, ProviderSecrets input, boolean manifest, Consumer<ProviderDiscovery.Result> reply) {
        if (service != null && !closing && failure.isEmpty()) service.discover(old, endpoint, input, manifest, reply);
        else reply.accept(new ProviderDiscovery.Result(java.util.List.of(), "请重新连接后重试"));
    }

    void contextUsage() {
        if (state != null && !closing && failure.isEmpty()) quotaDialog.open(state.account(), state.usage());
    }

    void quota() {
        if (state != null && !closing && failure.isEmpty()) quotaDialog.open(state.account());
    }
    void settings() {
        if (state == null || state.phase() == ChatSession.Phase.CONNECTING || closing || !failure.isEmpty()) {
            ui.toast("请等待后端连接");
            return;
        }
        preferences.open(state);
    }
    void permissions() {
        if (state != null && !closing && failure.isEmpty() && state.canChangeAccess()) dialogs.chooseAccess(state);
    }
    void banner() {
        if (state == null) return;
        if (state.prompt() != null) dialogs.review(state.prompt());
        else ui.dialog("会话提示").setMessage(state.message()).setPositiveButton("知道了",
                (d, i) -> act(ChatSession::dismissMessage)).show();
    }

    private void replaceDraft(Runnable action) {
        if (!draftThread.isEmpty() || screen.draft().empty()) { action.run(); return; }
        ui.dialog("放弃当前草稿？").setMessage("这条新对话尚未发送。切换后会清空当前文字和附件引用。")
                .setNegativeButton("取消", null).setPositiveButton("继续", (d, i) -> {
                    screen.draft(ChatScreen.Draft.EMPTY);
                    action.run();
                }).show();
    }

    void newChat() {
        if (canNavigate()) replaceDraft(() -> act(s -> {
            var current = s.state();
            var project = current.projects().find(current.projectId());
            if (project != null && project.roots().contains(current.cwd())) s.newChat(current.cwd(), project.id());
            else s.newChat(current.cwd());
        }));
    }

    boolean canEditChat(ChatSession.ThreadInfo item) {
        if (state != null) {
            var task = state.tasks().get(item.id());
            if (task != null && task.active()) {
                ui.toast("该会话正在运行，结束后可管理");
                return false;
            }
        }
        if (ready()) return true;
        ui.toast("请等待当前操作结束，或先停止正在运行的任务");
        return false;
    }

    boolean manage(android.view.View anchor, ChatSession.ThreadInfo item) {
        if (state == null || closing || !failure.isEmpty()) return false;
        for (var row : state.history()) {
            if (row.id().equals(item == null ? state.threadId() : item.id())) {
                threadActions.show(anchor, row);
                return true;
            }
        }
        ui.toast("当前会话还未保存到历史记录");
        return true;
    }

    void selectChats(ChatSession.ThreadInfo item) {
        if (state != null && !closing && failure.isEmpty()) screen.sidebar.select(item);
    }

    void fork(ChatSession.ThreadInfo item) {
        if (!canEditChat(item)) return;
        Runnable start = () -> {
            if (screen.sidebar.visible()) screen.sidebar.close();
            act(session -> session.fork(item));
        };
        if (item.id().equals(state.threadId())) start.run();
        else replaceDraft(start);
    }

    void open(ChatSession.ThreadInfo item) {
        if (canNavigate() && !state.threadId().equals(item.id())) replaceDraft(() -> act(s -> s.resume(item)));
    }

    void attachmentMenu() {
        if (!canAttach()) return;
        ui.dialog("引用文件").setItems(new String[]{"选择文件（可多选）", "选择文件夹", "应用内文件和目录"},
                (d, i) -> pick(false, i == 1, i == 2)).setNegativeButton("取消", null).show();
    }

    void projectMenu() {
        if (!canNavigate()) return;
        var projects = state.projects().items();
        String[] options = new String[projects.size() + 1];
        options[0] = "＋  添加项目";
        for (int i = 0; i < projects.size(); i++) {
            var project = projects.get(i);
            options[i + 1] = project.name() + (project.id().equals(state.projectId()) ? "  ·  当前" : "");
        }
        ui.dialog("选择项目").setItems(options, (d, i) -> {
            if (i == 0) addProject();
            else useProject(projects.get(i - 1));
        }).setNegativeButton("取消", null).show();
    }

    void addProject() {
        if (!canNavigate()) return;
        ui.dialog("添加项目").setItems(new String[]{"选择手机文件夹", "新建空白项目", "选择应用内目录"},
                (d, i) -> {
                    if (i == 1) projectName(null, "", "");
                    else pick(true, true, i == 2);
                }).setNegativeButton("取消", null).show();
    }

    void useProject(ProjectCatalog.Project project) {
        if (!canNavigate()) return;
        if (project.roots().size() == 1) switchProject(project, project.path());
        else ui.dialog("选择项目目录").setItems(project.roots().toArray(new String[0]),
                (d, i) -> switchProject(project, project.roots().get(i))).setNegativeButton("取消", null).show();
    }

    private void switchProject(ProjectCatalog.Project project, String path) {
        if (!canNavigate()) return;
        Runnable action = () -> act(s -> s.newChat(path, project.id()));
        if (state.threadId().isEmpty()) action.run();
        else replaceDraft(action);
    }

    void projectDetails(ProjectCatalog.Project project) {
        ui.dialog(project.name()).setMessage(String.join("\n", project.roots()))
                .setPositiveButton(canNavigate() ? "新建对话" : null, (d, i) -> { screen.sidebar.close(); useProject(project); })
                .setNeutralButton(ready() ? "重命名" : null, (d, i) -> projectName(project, "", project.name()))
                .setNegativeButton("关闭", null).show();
    }

    private void projectName(ProjectCatalog.Project rename, String directory, String suggested) {
        LinearLayout body = ui.column();
        ui.pad(body, 20, 10, 20, 6);
        EditText name = new EditText(this);
        name.setSingleLine();
        name.setHint("项目名称");
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(120)});
        name.setText(suggested);
        name.selectAll();
        body.addView(name);
        body.addView(ui.label(rename != null ? "只更改显示名称，文件夹名称保持不变。" : directory.isEmpty()
                ? "文件夹将创建在应用内的 projects 目录。" : "请只打开可信项目。\n" + directory, 13, ui.muted, false));
        AlertDialog dialog = ui.dialog(rename != null ? "重命名项目" : directory.isEmpty() ? "新建空白项目" : "添加项目")
                .setView(body).setNegativeButton("取消", null).setPositiveButton(rename != null ? "保存" : "添加", null).create();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String text = name.getText().toString().strip();
            if (!ProjectCatalog.validName(text) || (rename == null && directory.isEmpty() &&
                    (text.equals(".") || text.equals("..") || text.contains("/") || text.contains("\\")
                            || text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 255))) {
                name.setError("请输入有效的项目名称");
                return;
            }
            if (!canNavigate() || state.projects().loading()) { ui.toast("请等待项目更新完成"); return; }
            dialog.dismiss();
            if (rename != null) { act(s -> s.catalog.rename(rename, text)); return; }
            Runnable create = () -> act(s -> s.addProject(directory, text));
            if (state.threadId().isEmpty()) create.run();
            else replaceDraft(create);
        });
    }

    void pick(boolean project) {
        pick(project, false, false);
    }

    void pickSource() {
        if (closing || state == null || !pickerId.isEmpty()) return;
        launchPicker(SOURCE, false, true);
    }

    void pick(boolean project, boolean folder, boolean internal) {
        if (project ? !canNavigate() : !canAttach()) return;
        launchPicker(project ? PROJECT : REFERENCES, folder, internal);
    }

    private void launchPicker(int request, boolean folder, boolean internal) {
        boolean project = request == PROJECT;
        pickerId = UUID.randomUUID().toString();
        pickerThread = state.threadId();
        pickerSelection = state.selection();
        Intent intent = new Intent(this, internal ? NativePickerActivity.class : SystemPickerActivity.class)
                .putExtra("id", pickerId).putExtra("nativeChat", true).putExtra("folder", folder)
                .putExtra("mode", project ? "project" : "refs").putExtra("start", state.cwd()).putExtra("shared", true);
        if (request == SOURCE) intent.putExtra("previewSource", true);
        startActivityForResult(intent, request);
    }

    void pickAccountJson(Consumer<android.net.Uri> reply) {
        if (jsonResult != null) return;
        jsonResult = reply;
        try {
            var intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES,
                            new String[]{"application/json", "text/json", "text/plain", "application/octet-stream"})
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(intent, ACCOUNT_JSON);
        } catch (RuntimeException unavailable) {
            jsonResult = null;
            ui.toast("无法选择文件，可从剪贴板粘贴 JSON");
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == SkydivePanel.MICROPHONE && preferences != null)
            preferences.phone.microphoneResult(results.length == 1 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == SkydivePanel.PROJECTION) {
            if (preferences != null) preferences.phone.projection(result, data);
            return;
        }
        if (request == ACCOUNT_JSON) {
            var reply = jsonResult;
            jsonResult = null;
            if (result == RESULT_OK && data != null && data.getData() != null) {
                if (reply != null) reply.accept(data.getData());
                else ui.toast("页面已重建，请重新选择 JSON 文件");
            }
            return;
        }
        if ((request != PROJECT && request != REFERENCES && request != SOURCE) || pickerId.isEmpty()) return;
        if (data != null && !pickerId.equals(data.getStringExtra("id"))) return;
        pickerId = "";
        if (result != RESULT_OK || data == null) return;
        ArrayList<String> paths = data.getStringArrayListExtra("paths");
        if (paths == null || paths.isEmpty()) return;
        pickedFolders = data.getBooleanArrayExtra("folders");
        if (stopped || state == null || state.phase() == ChatSession.Phase.CONNECTING
                || (request == PROJECT && !canNavigate())) { deferredPick = paths; deferredMode = request; }
        else applyPick(request, paths);
    }

    private void applyPick(int request, ArrayList<String> paths) {
        if (!pickerThread.equals(state.threadId()) || pickerSelection != state.selection()) {
            ui.toast("会话已切换，为避免引用到其他会话，请重新选择文件");
            return;
        }
        if (request == PROJECT) {
            String directory = paths.get(0);
            var existing = state.projects().forRoot(directory);
            if (existing == null) projectName(null, directory, new java.io.File(directory).getName());
            else switchProject(existing, directory);
        } else if (request == SOURCE) openSource(paths.get(0), java.util.List.of());
        else screen.addFiles(paths, pickedFolders);
        pickedFolders = null;
    }

    void menu() {
        PopupMenu popup = new PopupMenu(this, screen.menu);
        var menu = popup.getMenu();
        menu.add(0, 8, 0, "模型与供应商");
        menu.add(0, 5, 0, "设置");
        menu.add(0, 6, 0, "添加项目").setEnabled(canNavigate());
        menu.add(0, 7, 0, "引用文件或文件夹").setEnabled(canAttach());
        menu.add(0, 1, 0, "项目与审批");
        menu.add(0, 2, 1, "Android 工具");
        menu.add(0, 3, 2, "切换到桌面版");
        menu.add(0, 4, 3, "安全退出");
        popup.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1 -> info();
                case 2 -> startActivity(new Intent(this, AndroidToolsActivity.class));
                case 3 -> desktop();
                case 4 -> exit(false);
                case 5 -> settings();
                case 8 -> providers();
                case 6 -> addProject();
                case 7 -> attachmentMenu();
                default -> { return false; }
            }
            return true;
        });
        popup.show();
    }

    private void info() {
        var access = state == null ? ChatAccess.State.initial() : state.access();
        String label = "当前权限 · " + access.current().label + "\n" + access.description();
        if (access.queued() != null) label += "\n正在切换到 · " + access.queued().label;
        ui.dialog("项目与审批").setMessage((state == null ? "" : state.cwd() + "\n\n") + label + "\n\n"
                + "项目命令使用应用自身的 Android 权限。工作目录不能保证文件隔离，请只打开可信项目。"
                + "\n\n可在输入框旁切换当前对话权限，在「设置」中更改默认审批策略。")
                .setNegativeButton("关闭", null)
                .setNeutralButton(state != null && state.canChangeAccess() ? "权限模式" : null, (d, i) -> permissions())
                .setPositiveButton(canNavigate() ? "选择项目" : null, (d, i) -> projectMenu()).show();
    }

    void desktop() {
        if (com.ai.codex.BuildConfig.NATIVE_STANDALONE
                && com.ai.codex.install.EnvironmentPackageSource.needsInstall(this)) {
            ui.dialog("桌面环境需单独安装").setMessage("原生版已包含聊天和命令工具。桌面版需要额外的运行镜像。准备好匹配的镜像后，可长按应用图标选择桌面版安装。")
                    .setPositiveButton("知道了", null).show();
            return;
        }
        exit(true);
    }

    private void exit(boolean desktop) {
        if (closing) return;
        Runnable finishSession = () -> {
            openDesktop = desktop;
            if (service == null) exited();
            else service.exit();
        };
        if ((state != null && state.anyWorking()) || !screen.draft().empty() || (service != null && (!service.drafts.isEmpty() || service.terminals.running())))
            ui.dialog(desktop ? "切换到桌面版？" : "安全退出？")
                    .setMessage("将停止所有会话中的任务、关闭终端并放弃未发送的草稿。已保存的对话可以从历史记录继续。")
                    .setPositiveButton("继续", (d, i) -> finishSession.run()).setNegativeButton("取消", null).show();
        else finishSession.run();
    }

    @Override public void exited() {
        if (openDesktop && resumed) startActivity(new Intent(this, CodexDesktopActivity.class));
        finishAndRemoveTask();
    }
}
