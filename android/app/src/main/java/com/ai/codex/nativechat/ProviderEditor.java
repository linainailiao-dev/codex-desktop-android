package com.ai.codex.nativechat;

import com.ai.codex.nativechat.provider.ProviderDiscovery;
import com.ai.codex.nativechat.provider.ProviderJson;
import com.ai.codex.nativechat.provider.ProviderProfiles;
import com.ai.codex.nativechat.provider.ProviderSecrets;

import static com.ai.codex.nativechat.provider.ProviderProfiles.*;

import android.app.Dialog;
import android.content.ClipboardManager;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.ai.codex.R;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** A full-page, transient draft. Existing keys and header values never enter a view. */
final class ProviderEditor {
    private static final int TEXT = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
    private static final int MULTILINE = TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE;
    private final ProviderPage page;
    private final ProviderScreen owner;
    private final ChatStyle ui;
    private final Entry old;
    private final String id;
    private final boolean api, appendOnly;
    private final LinkedHashSet<String> ids = new LinkedHashSet<>();
    private final LinkedHashMap<String, Spec> specs = new LinkedHashMap<>();
    private final EditText label;
    private EditText url, token, headers, manual;
    private TextView keyHint, headerState, modelCount, fetch, feedback;
    private ImageButton eye;
    private LinearLayout modelRows, headerToggle, headerPanel, manualPanel;
    private android.widget.CheckBox removeHeaders;
    private Dialog picker;
    private boolean fetching, closed, sub2api;
    private TextView endpointHint, codexCatalog, localCatalog, bpsHint, accountHint;
    private ProviderJson.Login login;
    private BpsEditor direct;
    private android.widget.CheckBox bps;
    private int request;

    ProviderEditor(ProviderPage page, ProviderScreen owner, Entry old, boolean api, boolean official,
                   boolean sub2api, boolean appendOnly) {
        this.appendOnly = appendOnly;
        this.page = page;
        this.owner = owner;
        this.ui = page.ui;
        this.old = old;
        this.id = old == null ? UUID.randomUUID().toString() : old.id();
        this.api = api;
        this.sub2api = sub2api;
        if (old != null) {
            ids.addAll(old.modelIds());
            specs.putAll(old.specs());
        }

        if (appendOnly) {
            label = null;
            page.start("添加模型");
            page.note(old.label() + " · 已有 " + ids.size() + " 个模型。添加后不会切换模型或中断任务。", false);
            models();
            codexCatalog.setVisibility(sub2api ? View.VISIBLE : View.GONE);
            localCatalog.setVisibility(codexCatalog.getVisibility());
            page.primary("保存设置", this::save);
            return;
        }
        if (old != null) page.start(api ? "编辑渠道" : "编辑账号");
        else if (!api) page.start("添加 ChatGPT 账号");
        else page.start(sub2api ? "添加 Sub2API" : official ? "添加 OpenAI API Key" : "添加渠道");
        label = page.field(page.content, api ? "渠道名称" : "账号名称", api ? "为这个渠道取名" : "例如，工作账号",
                old != null ? old.label() : sub2api ? suggestedName("Sub2API") : official && api ? "OpenAI API" : "", TEXT);
        if (api) {
            connection(official);
            customHeaders();
            models();
            changed(url, () -> {
                invalidateRequest();
                updateHints();
            });
            changed(token, this::invalidateRequest);
            changed(headers, () -> {
                invalidateRequest();
                updateHints();
            });
            updateHints();
        } else if (old == null) {
            accountHint = page.note(page.content, "保存后，在账号详情页使用浏览器或设备码登录 ChatGPT。其他账号会保持登录。", false);
        }
        if (!api && old != null) direct = new BpsEditor(page, owner, old, null, false, this::save);
        page.primary("保存", this::save);
    }

    void applyImport(ProviderJson.Account account, boolean official) {
        if (closed || old != null) return;
        String fallback = !api ? "ChatGPT" : sub2api ? "Sub2API" : official ? "OpenAI API" : "API 渠道";
        label.setText(suggestedName(account.label().isBlank() ? fallback : account.label()));
        if (!api) {
            login = account.login();
            accountHint.setText(login.excelOnly() ? "已识别 Excel 授权。仅保存直连所需的访问凭据，不会替换 Codex 登录。"
                    : login.temporary()
                    ? "已识别临时登录。过期后需重新登录。保存后请点「使用此账号」，不会覆盖其他账号。"
                    : "已识别 Codex 登录信息。将保存到独立账号，原有账号保持不变。添加后点「使用此账号」切换。");
            direct = new BpsEditor(page, owner, null, login, account.bps(), this::save);
            page.primary("添加账号", this::save);
            return;
        }
        if (!account.endpoint().isBlank()) url.setText(account.endpoint());
        token.setText(account.key());
        if (sub2api) bps.setChecked(account.bps());
        addModels(account.models());
        keyHint.setVisibility(View.VISIBLE);
        keyHint.setText("已从 JSON 填入密钥。请先确认站点地址，再获取模型或保存。");
        if (account.models().size() > ids.size()) ui.toast("已合并重复 ID，每个渠道最多保留 100 个模型");
    }

