package com.ai.codex.nativechat;

import android.text.InputType;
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
    private final ChatSession.Model model;
    private final ChatStyle ui;
    private EditText label, context;
    private CheckBox reasoning;
    private LinearLayout choices;
    private String level;

    ProviderModelForm(ProviderPage page, ProviderScreen owner, ProviderProfiles.Entry entry,
                      ChatSession.Model model, boolean selected) {
        this.page = page;
        this.owner = owner;
        this.entry = entry;
        this.model = model;
        this.ui = page.ui;
        var spec = entry.spec(model.id());
        String name = model.name().isBlank() ? model.id() : model.name();
        var state = owner.state();
        boolean current = state.profiles().active().id().equals(entry.id()) && model.equals(state.currentModel());
        level = current ? state.effort() : selected ? state.settings().get(ChatSettings.EFFORT) : "";
        page.start("模型详情");
        page.section("模型");
        if (entry.api()) {
            page.row("模型 ID", model.id(), "", null);
            label = page.field(page.content, "显示名称", name, spec.name().isEmpty() ? name : spec.name(),
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            page.fieldHeader("上下文长度", "常用长度", this::presets);
            context = page.input("上下文长度", "跟随模型默认值",
                    spec.context() == 0 ? "" : String.valueOf(spec.context()), InputType.TYPE_CLASS_NUMBER);
            page.content.addView(context, -1, -2);
            page.note("按渠道实际支持的长度填写，留空跟随模型默认值。新建或重新打开对话时应用。", false);
        } else {
            page.row(name, model.id().equals(name) ? entry.label() : model.id(), "", null);
        }

        page.section("推理");
        if (entry.api() && (model.efforts().isEmpty() || spec.reasoning())) {
            reasoning = page.check(page.content, "此模型支持思考强度", spec.reasoning());
            reasoning.setOnCheckedChangeListener((button, checked) -> { level = ""; levels(); });
        }
        choices = ui.column();
        page.content.addView(choices, -1, -2);
        levels();
        if (reasoning != null)
            page.note("只在供应商支持时开启。未提供档位的模型可手动指定低、中、高。", false);
        if (entry.api()) {
            page.note("设为默认模型时会一起保存思考强度。", false);
            page.action("仅保存名称、上下文和能力", ui.accent, () -> submit(false));
        }
        page.primary("设为默认并使用", () -> submit(true));
    }

    private void presets() {
        int[] sizes = {0, 32000, 64000, 128000, 200000, 256000, 1000000};
        String[] labels = new String[sizes.length];
        String current = context.getText().toString().strip();
        int selected = -1;
        for (int i = 0; i < sizes.length; i++) {
            labels[i] = sizes[i] == 0 ? "模型默认" : tokens(sizes[i]);
            if (current.equals(sizes[i] == 0 ? "" : Integer.toString(sizes[i]))) selected = i;
        }
        owner.show(ui.dialog("上下文长度").setSingleChoiceItems(labels, selected, (d, i) -> {
            context.setText(sizes[i] == 0 ? "" : Integer.toString(sizes[i]));
            context.setSelection(context.length());
            d.dismiss();
        }).setNegativeButton("取消", null));
    }

    static String tokens(int n) {
        if (n == 1_000_000) return "1M";
        return n % 1000 == 0 ? n / 1000 + "K" : Integer.toString(n);
    }

    private void levels() {
        choices.removeAllViews();
        var values = reasoning == null ? model.efforts() : reasoning.isChecked()
                ? List.of("low", "medium", "high") : List.<String>of();
        if (values.isEmpty()) {
            level = "";
            if (reasoning == null)
                page.row(choices, "思考强度", "跟随模型默认值", "", null);
            return;
        }
        if (!values.contains(level)) level = "";
        var options = new ArrayList<>(values);
        options.add(0, "");
        var labels = new String[options.size()];
        for (int i = 0; i < labels.length; i++) {
            String value = options.get(i);
            labels[i] = value.isEmpty() ? "模型默认" : SettingsSheet.effort(value);
            if (!value.isEmpty() && value.equals(model.defaultEffort())) labels[i] += " · 推荐";
        }
        int selected = options.indexOf(level);
        page.row(choices, "思考强度", labels[selected], "", () ->
                owner.show(ui.dialog("思考强度").setSingleChoiceItems(labels, selected, (d, i) -> {
                    d.dismiss();
                    level = options.get(i);
                    levels();
                }).setNegativeButton("取消", null)));
    }

    private void submit(boolean use) {
        ProviderProfiles.Entry edited = entry;
        if (entry.api()) {
            int count;
            String raw = context.getText().toString().strip();
            try { count = raw.isEmpty() ? 0 : Integer.parseInt(raw); }
            catch (NumberFormatException invalid) { context.setError("请输入有效的上下文长度"); return; }
            String name = label.getText().toString().strip();
            if (name.equals(model.name()) || name.equals(model.id()) && entry.spec(model.id()).name().isBlank())
                name = entry.spec(model.id()).name();
            var specs = new LinkedHashMap<>(entry.specs());
            try {
                var spec = new ProviderProfiles.Spec(name, count, reasoning != null && reasoning.isChecked());
                if (spec.equals(ProviderProfiles.Spec.DEFAULT)) specs.remove(model.id());
                else specs.put(model.id(), spec);
            } catch (IllegalArgumentException invalid) {
                page.ui.toast(invalid.getMessage());
                return;
            }
            edited = new ProviderProfiles.Entry(entry.id(), entry.label(), entry.endpoint(),
                    entry.modelIds(), specs, entry.hasHeaders());
        }
        if (use) owner.choose(edited, model.id(), level);
        else if (edited.equals(entry)) owner.back();
        else owner.save(edited, ProviderSecrets.KEEP);
    }
}
