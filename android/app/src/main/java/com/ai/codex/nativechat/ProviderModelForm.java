package com.ai.codex.nativechat;

import android.text.InputType;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import com.ai.codex.R;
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
        page.start("模型详情", null);
        page.heading(name, model.id().equals(name) ? entry.label() : model.id());
        page.section("基本信息");
        if (entry.api()) {
            label = page.field(page.card(), "名称", name, spec.name().isEmpty() ? name : spec.name(),
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            page.section("Token 上限");
            var limits = page.card();
            context = page.field(limits, "上下文长度", "跟随模型默认值",
                    spec.context() == 0 ? "" : String.valueOf(spec.context()), InputType.TYPE_CLASS_NUMBER);
            var preset = ui.row();
            var scroll = new HorizontalScrollView(page.host);
            scroll.setHorizontalScrollBarEnabled(false);
            ui.pad(preset, 12, 0, 8, 7);
            scroll.addView(preset, -2, -2);
            limits.addView(scroll, -1, -2);
            for (int n : new int[]{32000, 64000, 128000, 200000, 256000, 1000000, 0}) {
                var chip = ui.action(n == 0 ? "默认" : tokens(n), ui.ink, page.soft, () -> {
                    context.setText(n == 0 ? "" : Integer.toString(n));
                    context.setSelection(context.length());
                });
                chip.setTextSize(13);
                chip.setMinHeight(ui.dp(35));
                ui.pad(chip, 11, 4, 11, 4);
                var p = new LinearLayout.LayoutParams(-2, -2);
                p.setMarginEnd(ui.dp(6));
                preset.addView(chip, p);
            }
            page.note("按渠道实际支持的长度填写。新建或重新打开对话时应用。", false);
        } else {
            var card = page.card();
            page.row(card, R.drawable.ic_channel_chip, model.id(), "模型 ID", "", null);
        }

        page.section("思考");
        var card = page.card();
        if (entry.api() && (model.efforts().isEmpty() || spec.reasoning())) {
            reasoning = new CheckBox(page.host);
            reasoning.setText("此模型支持思考强度");
            reasoning.setTextSize(15);
            reasoning.setTextColor(ui.ink);
            reasoning.setChecked(spec.reasoning());
            reasoning.setMinHeight(ui.dp(48));
            var p = new LinearLayout.LayoutParams(-1, -2);
            p.setMarginStart(ui.dp(10));
            card.addView(reasoning, p);
            reasoning.setOnCheckedChangeListener((button, checked) -> { level = ""; levels(); });
        }
        choices = ui.column();
        card.addView(choices, -1, -2);
        levels();
        if (reasoning != null)
            page.note("只在供应商支持时开启。未提供档位的模型可手动指定低、中、高。", false);
        if (entry.api()) {
            page.note("点「设为默认并使用」可一起保存思考强度。", false);
            var save = ui.action("仅保存名称、上下文和能力", ui.accent, 0, () -> submit(false));
            page.content.addView(save, -1, -2);
        }
        page.primary("设为默认并使用", () -> submit(true));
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
                page.row(choices, 0, "模型默认", "这个模型没有额外的强度选项", "", null);
            return;
        }
        if (!values.contains(level)) level = "";
        var options = new ArrayList<>(values);
        options.add(0, "");
        for (var value : options) {
            boolean current = level.equals(value);
            var row = ui.row();
            ui.pad(row, 16, 0, 16, 0);
            row.setMinimumHeight(ui.dp(48));
            row.setBackground(ui.ripple(0, 15));
            row.setFocusable(true);
            row.setSelected(current);
            String text = value.isBlank() ? "模型默认" : SettingsSheet.effort(value);
            if (!value.isEmpty() && value.equals(model.defaultEffort())) text += "  ·  推荐";
            row.addView(ui.label(text, 15, current ? ui.accent : ui.ink, current), ui.flex());
            if (current) row.addView(page.icon(R.drawable.ic_channel_check, 19, ui.accent));
            row.setOnClickListener(v -> { level = value; levels(); });
            choices.addView(row, -1, -2);
        }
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
