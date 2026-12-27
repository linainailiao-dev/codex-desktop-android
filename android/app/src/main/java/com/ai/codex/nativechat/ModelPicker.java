package com.ai.codex.nativechat;

import com.ai.codex.nativechat.provider.Model;

import android.graphics.Rect;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.ai.codex.R;
import java.util.List;
import java.util.function.Consumer;

/** Composer-anchored controls. Both the slider and the model list occupy the same floating surface. */
final class ModelPicker extends FrameLayout {
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private final View page;
    final LinearLayout button;
    private final TextView modelLabel, effortLabel, heading, modelName, unavailable;
    private final ImageView bolt;
    private final ImageButton speed, reset;
    private final ScrollView card;
    private final LinearLayout controls, captions;
    private int availableWidth;
    private boolean compactLabels;
    private final EffortSlider slider;
    private final Rect anchor = new Rect();
    private final Runnable restoreName = this::showName;
    private Runnable removeBack;
    private boolean browsing, preloaded, showingNote;
    private ChatSession.State state;
    private int oldAccessibility;

    ModelPicker(NativeChatActivity host, ChatStyle ui, View page) {
        super(host);
        this.host = host;
        this.ui = ui;
        this.page = page;
        setVisibility(GONE);
        setOnClickListener(v -> close());
        setClipChildren(false);
        setFilterTouchesWhenObscured(true);

        button = ui.row();
        button.setMinimumHeight(ui.dp(42));
        button.setFocusable(true);
        button.setGravity(Gravity.CENTER);
        ui.pad(button, 9, 2, 9, 2);
        button.setBackground(ui.ripple(0, 20));
        button.setOnClickListener(v -> open());
        bolt = new ImageView(host);
        bolt.setImageResource(R.drawable.ic_chat_bolt);
        bolt.setColorFilter(ui.ink);
        bolt.setVisibility(GONE);
        button.addView(bolt, ui.dp(16), ui.dp(16));
        captions = ui.row();
        captions.setGravity(Gravity.CENTER);
        captions.setBaselineAligned(false);
        button.addView(captions, new LinearLayout.LayoutParams(-2, -2, 1));
        modelLabel = ui.label("默认模型", 14, ui.ink, true);
        ui.single(modelLabel);
        modelLabel.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        ui.pad(modelLabel, 2, 0, 0, 0);
        captions.addView(modelLabel, new LinearLayout.LayoutParams(-2, -2, 1));
        effortLabel = ui.label("", 13, ui.muted, true);
        ui.single(effortLabel);
        effortLabel.setMaxWidth(ui.dp(61));
        ui.pad(effortLabel, 4, 0, 0, 0);
        effortLabel.setVisibility(GONE);
        captions.addView(effortLabel, -2, -2);
        button.setContentDescription("模型、思考强度和 FAST");

        card = new ScrollView(host);
        card.setFillViewport(false);
        card.setVerticalScrollBarEnabled(true);
        card.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        card.setBackground(ui.shape(ui.dark ? 0xff2b2b2e : ui.paper, 19,
                ui.dark ? 0xff404044 : ui.line));
        card.setClipToOutline(true);
        card.setElevation(ui.dp(11));
        card.setClickable(true);
        card.setAccessibilityPaneTitle("模型、思考强度和 FAST");
        addView(card, -2, -2);

        controls = ui.column();
        ui.pad(controls, 4, 5, 4, 4);
        var header = ui.row();
        header.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        speed = icon(R.drawable.ic_chat_bolt_off, "开启 FAST 加速", this::toggleFast);
        speed.setFilterTouchesWhenObscured(true);
        header.addView(speed, ui.dp(44), ui.dp(44));
        var center = ui.column();
        center.setGravity(Gravity.CENTER);
        center.setMinimumHeight(ui.dp(51));
        center.setFocusable(true);
        center.setBackground(ui.ripple(0, 12));
        center.setOnClickListener(v -> listModels());
        heading = ui.label("思考强度", 16, ui.ink, true);
        ui.single(heading);
        center.addView(heading);
        modelName = ui.label("", 13, ui.muted, false);
        modelName.setGravity(Gravity.CENTER);
        ui.single(modelName);
        modelName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        ui.pad(modelName, 0, 2, 0, 0);
        center.addView(modelName, -1, -2);
        header.addView(center, ui.flex());
        reset = icon(R.drawable.ic_chat_reset, "恢复当前模型的默认强度和标准速度", this::reset);
        reset.setColorFilter(ui.muted);
        header.addView(reset, ui.dp(44), ui.dp(44));
        controls.addView(header, -1, -2);

        slider = new EffortSlider(ui, this::preview, this::effort);
        var rail = new LinearLayout.LayoutParams(-1, ui.dp(49));
        rail.setMargins(ui.dp(6), 0, ui.dp(6), 0);
        controls.addView(slider, rail);
        unavailable = ui.label("", 13, ui.muted, false);
        unavailable.setGravity(Gravity.CENTER);
        unavailable.setMinimumHeight(ui.dp(44));
        unavailable.setBackground(ui.ripple(0, 15));
        unavailable.setOnClickListener(v -> listModels());
        controls.addView(unavailable, -1, -2);
        card.addView(controls, -1, -2);
    }