    void close() {
        closed = true;
        login = null;
        if (direct != null) direct.close();
        direct = null;
        request++;
        if (picker != null) picker.dismiss();
        picker = null;
        if (api && !appendOnly) {
            token.getText().clear();
            headers.getText().clear();
        }
    }

    private String suggestedName(String base) {
        var labels = new java.util.HashSet<String>();
        for (var entry : owner.state().profiles().entries()) labels.add(entry.label().toLowerCase(java.util.Locale.ROOT));
        for (int i = 1; ; i++) {
            String suffix = i == 1 ? "" : " " + i;
            String value = base.substring(0, Math.min(base.length(), 60 - suffix.length())) + suffix;
            if (!labels.contains(value.toLowerCase(java.util.Locale.ROOT))) return value;
        }
    }

    private void connection(boolean official) {
        url = page.field(page.content, "Base URL", "https://example.com/v1",
                old != null ? old.endpoint() : official ? OPENAI_URL : "", TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        endpointHint = page.note(page.content, "", false);
        if (old != null && (!official || sub2api)) {
            var gateway = page.check(page.content, "使用 Sub2API 网关", sub2api);
            gateway.setOnCheckedChangeListener((v, checked) -> {
                sub2api = checked;
                invalidateRequest();
                updateHints();
            });
        }
        bps = page.check(page.content, "BPS 兼容模式", old != null && old.bps());
        bpsHint = page.note(page.content, "站点需先为账号和模型开启 Excel / BPS。启用后使用 HTTP 流式请求，关闭内置联网搜索和图片生成，保留本地工具。", false);
        page.fieldHeader("API Key", "粘贴", this::pasteKey);
        token = page.input("API Key", "输入密钥", "", TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        var box = new FrameLayout(page.host);
        page.content.addView(box, -1, -2);
        ui.pad(token, 16, 12, 52, 12);
        box.addView(token, -1, -2);
        eye = ui.icon(R.drawable.ic_channel_eye, "显示输入的密钥",
                () -> reveal(token.getTransformationMethod() != null));
        eye.setColorFilter(ui.muted);
        eye.setFilterTouchesWhenObscured(true);
        box.addView(eye, new FrameLayout.LayoutParams(ui.dp(46), ui.dp(46),
                Gravity.END | Gravity.CENTER_VERTICAL));
        token.setOnFocusChangeListener((v, focused) -> {
            if (!focused && token.getTransformationMethod() == null) reveal(false);
        });
        keyHint = page.note(page.content, "", false);
    }

    private void reveal(boolean show) {
        if (show && token.length() == 0) {
            ui.toast(old == null ? "请先输入密钥" : "只能查看本次输入的密钥");
            return;
        }
        int position = token.getSelectionEnd();
        token.setTransformationMethod(show ? null : PasswordTransformationMethod.getInstance());
        if (position >= 0) token.setSelection(Math.min(position, token.length()));
        eye.setColorFilter(show ? ui.accent : ui.muted);
        eye.setContentDescription(show ? "隐藏密钥" : "显示输入的密钥");
    }

    private void pasteKey() {
        try {
            var clip = page.host.getSystemService(ClipboardManager.class).getPrimaryClip();
            CharSequence text = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).getText();
            String value = text == null ? "" : text.toString().strip();
            if (value.startsWith("{") || value.startsWith("[")) {
                ui.toast("请从「模型与供应商」选择「从 JSON 添加账号」");
                return;
            }
            if (!validKey(value)) { ui.toast("剪贴板中没有完整的 API Key"); return; }
            reveal(false);
            token.setText(value);
            token.setSelection(token.length());
        } catch (SecurityException denied) { ui.toast("无法读取剪贴板，请手动输入密钥"); }
    }

    private void customHeaders() {
        page.section("连接选项");
        var arrow = page.chevron();
        headerToggle = page.item(page.content, () -> toggleHeaders(arrow));
        headerToggle.addView(ui.label("请求头（可选）", 16, ui.ink, true), ui.flex());
        headerState = ui.label("", 13, ui.muted, false);
        ui.pad(headerState, 4, 0, 8, 0);
        headerToggle.addView(headerState);
        arrow.setRotation(0);
        headerToggle.addView(arrow, ui.dp(19), ui.dp(19));
        headerToggle.setStateDescription("已折叠");
        headerPanel = ui.column();
        headers = page.field(headerPanel, "每行一个请求头", "X-Project: example", "", MULTILINE);
        headers.setMinLines(2);
        headers.setGravity(Gravity.TOP | Gravity.START);
        if (old != null && old.hasHeaders()) {
            removeHeaders = page.check(headerPanel, "清除已保存的请求头", false);
            removeHeaders.setOnCheckedChangeListener((button, checked) -> {
                invalidateRequest();
                updateHints();
            });
        }
        headerPanel.setVisibility(View.GONE);
        page.content.addView(headerPanel, -1, -2);
    }

    private void toggleHeaders(View arrow) {
        boolean open = headerPanel.getVisibility() != View.VISIBLE;
        if (!open && headers.hasFocus()) hideKeyboard();
        headerPanel.setVisibility(open ? View.VISIBLE : View.GONE);
        arrow.setRotation(open ? 180 : 0);
        headerToggle.setStateDescription(open ? "已展开" : "已折叠");
    }

    private String resolvedUrl() {
        String address = url.getText().toString();
        return sub2api ? sub2Endpoint(address) : endpoint(address);
    }

    private boolean sameEndpoint() {
        if (old == null) return false;
        try { return old.endpoint().equals(resolvedUrl()); }
        catch (IllegalArgumentException invalid) { return false; }
    }

    private boolean clearing() {
        return removeHeaders != null && removeHeaders.getVisibility() == View.VISIBLE && removeHeaders.isChecked();
    }

    private void updateHints() {
        if (closed) return;
        boolean same = sameEndpoint();
        url.setHint(sub2api ? "https://你的站点域名" : "https://example.com/v1");
        String hint = "使用 Responses 协议。请填写基础地址，不含末尾的 /responses。";
        if (sub2api) {
            hint = "填写 Sub2API 站点地址或 /v1 基础地址，使用站点签发的 API Key。";
            if (url.length() > 0) {
                try { hint = "接口地址  " + resolvedUrl(); }
                catch (IllegalArgumentException invalid) { /* Show the field error on submission. */ }
            }
        }
        endpointHint.setText(hint);
        codexCatalog.setVisibility(sub2api ? View.VISIBLE : View.GONE);
        localCatalog.setVisibility(codexCatalog.getVisibility());
        bps.setVisibility(sub2api ? View.VISIBLE : View.GONE);
        bpsHint.setVisibility(bps.getVisibility());
        token.setHint(same ? "••••••••" : "输入密钥");
        keyHint.setVisibility(old == null ? View.GONE : View.VISIBLE);
        keyHint.setText(same ? "密钥已保存，留空则不修改。" : "更改地址后请重新输入密钥，原请求头不会沿用。");
        boolean stored = same && old.hasHeaders();
        if (removeHeaders != null) removeHeaders.setVisibility(stored ? View.VISIBLE : View.GONE);
        headers.setEnabled(!clearing());
        headers.setHint(stored ? "留空保留，填写后替换原请求头" : "X-Project: example");
        headerState.setText(clearing() ? "将清除" : headers.length() > 0 ? "已填写" : stored ? "已保存" : "");
    }

    private void models() {
        modelCount = page.section("");
        fetch = page.action("获取模型", ui.accent, () -> discover(false));
        fetch.setFilterTouchesWhenObscured(true);
        codexCatalog = page.action("获取 Codex 模型目录", ui.accent, () -> discover(true));
        codexCatalog.setFilterTouchesWhenObscured(true);
        localCatalog = page.action("导入模型目录 JSON", ui.accent, () -> {
            if (closed || fetching) return;
            int revision = ++request;
            owner.imports.models(result -> {
                if (!closed && request == revision) present(result);
            });
        });
        localCatalog.setFilterTouchesWhenObscured(true);
        feedback = page.note(page.content, "", true);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        feedback.setVisibility(View.GONE);
        var manualAction = page.action("手动添加", ui.accent, () -> {
            manualPanel.setVisibility(View.VISIBLE);
            manual.requestFocus();
            manual.post(() -> {
                if (closed || !manual.hasWindowFocus() || !manual.hasFocus()) return;
                var ime = manual.getWindowInsetsController();
                if (ime != null) ime.show(WindowInsets.Type.ime());
            });
        });
        if (appendOnly && old.direct()) {
            manualAction.setVisibility(View.GONE);
            fetch.setText("获取 BPS 授权模型");
        }
        manualPanel = ui.column();
        manual = page.field(manualPanel, "模型 ID", "每行一个，或用逗号分隔", "", MULTILINE);
        manual.setMinLines(2);
        manual.setGravity(Gravity.TOP | Gravity.START);
        var buttons = ui.row();
        ui.pad(buttons, 0, 5, 0, 5);
        buttons.addView(ui.action("取消", ui.muted, 0, this::closeManual), ui.flex());
        buttons.addView(ui.action("添加", ui.accent, ui.tint, this::addManual), ui.flex());
        manualPanel.addView(buttons);
        manualPanel.setVisibility(View.GONE);
        page.content.addView(manualPanel, -1, -2);
        modelRows = ui.column();
        page.content.addView(modelRows, -1, -2);
        if (!appendOnly) for (var id : ids) appendRow(id);
        updateCount();
    }

    private void appendRow(String modelId) {
        String key = appendOnly ? old.specKey(modelId) : modelId;
        Spec spec = specs.getOrDefault(key, Spec.DEFAULT);
        boolean alias = !spec.name().isEmpty() && !spec.name().equals(modelId);
        var details = new java.util.ArrayList<String>();
        if (alias) details.add(modelId);
        if (spec.context() > 0) details.add("上下文 " + ProviderModelForm.tokens(spec.context()));
        if (spec.reasoning()) details.add("思考");
        var row = page.row(modelRows, alias ? spec.name() : modelId,
                String.join(" · ", details), "", null);
        ui.pad(row, 16, 8, 6, 8);
        var remove = ui.icon(R.drawable.ic_chat_close, "移除模型 " + modelId, () -> {
            ids.remove(modelId);
            specs.remove(key);
            modelRows.removeView(row);
            updateCount();
        });
        remove.setColorFilter(ui.muted);
        row.addView(remove, ui.dp(48), ui.dp(48));
    }

    private void updateCount() {
        modelCount.setText(appendOnly ? "待添加 · " + (ids.size() - old.modelIds().size()) : "模型 · " + ids.size());
        feedback.setVisibility(View.GONE);
    }

    private void closeManual() {
        hideKeyboard();
        manual.getText().clear();
        manualPanel.setVisibility(View.GONE);
    }

    private boolean addManual() {
        try {
            var additional = new LinkedHashSet<>(ProviderProfiles.models(manual.getText().toString()));
            additional.removeAll(ids);
            if (additional.isEmpty()) throw new IllegalArgumentException("这些模型已经添加");
            if (ids.size() + additional.size() > 100) throw new IllegalArgumentException("每个渠道最多添加 100 个模型");
            ids.addAll(additional);
            for (var item : additional) appendRow(item);
            closeManual();
            updateCount();
            return true;
        } catch (IllegalArgumentException bad) {
            error(manual, bad.getMessage());
            return false;
        }
    }

    private void addModels(List<ProviderDiscovery.Item> selected) {
        if (closed) return;
        for (var item : selected) {
            if (ids.size() == 100 || !ids.add(item.id())) continue;
            String display = item.name().equals(item.id()) || item.name().length() > 100 ? "" : item.name();
            var spec = sub2api || appendOnly && old.direct() ? new Spec(display, item.context(), item.reasoning(), item.efforts(), item.defaultEffort())
                    : new Spec(display, 0, false);
            if (!spec.equals(Spec.DEFAULT)) specs.put(appendOnly ? old.specKey(item.id()) : item.id(), spec);
            appendRow(item.id());
        }
        updateCount();
    }

    private void hideKeyboard() {
        page.root.requestFocus();
        var ime = page.root.getWindowInsetsController();
        if (ime != null) ime.hide(WindowInsets.Type.ime());
    }

    private void error(EditText field, String message) {
        field.requestFocus();
        field.setError(message);
        field.post(() -> {
            if (!closed && field.hasFocus()) field.requestRectangleOnScreen(
                    new android.graphics.Rect(0, 0, field.getWidth(), field.getHeight()));
        });
    }

    private void changed(EditText input, Runnable action) {
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
            public void onTextChanged(CharSequence text, int start, int before, int count) { }
            public void afterTextChanged(Editable text) { if (!closed) action.run(); }
        });
    }

    private void invalidateRequest() {
        request++;
        feedback.setVisibility(View.GONE);
        if (fetching) fetching(false);
    }

    private void fetching(boolean busy) {
        fetching = busy;
        fetch.setText(busy ? "正在获取模型…" : appendOnly && old.direct() ? "获取 BPS 授权模型" : "获取模型");
        ui.enable(fetch, !busy);
        ui.enable(codexCatalog, !busy);
        ui.enable(localCatalog, !busy);
        updateSave();
    }

    void updateSave() {
        page.enableSave(!fetching && (direct == null || !direct.busy()) && owner.state().canEditCatalog());
    }

    private String validatedUrl() {
        try { return resolvedUrl(); }
        catch (IllegalArgumentException bad) { error(url, bad.getMessage()); return null; }
    }

    private ProviderSecrets secrets() {
        String value = token.getText().toString().strip();
        if ((!sameEndpoint() || !value.isEmpty()) && !validKey(value)) {
            error(token, old != null && !sameEndpoint() ? "更改地址后请填写新的 API Key" : "请填写完整的 API Key");
            return null;
        }
        try {
            Map<String, String> fields = clearing() ? Map.of() : headers.getText().toString().isBlank()
                    ? null : ProviderSecrets.parse(headers.getText().toString());
            return new ProviderSecrets(value, fields);
        } catch (IllegalArgumentException bad) {
            if (headerPanel.getVisibility() != View.VISIBLE)
                headerToggle.performClick();
            error(headers, bad.getMessage());
            return null;
        }
    }

    private void discover(boolean manifest) {
        if (closed || fetching) return;
        if (ids.size() == 100) { ui.toast("请先移除一些模型，最多保留 100 个"); return; }
        var target = appendOnly ? old.endpoint() : validatedUrl();
        if (target == null) return;
        var input = appendOnly ? ProviderSecrets.KEEP : secrets();
        if (input == null) return;
        hideKeyboard();
        feedback.setVisibility(View.GONE);
        int revision = ++request;
        fetching(true);
        java.util.function.Consumer<ProviderDiscovery.Result> done = result -> {
            if (closed || revision != request) return;
            fetching(false);
            present(result);
        };
        if (appendOnly && old.direct()) page.host.discoverBps(old, input, done);
        else page.host.discover(old, target, input, manifest, done);
    }

    private void present(ProviderDiscovery.Result result) {
        if (!result.error().isEmpty() || result.items().isEmpty()) {
            feedback.setText(result.error().isEmpty() ? "没有可用模型，请手动添加" : result.error());
            feedback.setVisibility(View.VISIBLE);
            return;
        }
        if (page.host.isDestroyed() || page.host.isFinishing()) return;
        picker = ProviderModelPicker.show(page.host, ui, result.items(), ids, this::addModels);
        picker.setOnDismissListener(d -> { if (picker == d) picker = null; });
    }

    private void save() {
        if (closed || fetching) return;
        if (appendOnly) {
            if (manualPanel.getVisibility() == View.VISIBLE && manual.length() > 0 && !addManual()) return;
            if (ids.size() == old.modelIds().size()) { ui.toast("请先选择或输入要添加的模型"); return; }
            hideKeyboard();
            owner.appendModels(old, old.withCatalog(List.copyOf(ids), specs));
            return;
        }
        String name;
        try { name = ProviderProfiles.name(label.getText().toString()); }
        catch (IllegalArgumentException bad) { error(label, bad.getMessage()); return; }
        for (Entry item : owner.state().profiles().entries()) {
            if (!item.id().equals(id) && item.label().equalsIgnoreCase(name)) {
                error(label, "此名称已存在，请换一个容易区分的名称");
                return;
            }
        }
        if (direct != null) {
            direct.save(id, name);
            return;
        }
        if (!api) {
            owner.save(checked(id, name, "", "", old == null ? Map.of() : old.specs(), false),
                    login == null ? ProviderSecrets.KEEP : new ProviderSecrets("", null, login));
            return;
        }
        String target = validatedUrl();
        if (target == null) return;
        var input = secrets();
        if (input == null) return;
        if (manualPanel.getVisibility() == View.VISIBLE && manual.length() > 0 && !addManual()) return;
        if (ids.isEmpty()) {
            feedback.setText("请先获取模型或手动添加至少一个模型");
            feedback.setVisibility(View.VISIBLE);
            feedback.post(() -> {
                if (!closed) feedback.requestRectangleOnScreen(
                        new android.graphics.Rect(0, 0, feedback.getWidth(), feedback.getHeight()));
            });
            return;
        }
        boolean hasHeaders = input.headers() == null ? sameEndpoint() && old.hasHeaders() : !input.headers().isEmpty();
        try {
            var entry = checked(id, name, target, String.join("\n", ids), specs, hasHeaders,
                    !sub2api ? Gateway.NONE : bps.isChecked() ? Gateway.SUB2API_BPS : Gateway.SUB2API);
            hideKeyboard();
            owner.save(entry, input);
        } catch (IllegalArgumentException bad) { ui.toast(bad.getMessage()); }
    }
}
