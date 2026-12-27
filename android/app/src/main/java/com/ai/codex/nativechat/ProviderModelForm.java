package com.ai.codex.nativechat;

import com.ai.codex.nativechat.provider.Model;
import com.ai.codex.nativechat.provider.ProviderProfiles;
import com.ai.codex.nativechat.usage.TokenUsage;

import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** Per-model display and request options. No synthetic output-token cap is advertised. */
final class ProviderModelForm {
    private final ProviderScreen owner;
    private final ProviderPage page;
    private final ProviderProfiles.Entry entry;
    private final Model model;
    private final ChatStyle ui;
    private EditText label, context;
    private CheckBox reasoning;
    private LinearLayout choices;
    private String level;

    ProviderModelForm(ProviderPage page, ProviderScreen owner, ProviderProfiles.Entry entry,
                      Model model) {
        this.page = page;
        this.owner = owner;
        this.entry = entry;
        this.model = model;
        this.ui = page.ui;
        var spec = entry.spec(model.id());
        String name = model.name().isBlank() ? model.id() : model.name();
        level = spec.preferredEffort();
        page.start("模型详情");
        page.section("模型");
        if (entry.api()) {
            page.row("模型 ID", model.id(), "", null);
            label = page.field(page.content, "显示名称", name, spec.name().isEmpty() ? name : spec.name(),
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        } else {
            page.row(name, model.id().equals(name) ? entry.label() : model.id(), "", null);
        }

        page.fieldHeader("上下文长度", "常用长度", this::presets);
        context = page.input("上下文长度", "例如 200K、1M 或 128000",
                spec.context() == 0 ? "" : tokens(spec.context()),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        page.content.addView(context, -1, -2);
        var preview = page.note(page.content, "", false);
        var state = owner.state();
        boolean openHere = !state.threadId().isEmpty() && state.profiles().active().id().equals(entry.id())
                && model.equals(state.currentModel());
        Runnable update = () -> {
            try {
                int n = ProviderProfiles.contextTokens(context.getText().toString());
                preview.setTextColor(ui.muted);
                String length = n == 0 ? "跟随模型默认值" : TokenUsage.number(n) + " Token";
                if (n == spec.context()) preview.setText(length);
                else preview.setText(length + (openHere && !owner.state().anyWorking() ? "  ·  保存后自动重连当前会话"
                        : "  ·  新建或重新打开对话时生效"));
            } catch (IllegalArgumentException invalid) {
                preview.setTextColor(ui.danger);
                preview.setText(invalid.getMessage());
            }
        };
        context.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) { }
            public void afterTextChanged(Editable value) { update.run(); }
        });
        update.run();
        page.note("请按模型实际支持的上限填写，留空恢复默认。", false);

        page.section("推理");
        if (entry.keyed() && (model.efforts().isEmpty() || spec.reasoning())) {
            reasoning = page.check(page.content, "此模型支持思考强度", spec.reasoning());
            reasoning.setOnCheckedChangeListener((button, checked) -> { level = ""; levels(); });
        }
        choices = ui.column();
        page.content.addView(choices, -1, -2);
        levels();
        if (reasoning != null)
            page.note("只在供应商支持时开启。未提供档位的模型可手动指定低、中、高。", false);
        page.note("设置仅用于此模型。保存后保持当前模型和默认模型不变。", false);
        page.primary("保存设置", this::save);
    }

    private void presets() {
        int[] sizes = {0, 32000, 64000, 128000, 200000, 256000, 400000, 512000, 1000000, 2000000};
        String[] labels = new String[sizes.length];
        int current;
        try { current = ProviderProfiles.contextTokens(context.getText().toString()); }
        catch (IllegalArgumentException invalid) { current = -1; }
        int selected = -1;
        for (int i = 0; i < sizes.length; i++) {
            labels[i] = sizes[i] == 0 ? "模型默认" : tokens(sizes[i]);
            if (current == sizes[i]) selected = i;
        }
        owner.show(ui.dialog("上下文长度").setSingleChoiceItems(labels, selected, (d, i) -> {
            context.setText(sizes[i] == 0 ? "" : tokens(sizes[i]));
            context.setSelection(context.length());
            d.dismiss();
        }).setNegativeButton("取消", null));
    }

    static String tokens(int n) {
        if (n >= 1_000_000 && n % 1000 == 0)
            return java.math.BigDecimal.valueOf(n, 6).stripTrailingZeros().toPlainString() + "M";
        return n % 1000 == 0 ? n / 1000 + "K" : Integer.toString(n);
    }

    private void levels() {
        choices.removeAllViews();
        var configured = entry.spec(model.id()).efforts();
        var values = reasoning == null ? model.efforts() : !reasoning.isChecked() ? List.<String>of()
                : configured.isEmpty() ? List.of("low", "medium", "high") : configured;
        if (values.isEmpty()) {
            // An inactive provider may have no live catalogue. Preserve its saved effort on a context-only edit.
            if (!level.isEmpty()) page.row(choices, "思考强度", SettingsSheet.effort(level) + " · 已保存", "", null);
            else if (reasoning == null) page.row(choices, "思考强度", "跟随模型默认值", "", null);
            return;
        }
        var options = new ArrayList<>(values);
        options.add(0, "");
        var labels = new String[options.size()];
        for (int i = 0; i < labels.length; i++) {
            String value = options.get(i);
            labels[i] = value.isEmpty() ? "模型默认" : SettingsSheet.effort(value);
            if (!value.isEmpty() && value.equals(model.defaultEffort())) labels[i] += " · 推荐";
        }
        int selected = Math.max(0, options.indexOf(level));
        page.row(choices, "思考强度", labels[selected], "", () ->
                owner.show(ui.dialog("思考强度").setSingleChoiceItems(labels, selected, (d, i) -> {
                    d.dismiss();
                    level = options.get(i);
                    levels();
                }).setNegativeButton("取消", null)));
    }

    private void save() {
        int count;
        try { count = ProviderProfiles.contextTokens(context.getText().toString()); }
        catch (IllegalArgumentException invalid) {
            context.requestFocus();
            context.setError(invalid.getMessage());
            return;
        }
        String name = label == null ? "" : label.getText().toString().strip();
        if (name.equals(model.name()) || name.equals(model.id()) && entry.spec(model.id()).name().isBlank())
            name = entry.spec(model.id()).name();
        var specs = new LinkedHashMap<>(entry.specs());
        try {
            var previous = entry.spec(model.id());
            var spec = new ProviderProfiles.Spec(name, count,
                    entry.direct() ? previous.reasoning() : reasoning != null && reasoning.isChecked(),
                    previous.efforts(), previous.defaultEffort(), level);
            if (spec.equals(ProviderProfiles.Spec.DEFAULT)) specs.remove(entry.specKey(model.id()));
            else specs.put(entry.specKey(model.id()), spec);
        } catch (IllegalArgumentException invalid) {
            page.ui.toast(invalid.getMessage());
            return;
        }
        owner.saveSettings(entry, entry.withSpecs(specs));
    }
}