    private ImageButton icon(int id, String description, Runnable onClick) {
        ImageButton image = ui.icon(id, description, onClick);
        image.setTooltipText(description);
        ui.pad(image, 12, 12, 12, 12);
        return image;
    }

    void fit(int width) {
        compactLabels = width < ui.dp(334);
        ui.pad(button, compactLabels ? 3 : 7, 2, compactLabels ? 4 : 7, 2);
        arrange();
    }

    void available(int width) {
        if (availableWidth == width) return;
        availableWidth = width;
        arrange();
    }

    private void arrange() {
        boolean effort = effortLabel.length() > 0;
        effortLabel.setVisibility(effort ? VISIBLE : GONE);
        modelLabel.setTextSize(compactLabels ? 13 : 14);
        effortLabel.setTextSize(compactLabels ? 12 : 13);
        int room = availableWidth - button.getPaddingLeft() - button.getPaddingRight()
                - (bolt.getVisibility() == VISIBLE ? ui.dp(16) : 0);
        float needed = modelLabel.getPaint().measureText(modelLabel.getText().toString())
                + effortLabel.getPaint().measureText(effortLabel.getText().toString()) + ui.dp(8);
        boolean wrap = effort && availableWidth > 0 && needed > room;
        captions.setOrientation(wrap ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        modelLabel.setLayoutParams(new LinearLayout.LayoutParams(-2, -2, wrap ? 0 : 1));
        if (wrap) effortLabel.setTextSize(11);
        ui.pad(effortLabel, wrap ? 0 : 5, 0, 0, 0);
        modelLabel.setIncludeFontPadding(!wrap);
        effortLabel.setIncludeFontPadding(!wrap);
    }

    private static String display(Model model) {
        String name = model.name().isBlank() ? model.id() : model.name();
        return name.replaceFirst("(?i)^gpt-(\\d+(?:\\.\\d+)?)-", "GPT-$1 ");
    }

    private static String modelName(ChatSession.State state) {
        var model = state.currentModel();
        return model != null ? display(model) : state.model().isBlank() ? "默认模型" : state.model();
    }

    private static String level(ChatSession.State state) {
        var model = state.currentModel();
        return model == null ? state.effort() : model.level(state.effort());
    }

    void changed(ChatSession.State next) {
        ChatSession.State previous = state;
        state = next;
        boolean available = next != null && next.canChooseModel();
        boolean same = next != null && previous != null && next.threadId().equals(previous.threadId())
                && next.selection() == previous.selection() && next.profiles().active().equals(previous.profiles().active())
                && next.cwd().equals(previous.cwd()) && next.settings().provider().equals(previous.settings().provider());
        if (!same || !available || next.prompt() != null) close();
        if (button.isEnabled() != available) ui.enable(button, available);
        if (next == null) {
            preloaded = false;
            bolt.setVisibility(GONE);
            modelLabel.setText("默认模型");
            effortLabel.setText("");
            return;
        }
        if (previous != null && (!previous.profiles().active().equals(next.profiles().active())
                || !previous.models().isEmpty() && next.models().isEmpty()
                || !previous.settings().provider().equals(next.settings().provider()))) preloaded = false;
        if (!preloaded && next.ready() && next.models().isEmpty() && !next.loadingModels()
                && next.settings().loaded() && next.account().loaded()
                && (next.account().signedIn() || !next.account().required() || !next.settings().provider().equals("openai"))) {
            preloaded = true;
            host.act(session -> session.loadModels(true));
        }
        if (same && previous.models() == next.models() && previous.model().equals(next.model())
                && previous.effort().equals(next.effort()) && previous.fast() == next.fast()
                && previous.loadingModels() == next.loadingModels() && previous.working() == next.working()) return;
        String name = modelName(next);
        String value = level(next);
        String label = value.isBlank() ? "默认" : SettingsSheet.effort(value);
        bolt.setVisibility(next.fast() ? VISIBLE : GONE);
        modelLabel.setText(name);
        effortLabel.setText(value.isBlank() && next.model().isBlank() ? "" : label);
        effortLabel.setTextColor(EffortSlider.color(ui, value));
        arrange();
        button.setContentDescription("选择模型、思考强度和 FAST，" + name + "，" + label + "，FAST "
                + (next.fast() ? "开" : "关") + (next.working() ? "，可更新当前任务后续请求" : ""));
        if (getVisibility() != VISIBLE) return;
        if (browsing) listModels();
        else bind();
    }

    private void open() {
        if (state == null || !state.canChooseModel() || getVisibility() == VISIBLE) return;
        if (state.models().isEmpty() && !state.loadingModels()) host.act(ChatSession::loadModels);
        oldAccessibility = page.getImportantForAccessibility();
        page.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        button.setBackground(ui.ripple(ui.dark ? 0xff3c3c41 : 0xffe3e6ee, 20));
        setVisibility(VISIBLE);
        showControls();
        if (Build.VERSION.SDK_INT >= 33 && removeBack == null) {
            var dispatcher = host.getOnBackInvokedDispatcher();
            android.window.OnBackInvokedCallback callback = this::back;
            dispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback);
            removeBack = () -> dispatcher.unregisterOnBackInvokedCallback(callback);
        }
        card.animate().cancel();
        card.setAlpha(.2f);
        card.setTranslationY(ui.dp(6));
        card.animate().alpha(1f).translationY(0f).setDuration(130).setInterpolator(new DecelerateInterpolator()).start();
    }

