package com.ai.codex.nativechat;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.ColorDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import com.ai.codex.R;
import com.ai.codex.nativechat.ProviderDiscovery.Item;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/** Selections belong to the channel draft and survive filtering. No credentials enter this sheet. */
final class ProviderModelPicker {
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private final Set<String> existing;
    private final List<Item> catalogue;
    private final ArrayList<Item> visible = new ArrayList<>();
    private final LinkedHashMap<String, Item> selection = new LinkedHashMap<>();
    private final Rows rows = new Rows();
    private final TextView count, selectAll, submit;
    private final LinearLayout sheet, header, controls;
    private final ListView list;
    private final EditText search;
    private final int capacity, blue;
    private boolean clearVisible;

    static Dialog show(NativeChatActivity host, ChatStyle ui, List<Item> available, Set<String> existing,
                       Consumer<List<Item>> add) {
        return new ProviderModelPicker(host, ui, available, existing).open(add);
    }

    private ProviderModelPicker(NativeChatActivity host, ChatStyle ui, List<Item> available, Set<String> existing) {
        this.host = host;
        this.ui = ui;
        this.existing = Set.copyOf(existing);
        capacity = Math.max(0, 100 - existing.size());
        var byId = new LinkedHashMap<String, Item>();
        for (var item : available) byId.putIfAbsent(item.id(), item);
        catalogue = List.copyOf(byId.values());
        blue = ui.dark ? 0xff9cb7ff : 0xff4564ae;

        sheet = ui.column();
        sheet.setClickable(true);
        sheet.setFocusableInTouchMode(true);
        sheet.setAccessibilityPaneTitle("选择模型");
        var surface = ui.shape(ui.dark ? ui.surface : 0xfff6faff, 0, 0);
        float radius = ui.dp(24);
        surface.setCornerRadii(new float[]{radius, radius, radius, radius, 0, 0, 0, 0});
        sheet.setBackground(surface);

        header = ui.row();
        var heading = ui.label("选择模型", 18, ui.ink, true);
        heading.setAccessibilityHeading(true);
        header.addView(heading, ui.flex());
        sheet.addView(header, -1, ui.dp(48));

        search = new EditText(host);
        search.setSaveEnabled(false);
        search.setSingleLine();
        search.setHint("搜索模型");
        search.setTextSize(16);
        search.setTextColor(ui.ink);
        search.setHintTextColor(ui.muted);
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        search.setFilters(new InputFilter[]{new InputFilter.LengthFilter(180)});
        search.setBackground(ui.shape(ui.paper, 15, ui.dark ? ui.line : 0xffb8c1cf));
        ui.pad(search, 14, 4, 12, 4);
        ui.adorn(search, R.drawable.ic_channel_search, true);
        search.getCompoundDrawablesRelative()[0].setTint(ui.muted);
        sheet.addView(search, -1, ui.dp(48));
        search.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            hideKeyboard();
            return true;
        });

        controls = ui.row();
        count = ui.label("", 13, ui.muted, true);
        ui.single(count);
        controls.addView(count, ui.flex());
        selectAll = ui.action("全选", blue, 0, this::toggleAll);
        ui.pad(selectAll, 10, 0, 4, 0);
        controls.addView(selectAll, -2, -1);
        sheet.addView(controls, -1, ui.dp(44));

        var results = new FrameLayout(host);
        list = new ListView(host);
        list.setDivider(null);
        list.setAdapter(rows);
        list.setOnItemClickListener((parent, row, pos, id) -> toggle(rows.getItem(pos)));
        results.addView(list, -1, -1);
        var empty = ui.label("没有找到匹配的模型", 14, ui.muted, false);
        empty.setGravity(Gravity.CENTER);
        results.addView(empty, -1, -1);
        list.setEmptyView(empty);
        sheet.addView(results, new LinearLayout.LayoutParams(-1, 0, 1));
        submit = ui.action("添加", ui.paper, blue, () -> { });
        var bottom = new LinearLayout.LayoutParams(-1, ui.dp(46));
        bottom.topMargin = ui.dp(6);
        sheet.addView(submit, bottom);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) { }
            public void afterTextChanged(Editable text) { filter(text.toString()); }
        });
        filter("");
    }

    private Dialog open(Consumer<List<Item>> add) {
        var dialog = new Dialog(host, ui.dark ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar);
        var window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(.38f);
        window.setDecorFitsSystemWindows(false);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        var root = new SheetHost();
        root.setOnClickListener(v -> dialog.cancel());
        var close = ui.icon(R.drawable.ic_chat_close, "关闭", dialog::cancel);
        close.setColorFilter(ui.muted);
        close.setBackground(new android.graphics.drawable.InsetDrawable(
                ui.ripple(ui.dark ? ui.line : 0xffe8edf3, 18), ui.dp(6)));
        header.addView(close, ui.dp(44), ui.dp(44));
        submit.setOnClickListener(v -> {
            if (selection.isEmpty()) return;
            var items = List.copyOf(selection.values());
            dialog.dismiss();
            add.accept(items);
        });
        dialog.setContentView(root);
        dialog.show();
        window.setLayout(-1, -1);
        root.requestApplyInsets();
        sheet.requestFocus();
        return dialog;
    }

    private void hideKeyboard() {
        sheet.requestFocus();
        var controller = sheet.getWindowInsetsController();
        if (controller != null) controller.hide(WindowInsets.Type.ime());
    }

    private final class SheetHost extends FrameLayout {
        private Insets insets = Insets.NONE;
        private boolean ime, animateIn = true;

        SheetHost() {
            super(host);
            addView(sheet, new LayoutParams(-1, -1, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
            setOnApplyWindowInsetsListener((v, window) -> {
                insets = window.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                        | WindowInsets.Type.ime());
                ime = window.isVisible(WindowInsets.Type.ime());
                requestLayout();
                return WindowInsets.CONSUMED;
            });
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int available = Math.max(0, MeasureSpec.getSize(heightSpec) - insets.top - insets.bottom);
            int horizontal = Math.max(0, MeasureSpec.getSize(widthSpec) - insets.left - insets.right);
            int bottom = ime ? insets.bottom : 0;
            setPadding(insets.left, insets.top, insets.right, bottom);
            var params = (LayoutParams) sheet.getLayoutParams();
            params.height = (ime || available < ui.dp(470) ? available : Math.round(available * .78f))
                    + insets.bottom - bottom;
            params.width = Math.min(horizontal, ui.dp(620));
            boolean compact = available < ui.dp(290);
            header.setVisibility(compact ? GONE : VISIBLE);
            controls.setVisibility(available < ui.dp(210) ? GONE : VISIBLE);
            sheet.setPadding(ui.dp(16), ui.dp(compact ? 10 : 5), ui.dp(16),
                    insets.bottom - bottom + ui.dp(compact ? 5 : 10));
            super.onMeasure(widthSpec, heightSpec);
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            if (animateIn && sheet.getHeight() > 0) {
                animateIn = false;
                sheet.setTranslationY(sheet.getHeight());
                sheet.animate().translationY(0).setDuration(210).setInterpolator(new DecelerateInterpolator()).start();
            }
        }

        @Override protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            if (visibility != VISIBLE && search.hasFocus()) hideKeyboard();
        }
    }

    private void filter(String query) {
        String term = query.strip().toLowerCase(Locale.ROOT);
        visible.clear();
        for (var item : catalogue) {
            if (term.isEmpty() || item.id().toLowerCase(Locale.ROOT).contains(term)
                    || item.name().toLowerCase(Locale.ROOT).contains(term)) visible.add(item);
        }
        refresh();
        list.setSelection(0);
    }

    private void refresh() {
        int available = 0, checked = 0;
        for (var item : visible) {
            if (existing.contains(item.id())) continue;
            available++;
            if (selection.containsKey(item.id())) checked++;
        }
        clearVisible = checked > 0 && (checked == available || selection.size() == capacity);
        selectAll.setText(clearVisible ? "取消全选" : "全选");
        ui.enable(selectAll, available > 0 && (clearVisible || selection.size() < capacity));
        count.setText("共 " + visible.size() + " 个" + (capacity == selection.size() ? "  ·  已达 100 个上限" : ""));
        boolean active = !selection.isEmpty();
        submit.setEnabled(active);
        submit.setText(active ? "添加（" + selection.size() + "）" : "添加");
        submit.setTextColor(active ? ui.paper : ui.muted);
        submit.setBackground(ui.ripple(active ? blue : ui.dark ? ui.line : 0xffdce2e8, 14));
        rows.notifyDataSetChanged();
    }

    private void toggle(Item item) {
        if (existing.contains(item.id())) return;
        if (selection.remove(item.id()) == null) {
            if (selection.size() == capacity) { ui.toast("每个渠道最多添加 100 个模型"); return; }
            selection.put(item.id(), item);
        }
        refresh();
    }

    private void toggleAll() {
        for (var item : visible) {
            if (existing.contains(item.id())) continue;
            if (clearVisible) selection.remove(item.id());
            else if (selection.size() < capacity) selection.put(item.id(), item);
            else if (!selection.containsKey(item.id())) {
                ui.toast("每个渠道最多添加 100 个模型，已选至上限");
                break;
            }
        }
        refresh();
    }

    private final class Rows extends BaseAdapter {
        public int getCount() { return visible.size(); }
        public Item getItem(int position) { return visible.get(position); }
        public long getItemId(int position) { return position; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int pos) { return !existing.contains(getItem(pos).id()); }
        @Override public View getView(int pos, View convertView, ViewGroup parent) {
            var row = convertView instanceof Choice reused ? reused : new Choice();
            row.bind(getItem(pos));
            return row;
        }
    }

    private final class Choice extends LinearLayout {
        private final ImageView dot = new ImageView(host);
        private final TextView title = ui.label("", 15, ui.ink, true);
        private final TextView name = ui.label("", 13, ui.muted, false);
        private final TextView saved = ui.label("已添加", 12, ui.muted, false);

        Choice() {
            super(host);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(ui.dp(62));
            ui.pad(this, 2, 6, 4, 6);
            ui.pad(dot, 3, 3, 3, 3);
            addView(dot, ui.dp(20), ui.dp(20));
            var labels = ui.column();
            ui.pad(labels, 12, 0, 6, 0);
            ui.single(title);
            title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            ui.single(name);
            ui.pad(name, 0, 3, 0, 0);
            labels.addView(title);
            labels.addView(name);
            addView(labels, ui.flex());
            addView(saved);
        }

        void bind(Item item) {
            boolean added = existing.contains(item.id());
            boolean checked = selection.containsKey(item.id());
            title.setText(item.id());
            title.setTextColor(added ? ui.muted : ui.ink);
            name.setText(item.name());
            saved.setVisibility(added ? VISIBLE : GONE);
            dot.setBackground(checked || added ? ui.shape(added ? ui.line : blue, 12, 0)
                    : ui.shape(0, 12, ui.dark ? ui.muted : 0xffb9c4d1));
            dot.setImageResource(checked || added ? R.drawable.ic_channel_check : 0);
            dot.setColorFilter(added ? ui.muted : ui.paper);
            setEnabled(!added);
            setStateDescription(added ? "已添加" : checked ? "已选择" : "未选择");
        }
    }
}
