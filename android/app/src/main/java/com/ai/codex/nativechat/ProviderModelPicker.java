package com.ai.codex.nativechat;

import android.app.Dialog;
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
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import com.ai.codex.R;
import com.ai.codex.nativechat.provider.ProviderDiscovery.Item;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/** Selections belong to the channel draft and survive filtering. No credentials enter this page. */
final class ProviderModelPicker {
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private final Set<String> existing;
    private final List<Item> catalogue;
    private final ArrayList<Item> visible = new ArrayList<>();
    private final LinkedHashMap<String, Item> selection = new LinkedHashMap<>();
    private final Rows rows = new Rows();
    private final TextView count, selectAll, submit, compactSubmit;
    private final SettingsLayout page;
    private final Dialog dialog;
    private final ListView list;
    private final EditText search;
    private final int capacity;
    private boolean clearVisible;

    static Dialog show(NativeChatActivity host, ChatStyle ui, List<Item> available, Set<String> existing,
                       Consumer<List<Item>> add) {
        return new ProviderModelPicker(host, ui, available, existing, add).dialog;
    }

    private ProviderModelPicker(NativeChatActivity host, ChatStyle ui, List<Item> available,
                                Set<String> existing, Consumer<List<Item>> add) {
        this.host = host;
        this.ui = ui;
        this.existing = Set.copyOf(existing);
        capacity = Math.max(0, 100 - existing.size());
        var byId = new LinkedHashMap<String, Item>();
        for (var item : available) byId.putIfAbsent(item.id(), item);
        catalogue = List.copyOf(byId.values());

        dialog = new Dialog(host, ui.dark ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar);
        page = new SettingsLayout(ui);
        page.title("选择模型", "返回编辑", dialog::cancel);
        Runnable confirm = () -> {
            if (selection.isEmpty() || !dialog.isShowing()) return;
            var items = List.copyOf(selection.values());
            dialog.dismiss();
            add.accept(items);
        };
        compactSubmit = ui.action("添加", ui.accent, 0, confirm);
        compactSubmit.setFilterTouchesWhenObscured(true);
        compactSubmit.setVisibility(View.GONE);
        page.top.addView(compactSubmit);

        var body = ui.column();
        ui.pad(body, 16, 4, 16, 0);
        page.root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        var find = ui.row();
        find.setBackground(ui.shape(ui.surface, 16, 0));
        ui.pad(find, 14, 0, 2, 0);
        search = new EditText(host) {
            @Override protected void onWindowVisibilityChanged(int visibility) {
                super.onWindowVisibilityChanged(visibility);
                if (visibility != VISIBLE && hasFocus()) ProviderModelPicker.this.hideKeyboard();
            }
        };
        search.setSaveEnabled(false);
        search.setSingleLine();
        search.setHint("搜索模型名称或 ID");
        search.setContentDescription("搜索模型名称或 ID");
        search.setTextSize(15);
        search.setTextColor(ui.ink);
        search.setHintTextColor(ui.muted);
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        search.setFilters(new InputFilter[]{new InputFilter.LengthFilter(180)});
        search.setBackground(null);
        search.setMinHeight(ui.dp(48));
        ui.adorn(search, R.drawable.ic_chat_search, true);
        find.addView(search, ui.flex());
        var clear = ui.icon(R.drawable.ic_chat_close, "清空搜索", () -> search.setText(""));
        clear.setVisibility(View.GONE);
        find.addView(clear);
        body.addView(find, -1, -2);
        search.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            hideKeyboard();
            return true;
        });

        var controls = ui.row();
        count = ui.label("", 14, ui.muted, true);
        ui.pad(count, 4, 0, 4, 0);
        ui.single(count);
        controls.addView(count, ui.flex());
        selectAll = ui.action("全选", ui.accent, 0, this::toggleAll);
        selectAll.setMinWidth(ui.dp(48));
        ui.pad(selectAll, 12, 0, 4, 0);
        controls.addView(selectAll);
        body.addView(controls, -1, -2);

        var results = new FrameLayout(host);
        list = new ListView(host);
        list.setDivider(new ColorDrawable(0));
        list.setDividerHeight(ui.dp(4));
        list.setSelector(android.R.color.transparent);
        list.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        list.setAdapter(rows);
        list.setOnItemClickListener((parent, row, pos, id) -> toggle(rows.getItem(pos)));
        results.addView(list, -1, -1);
        var empty = ui.label("没有找到匹配的模型", 14, ui.muted, false);
        empty.setGravity(Gravity.CENTER);
        empty.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        results.addView(empty, -1, -1);
        list.setEmptyView(empty);
        body.addView(results, new LinearLayout.LayoutParams(-1, 0, 1));

        submit = page.button("添加", confirm);
        var bottom = new LinearLayout.LayoutParams(-1, -2);
        bottom.setMargins(0, ui.dp(8), 0, ui.dp(12));
        body.addView(submit, bottom);
        // Keep results reachable above the keyboard in landscape and split screen.
        body.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            boolean compact = b - t < ui.dp(300);
            compactSubmit.setVisibility(compact ? View.VISIBLE : View.GONE);
            submit.setVisibility(compact ? View.GONE : View.VISIBLE);
            controls.setVisibility(b - t < ui.dp(170) ? View.GONE : View.VISIBLE);
        });
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) { }
            public void afterTextChanged(Editable text) {
                clear.setVisibility(text.length() == 0 ? View.GONE : View.VISIBLE);
                filter(text.toString());
            }
        });
        filter("");
        page.show(dialog);
    }

    private void hideKeyboard() {
        page.root.requestFocus();
        var controller = page.root.getWindowInsetsController();
        if (controller != null) controller.hide(WindowInsets.Type.ime());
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
        String results = search.length() == 0 ? "模型 · " + visible.size() : "找到 " + visible.size() + " 个";
        count.setText(results + (capacity == selection.size() ? " · 已达上限" : ""));
        boolean active = !selection.isEmpty();
        String label = active ? "添加（" + selection.size() + "）" : "添加";
        submit.setText(label);
        compactSubmit.setText(label);
        ui.enable(submit, active);
        ui.enable(compactSubmit, active);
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
        private final TextView title = ui.label("", 16, ui.ink, true);
        private final TextView detail = ui.label("", 13, ui.muted, false);
        private final TextView saved = ui.label("已添加", 13, ui.muted, false);
        private final ImageView check = new ImageView(host);

        Choice() {
            super(host);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(ui.dp(56));
            ui.pad(this, 16, 12, 14, 12);
            var labels = ui.column();
            ui.pad(labels, 0, 0, 8, 0);
            ui.single(title);
            title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            ui.single(detail);
            detail.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            ui.pad(detail, 0, 3, 0, 0);
            labels.addView(title, -1, -2);
            labels.addView(detail, -1, -2);
            addView(labels, ui.flex());
            addView(saved);
            check.setImageResource(R.drawable.ic_chat_check);
            check.setColorFilter(ui.accent);
            check.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(check, ui.dp(20), ui.dp(20));
        }

        void bind(Item item) {
            boolean added = existing.contains(item.id());
            boolean checked = selection.containsKey(item.id());
            boolean alias = !item.name().isBlank() && !item.name().equalsIgnoreCase(item.id());
            title.setText(alias ? item.name() : item.id());
            title.setTextColor(added ? ui.muted : checked ? ui.accent : ui.ink);
            detail.setText(alias ? item.id() : "");
            detail.setVisibility(alias ? VISIBLE : GONE);
            saved.setVisibility(added ? VISIBLE : GONE);
            check.setVisibility(checked ? VISIBLE : GONE);
            if (getBackground() == null || isActivated() != checked) {
                setActivated(checked);
                setBackground(ui.ripple(checked ? ui.tint : ui.surface, 16));
            }
            setEnabled(!added);
            setContentDescription(alias ? item.name() + "，" + item.id() : item.id());
            setStateDescription(added ? "已添加" : checked ? "已选择" : "未选择");
        }
    }
}