    boolean back() {
        if (getVisibility() != VISIBLE) return false;
        if (browsing) showControls();
        else close();
        return true;
    }

    void close() {
        if (getVisibility() != VISIBLE) return;
        if (removeBack != null) removeBack.run();
        removeBack = null;
        card.animate().cancel();
        clearNote();
        browsing = false;
        setVisibility(GONE);
        page.setImportantForAccessibility(oldAccessibility);
        button.setBackground(ui.ripple(0, 20));
    }

    @Override protected void onDetachedFromWindow() {
        close();
        super.onDetachedFromWindow();
    }

    private void showControls() {
        browsing = false;
        clearNote();
        show(controls);
        bind();
    }

    private void show(View content) {
        if (card.getChildAt(0) != content) {
            card.removeAllViews();
            card.addView(content, -1, -2);
        }
        card.scrollTo(0, 0);
        requestLayout();
    }

    private void bind() {
        var current = state.currentModel();
        boolean canSpeed = state.fast() || (current != null && !current.fastTier().isEmpty());
        int accent = EffortSlider.color(ui, level(state));
        speed.setImageResource(state.fast() ? R.drawable.ic_chat_bolt : R.drawable.ic_chat_bolt_off);
        speed.setColorFilter(state.fast() ? accent : ui.muted);
        speed.setSelected(state.fast());
        speed.setAlpha(canSpeed ? 1f : .48f);
        String description = state.fast() ? "关闭 FAST 加速，当前会话和同渠道新对话会记住选择"
                : canSpeed ? "开启 FAST 加速，同渠道新对话会沿用，可能增加用量" : "当前模型未提供 FAST 加速";
        speed.setContentDescription(description);
        speed.setTooltipText(description);
        ui.enable(reset, current != null || state.fast());
        if (!showingNote) showName();
        preview(level(state));
        List<String> options = current == null ? List.of() : current.efforts();
        slider.bind(options, level(state));
        slider.setVisibility(options.isEmpty() ? GONE : VISIBLE);
        unavailable.setVisibility(options.isEmpty() ? VISIBLE : GONE);
        if (options.isEmpty()) {
            unavailable.setText(state.loadingModels() ? "正在读取模型…"
                    : state.models().isEmpty() ? "未获取到模型，点按重试"
                    : current == null ? "点按选择可用模型" : "该模型使用默认思考强度");
        }
    }

