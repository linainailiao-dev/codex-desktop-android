package com.ai.codex.nativechat;

import static com.ai.codex.nativechat.ProviderProfiles.*;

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
    private final boolean api;
    private final LinkedHashSet<String> ids = new LinkedHashSet<>();
    private final LinkedHashMap<String, Spec> specs = new LinkedHashMap<>();
    private final EditText label;
    private EditText url, token, headers, manual;
    private TextView keyHint, headerState, modelCount, fetch, feedback;
    private ImageButton eye;
    private LinearLayout modelRows, headerPanel, manualPanel;
    private android.widget.CheckBox removeHeaders;
    private Dialog picker;
    private boolean fetching, closed;
    private int request;

    ProviderEditor(ProviderPage page, ProviderScreen owner, Entry old, boolean api, boolean official) {
        this.page = page;
        this.owner = owner;
        this.ui = page.ui;
        this.old = old;
        this.id = old == null ? UUID.randomUUID().toString() : old.id();
        this.api = api;
        if (old != null) {
            ids.addAll(old.modelIds());
            specs.putAll(old.specs());
        }

        page.start(api ? old == null ? "添加渠道" : "编辑渠道" : old == null ? "添加账号" : "编辑账号", null);
        page.section("基本信息");
        var info = page.card();
        label = page.field(info, "名称", api ? "为这个渠道取名" : "例如，工作账号",
                old != null ? old.label() : official && api ? "OpenAI API" : "", TEXT);
        if (api) {
            page.row(info, 0, "兼容协议", "", "Responses", null);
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
            page.note("保存后，在账号详情页使用浏览器或设备码登录 ChatGPT。其他账号会保持登录。", false);
        }
        page.primary("保存", this::save);
    }

    void close() {
        closed = true;
        request++;
        if (picker != null) picker.dismiss();
        picker = null;
        if (api) {
            token.getText().clear();
            headers.getText().clear();
        }
    }

    private void connection(boolean official) {
        page.section("连接");
        var card = page.card();
        url = page.field(card, "Base URL", "https://example.com/v1",
                old != null ? old.endpoint() : official ? OPENAI_URL : "", TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        var keyTitle = ui.row();
        ui.pad(keyTitle, 15, 0, 9, 0);
        keyTitle.addView(ui.label("API Key", 14, ui.ink, true), ui.flex());
        var paste = ui.action("粘贴", ui.accent, 0, this::pasteKey);
        paste.setFilterTouchesWhenObscured(true);
        keyTitle.addView(paste);
        card.addView(keyTitle, -1, -2);

        // Keep the normal field styling, with a trailing eye inside the border.
        var keyField = ui.column();
        token = page.field(keyField, "API Key", "输入密钥", "", TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        var box = new FrameLayout(page.host);
        card.addView(box, token.getLayoutParams());
        keyField.removeView(token);
        ui.pad(token, 13, 11, 49, 11);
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
        keyHint = ui.label("", 13, ui.muted, false);
        ui.pad(keyHint, 16, 0, 15, 9);
        card.addView(keyHint, -1, -2);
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
            if (!validKey(value)) { ui.toast("剪贴板中没有完整的 API Key"); return; }
            reveal(false);
            token.setText(value);
            token.setSelection(token.length());
        } catch (SecurityException denied) { ui.toast("无法读取剪贴板，请手动输入密钥"); }
    }

    private void customHeaders() {
        page.section("连接选项");
        var card = page.card();
        var toggle = ui.row();
        toggle.setMinimumHeight(ui.dp(49));
        toggle.setBackground(ui.ripple(0, 15));
        toggle.setFocusable(true);
        ui.pad(toggle, 16, 0, 14, 0);
        toggle.addView(ui.label("请求头（可选）", 16, ui.ink, true), ui.flex());
        headerState = ui.label("", 13, ui.muted, false);
        ui.pad(headerState, 4, 0, 8, 0);
        toggle.addView(headerState);
        var arrow = page.icon(R.drawable.ic_chat_chevron, 18, ui.muted);
        toggle.addView(arrow, ui.dp(18), ui.dp(18));
        card.addView(toggle, -1, -2);
        headerPanel = ui.column();
        headers = page.field(headerPanel, "每行一个请求头", "X-Project: example", "", MULTILINE);
        headers.setMinLines(2);
        headers.setGravity(Gravity.TOP | Gravity.START);
        if (old != null && old.hasHeaders()) {
            removeHeaders = new android.widget.CheckBox(page.host);
            removeHeaders.setText("清除已保存的请求头");
            removeHeaders.setTextColor(ui.ink);
            removeHeaders.setTextSize(14);
            removeHeaders.setSaveEnabled(false);
            removeHeaders.setFilterTouchesWhenObscured(true);
            removeHeaders.setOnCheckedChangeListener((button, checked) -> {
                invalidateRequest();
                updateHints();
            });
            var p = new LinearLayout.LayoutParams(-1, -2);
            p.setMargins(ui.dp(13), 0, ui.dp(13), ui.dp(6));
            headerPanel.addView(removeHeaders, p);
        }
        headerPanel.setVisibility(View.GONE);
        card.addView(headerPanel, -1, -2);
        toggle.setOnClickListener(v -> {
            boolean open = headerPanel.getVisibility() != View.VISIBLE;
            if (!open && headers.hasFocus()) hideKeyboard();
            headerPanel.setVisibility(open ? View.VISIBLE : View.GONE);
            arrow.setRotation(open ? 180 : 0);
            toggle.setStateDescription(open ? "已展开" : "已折叠");
        });
    }

    private boolean sameEndpoint() {
        if (old == null) return false;
        try { return old.endpoint().equals(endpoint(url.getText().toString())); }
        catch (IllegalArgumentException invalid) { return false; }
    }

    private boolean clearing() {
        return removeHeaders != null && removeHeaders.getVisibility() == View.VISIBLE && removeHeaders.isChecked();
    }

    private void updateHints() {
        if (closed) return;
        boolean same = sameEndpoint();
        token.setHint(same ? "••••••••" : "输入密钥");
        keyHint.setText(same ? "已保存，留空则不修改" : old == null
                ? "填写基础地址，不含 /responses。" : "更改地址后请重新输入密钥，原请求头不会沿用。");
        boolean stored = same && old.hasHeaders();
        if (removeHeaders != null) removeHeaders.setVisibility(stored ? View.VISIBLE : View.GONE);
        headers.setEnabled(!clearing());
        headers.setHint(stored ? "留空保留，填写后替换原请求头" : "X-Project: example");
        headerState.setText(clearing() ? "将清除" : headers.length() > 0 ? "已填写" : stored ? "已保存" : "");
    }

    private void models() {
        modelCount = page.section("");
        var card = page.card();
        fetch = ui.action("获取模型", ui.ink, 0, this::discover);
        fetch.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        fetch.setTextSize(16);
        fetch.setFilterTouchesWhenObscured(true);
        ui.pad(fetch, 16, 7, 14, 7);
        ui.adorn(fetch, R.drawable.ic_channel_cloud, true);
        fetch.setCompoundDrawablePadding(ui.dp(15));
        card.addView(fetch, -1, ui.dp(52));
        feedback = ui.label("", 13, ui.danger, false);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        feedback.setVisibility(View.GONE);
        ui.pad(feedback, 16, 0, 16, 7);
        card.addView(feedback, -1, -2);
        modelRows = ui.column();
        card.addView(modelRows, -1, -2);
        for (var id : ids) appendRow(id);
        updateCount();

        page.add(card, R.drawable.ic_chat_plus, "手动添加", () -> {
            manualPanel.setVisibility(View.VISIBLE);
            manual.requestFocus();
            manual.post(() -> {
                if (closed || !manual.hasWindowFocus() || !manual.hasFocus()) return;
                var ime = manual.getWindowInsetsController();
                if (ime != null) ime.show(WindowInsets.Type.ime());
            });
        });
        manualPanel = ui.column();
        manual = page.field(manualPanel, "模型 ID", "每行一个，或用逗号分隔", "", MULTILINE);
        manual.setMinLines(2);
        manual.setGravity(Gravity.TOP | Gravity.START);
        var buttons = ui.row();
        ui.pad(buttons, 14, 0, 14, 9);
        buttons.addView(ui.action("取消", ui.muted, 0, this::closeManual), ui.flex());
        buttons.addView(ui.action("添加", ui.accent, ui.tint, this::addManual), ui.flex());
        manualPanel.addView(buttons);
        manualPanel.setVisibility(View.GONE);
        card.addView(manualPanel, -1, -2);
    }

    private void appendRow(String modelId) {
        Spec spec = specs.getOrDefault(modelId, Spec.DEFAULT);
        boolean alias = !spec.name().isEmpty() && !spec.name().equals(modelId);
        var details = new java.util.ArrayList<String>();
        if (alias) details.add(modelId);
        if (spec.context() > 0) details.add("上下文 " + spec.context());
        if (spec.reasoning()) details.add("思考");
        var row = page.row(modelRows, R.drawable.ic_channel_chip, alias ? spec.name() : modelId,
                String.join(" · ", details), "", null);
        ui.pad(row, 16, 4, 6, 4);
        var remove = ui.icon(R.drawable.ic_chat_close, "移除模型 " + modelId, () -> {
            ids.remove(modelId);
            specs.remove(modelId);
            modelRows.removeView(row);
            updateCount();
        });
        remove.setColorFilter(ui.muted);
        row.addView(remove, ui.dp(44), ui.dp(44));
    }

    private void updateCount() {
        modelCount.setText("模型 · " + ids.size());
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
            if (!item.name().equals(item.id()) && item.name().length() <= 100)
                specs.put(item.id(), new Spec(item.name(), 0, false));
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
        fetch.setText(busy ? "正在获取模型…" : "获取模型");
        ui.enable(fetch, !busy);
        page.enableSave(!busy && owner.state().canSwitchProvider());
    }

    private String validatedUrl() {
        try { return endpoint(url.getText().toString()); }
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
                ((LinearLayout) headerPanel.getParent()).getChildAt(0).performClick();
            error(headers, bad.getMessage());
            return null;
        }
    }

    private void discover() {
        if (closed || fetching) return;
        if (ids.size() == 100) { ui.toast("请先移除一些模型，最多保留 100 个"); return; }
        var target = validatedUrl();
        if (target == null) return;
        var input = secrets();
        if (input == null) return;
        hideKeyboard();
        feedback.setVisibility(View.GONE);
        int revision = ++request;
        fetching(true);
        page.host.discover(old, target, input, result -> {
            if (closed || revision != request) return;
            fetching(false);
            if (!result.error().isEmpty() || result.items().isEmpty()) {
                feedback.setText(result.error().isEmpty() ? "没有可用模型，请手动添加" : result.error());
                feedback.setVisibility(View.VISIBLE);
                return;
            }
            if (page.host.isDestroyed() || page.host.isFinishing()) return;
            picker = ProviderModelPicker.show(page.host, ui, result.items(), ids, this::addModels);
            picker.setOnDismissListener(d -> { if (picker == d) picker = null; });
        });
    }

    private void save() {
        if (closed || fetching) return;
        String name;
        try { name = ProviderProfiles.name(label.getText().toString()); }
        catch (IllegalArgumentException bad) { error(label, bad.getMessage()); return; }
        for (Entry item : owner.state().profiles().entries()) {
            if (!item.id().equals(id) && item.label().equalsIgnoreCase(name)) {
                error(label, "此名称已存在，请换一个容易区分的名称");
                return;
            }
        }
        if (!api) {
            owner.save(checked(id, name, "", ""), ProviderSecrets.KEEP);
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
            var entry = checked(id, name, target, String.join("\n", ids), specs, hasHeaders);
            hideKeyboard();
            owner.save(entry, input);
        } catch (IllegalArgumentException bad) { ui.toast(bad.getMessage()); }
    }
}