    private void preview(String value) {
        heading.setText(value.isBlank() ? "思考强度" : SettingsSheet.effort(value));
        heading.setTextColor(EffortSlider.color(ui, value));
        if (state != null && state.fast()) speed.setColorFilter(EffortSlider.color(ui, value));
    }

    private void showName() {
        clearNote();
        if (state == null) return;
        modelName.setTextColor(ui.muted);
        modelName.setText(modelName(state) + "  ›");
        ((View) modelName.getParent()).setContentDescription("选择模型，当前 " + modelName(state));
    }

    private void clearNote() {
        removeCallbacks(restoreName);
        showingNote = false;
    }

    private void note(String text) {
        clearNote();
        showingNote = true;
        modelName.setTextColor(ui.muted);
        modelName.setText(text);
        modelName.announceForAccessibility(text);
        postDelayed(restoreName, 1850);
    }

    // The engine serializes edits. Discard taps from a dismissed conversation or an invalidated catalog.
    private void apply(Consumer<ChatSession> edit) {
        var source = state;
        if (source == null) return;
        host.act(session -> {
            var live = session.state();
            if (live.canChooseModel() && live.models() == source.models()
                    && live.threadId().equals(source.threadId()) && live.cwd().equals(source.cwd())
                    && live.settings().provider().equals(source.settings().provider())) edit.accept(session);
        });
    }

    private void toggleFast() {
        if (state == null) return;
        var current = state.currentModel();
        boolean enable = !state.fast();
        if (enable && (current == null || current.fastTier().isEmpty())) {
            note(state.loadingModels() ? "正在读取模型…" : "该模型不支持 FAST");
            return;
        }
        var source = state;
        apply(session -> session.selectFast(source.threadId(), source.cwd(), source.model(), current, enable));
        note(enable ? "FAST · 用量增加" : "已恢复标准速度");
    }

    private void reset() {
        if (state == null) return;
        var selected = state.currentModel();
        apply(session -> {
            if (selected != null) session.selectModel(selected, selected.defaultLevel());
            var active = session.state();
            session.selectFast(active.threadId(), active.cwd(), active.model(), null, false);
        });
        note("已恢复默认强度和标准速度");
    }

    private void effort(String option) {
        if (state == null) return;
        var selected = state.currentModel();
        if (selected == null || !selected.efforts().contains(option)) return;
        apply(session -> session.selectModel(selected, option));
        if (option.equals("persistent") || option.equals("ultra")) note("使用额度消耗更快");
        else if (state.working()) note("正在更新当前任务");
        else showName();
    }

    private void listModels() {
        if (state == null || (state.loadingModels() && state.models().isEmpty())) return;
        if (state.models().isEmpty()) {
            host.act(ChatSession::loadModels);
            return;
        }
        clearNote();
        browsing = true;
        var list = ui.column();
        ui.pad(list, 6, 5, 6, 6);
        var back = ui.label("‹   选择模型", 13, ui.muted, true);
        back.setContentDescription("返回思考强度与 FAST");
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setMinHeight(ui.dp(38));
        ui.pad(back, 10, 3, 6, 3);
        back.setFocusable(true);
        back.setBackground(ui.ripple(0, 11));
        back.setOnClickListener(v -> showControls());
        list.addView(back, -1, -2);
        Model recommended = null;
        for (var model : state.models()) if (model.preferred()) { recommended = model; break; }
        if (recommended != null) addChoice(list, recommended, true, state.model().isEmpty());
        var current = state.currentModel();
        View marked = null;
        for (var model : state.models()) {
            boolean active = model.equals(current) && !state.model().isEmpty();
            View row = addChoice(list, model, false, active);
            if (active) marked = row;
        }
        show(list);
        View selected = marked;
        if (selected != null) list.addOnLayoutChangeListener(new OnLayoutChangeListener() {
            @Override public void onLayoutChange(View view, int left, int top, int right, int bottom,
                    int oldLeft, int oldTop, int oldRight, int oldBottom) {
                view.removeOnLayoutChangeListener(this);
                if (selected.getBottom() > card.getHeight()) card.scrollTo(0, selected.getTop() - ui.dp(50));
            }
        });
    }

    private View addChoice(LinearLayout list, Model model, boolean recommended, boolean selected) {
        var row = ui.row();
        row.setMinimumHeight(ui.dp(42));
        row.setBackground(ui.ripple(0, 11));
        ui.pad(row, 10, 6, 9, 6);
        var labels = ui.column();
        var name = ui.label(recommended ? "默认" : display(model), 15, ui.ink, false);
        ui.single(name);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        labels.addView(name, -1, -2);
        if (recommended) labels.addView(ui.label("推荐模型 · " + display(model), 12, ui.muted, false));
        row.addView(labels, ui.flex());
        if (selected) {
            var tick = new ImageView(host);
            tick.setImageResource(R.drawable.ic_chat_check);
            tick.setColorFilter(ui.ink);
            row.addView(tick, ui.dp(19), ui.dp(19));
        }
        row.setContentDescription((recommended ? "默认，" : "") + display(model)
                + (model.fastTier().isEmpty() ? "" : "，支持 FAST") + (selected ? "，已选中" : ""));
        row.setSelected(selected);
        row.setFocusable(true);
        row.setOnClickListener(v -> {
            if (state == null || !state.models().contains(model)) return;
            if (!selected || recommended) {
                String preferred = state.profiles().active().spec(model.id()).preferredEffort();
                String option = model.efforts().contains(preferred) ? preferred
                        : recommended ? model.defaultLevel() : model.level(level(state));
                apply(session -> session.selectModel(model, option));
            }
            showControls();
            if (state.working() && (!selected || recommended)) note("正在更新当前任务");
        });
        list.addView(row, -1, -2);
        return row;
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        if (!(getParent() instanceof ViewGroup root)) return;
        button.getDrawingRect(anchor);
        root.offsetDescendantRectToMyCoords(button, anchor);
        int left = page.getPaddingLeft() + ui.dp(9);
        int right = getWidth() - page.getPaddingRight() - ui.dp(9);
        int top = page.getPaddingTop() + ui.dp(6);
        int bottom = Math.max(top + 1, anchor.top - ui.dp(4));
        float font = Math.min(1.25f, Math.max(1f, getResources().getConfiguration().fontScale));
        int width = Math.max(1, Math.min(right - left, Math.round(ui.dp(276) * font)));
        int room = Math.min(bottom - top, Math.round(ui.dp(390) * font));
        card.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST));
        int x = Math.max(left, Math.min(right - width, anchor.right - width));
        card.layout(x, bottom - card.getMeasuredHeight(), x + width, bottom);
    }
}
