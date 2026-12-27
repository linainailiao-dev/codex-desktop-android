package com.ai.codex.nativechat;

import static com.ai.codex.nativechat.transport.Protocol.*;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.net.Uri;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import com.ai.codex.R;
import com.ai.codex.nativechat.PluginCatalog.Entry;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** Plugin work is scoped to the app-server for the active profile and working directory. */
final class PluginPage {
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private ChatSession.State state;
    private SettingsLayout page;
    private Dialog dialog, detail;
    private AlertDialog confirm;
    private SettingsTabs tabs;
    private TextView status, categoryButton, emptyTitle, emptyHint, emptyAction;
    private ImageView illustration;
    private ProgressBar spinner;
    private View empty;
    private String category = "";
    private final List<String> categories = new ArrayList<>();
    private EditText search;
    private View refresh;
    private ListView list;
    private Rows rows;
    private boolean browse, loading, changing, partial;
    private int generation;
    private List<Entry> entries = List.of();
    private final ArrayList<Entry> visible = new ArrayList<>();

    PluginPage(NativeChatActivity host, ChatStyle ui) {
        this.host = host;
        this.ui = ui;
    }

    private Dialog window() {
        return new Dialog(host, ui.dark ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar);
    }

    void open(ChatSession.State next) {
        if (dialog != null) return;
        state = next;
        dialog = window();
        page = new SettingsLayout(ui);
        page.title("插件", "返回设置", this::close);
        refresh = ui.icon(R.drawable.ic_chat_refresh, "刷新插件列表", () -> load(true));
        page.top.addView(refresh);
        var body = ui.column();
        ui.pad(body, 16, 4, 16, 0);
        page.root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        tabs = new SettingsTabs(ui, new String[]{"已安装", "插件市场"}, 0, index -> switchTab(index == 1));
        var spacing = new LinearLayout.LayoutParams(-1, -2);
        spacing.bottomMargin = ui.dp(12);
        body.addView(tabs, spacing);
        addSearch(body);
        var filterRow = ui.row();
        filterRow.setMinimumHeight(ui.dp(44));
        status = ui.label("", 13, ui.muted, true);
        ui.pad(status, 4, 5, 4, 5);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        filterRow.addView(status, ui.flex());
        categoryButton = ui.action("全部分类", ui.ink, 0, this::pickCategory);
        categoryButton.setMaxWidth(ui.dp(145));
        ui.single(categoryButton);
        ui.adorn(categoryButton, R.drawable.ic_chat_chevron, false);
        ui.pad(categoryButton, 8, 0, 2, 0);
        filterRow.addView(categoryButton);
        body.addView(filterRow, -1, -2);
        rows = new Rows();
        list = new ListView(host);
        list.setDivider(null);
        list.setDividerHeight(ui.dp(7));
        list.setSelector(android.R.color.transparent);
        list.setAdapter(rows);
        list.setOnItemClickListener((parent, row, position, id) -> openDetails(rows.getItem(position)));
        list.setPadding(0, 0, 0, ui.dp(24));
        list.setClipToPadding(false);
        var results = new FrameLayout(host);
        results.addView(list, -1, -1);
        empty = emptyState();
        results.addView(empty, -1, -1);
        list.setEmptyView(empty);
        body.addView(results, new LinearLayout.LayoutParams(-1, 0, 1));
        dialog.setOnDismissListener(d -> { if (d == dialog) clear(); });
        page.show(dialog);
        switchTab(false);
    }

    private void addSearch(LinearLayout body) {
        var field = ui.row();
        field.setBackground(ui.shape(ui.paper, 15, ui.line));
        ui.pad(field, 14, 0, 2, 0);
        search = new EditText(host) {
            @Override protected void onWindowVisibilityChanged(int visibility) {
                super.onWindowVisibilityChanged(visibility);
                if (visibility != VISIBLE && hasFocus()) hideKeyboard();
            }
        };
        search.setSaveEnabled(false);
        search.setSingleLine();
        search.setHint("搜索插件、分类或开发者");
        search.setContentDescription("搜索插件、分类或开发者");
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        search.setFilters(new InputFilter[]{new InputFilter.LengthFilter(160)});
        search.setBackground(null);
        search.setMinHeight(ui.dp(46));
        search.setTextSize(15);
        search.setTextColor(ui.ink);
        search.setHintTextColor(ui.muted);
        ui.adorn(search, R.drawable.ic_chat_search, true);
        field.addView(search, ui.flex());
        var clear = ui.icon(R.drawable.ic_chat_close, "清空搜索", () -> search.setText(""));
        clear.setVisibility(View.GONE);
        field.addView(clear);
        body.addView(field, -1, -2);
        search.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            hideKeyboard();
            return true;
        });
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable s) {
                clear.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
                if (dialog != null && rows != null) filter();
            }
        });
    }

    private void hideKeyboard() {
        if (page == null) return;
        page.root.requestFocus();
        var controller = page.root.getWindowInsetsController();
        if (controller != null) controller.hide(WindowInsets.Type.ime());
    }

    void close() {
        if (dialog == null) return;
        dialog.dismiss();
        clear();
    }

    private void clear() {
        generation++;
        if (confirm != null) confirm.dismiss();
        if (detail != null) detail.dismiss();
        confirm = null;
        detail = dialog = null;
        page = null;
        state = null;
        entries = List.of();
        visible.clear();
        status = categoryButton = emptyTitle = emptyHint = emptyAction = null;
        illustration = null;
        spinner = null;
        empty = null;
        tabs = null;
        category = "";
        categories.clear();
        refresh = search = null;
        rows = null;
        list = null;
        changing = loading = partial = false;
    }

    void changed(ChatSession.State next) {
        if (dialog == null) return;
        var old = state;
        state = next;
        if (old.selection() != next.selection() || !old.cwd().equals(next.cwd())
                || !old.profiles().active().id().equals(next.profiles().active().id())
                || !old.account().email().equals(next.account().email())
                || !old.account().workspace().equals(next.account().workspace())) close();
    }

    private void switchTab(boolean catalog) {
        if (changing) return;
        browse = catalog;
        tabs.select(catalog ? 1 : 0);
        category = "";
        hideKeyboard();
        if (search.length() > 0) search.setText("");
        load(false);
    }

    private void load(boolean force) {
        if (changing) return;
        int current = ++generation;
        loading = true;
        categories.clear();
        entries = List.of();
        partial = false;
        ui.enable(refresh, false);
        filter();
        boolean all = browse;
        var roots = new JSONArray().put(state.cwd());
        JSONObject params = all ? object("cwds", roots, "forceRefetch", force) : object("cwds", roots);
        host.act(s -> s.workspace.global(all ? "plugin/list" : "plugin/installed", params, (data, error) -> {
            if (!all && (error != null || data == null)) {
                s.workspace.global("plugin/list", params, (fallback, ignored) -> received(current, fallback));
            } else received(current, data);
        }));
    }

    private void received(int current, JSONObject data) {
        var result = PluginCatalog.parse(data);
        host.runOnUiThread(() -> {
            if (current != generation || dialog == null) return;
            entries = result.entries();
            var names = new java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            for (var e : entries) if (browse || e.installed()) names.add(categoryName(e));
            categories.clear();
            categories.addAll(names);
            if (!categories.contains(category) || categories.size() < 2) category = "";
            partial = result.partial();
            loading = false;
            ui.enable(refresh, true);
            filter();
        });
    }

    private String categoryName(Entry e) {
        return e.category().isBlank() ? "其他" : e.category();
    }

    private void pickCategory() {
        if (changing || loading || categories.size() < 2) return;
        hideKeyboard();
        var choices = new ArrayList<>(categories);
        choices.add(0, "全部分类");
        confirm = ui.dialog("插件分类").setSingleChoiceItems(choices.toArray(new String[0]),
                category.isEmpty() ? 0 : choices.indexOf(category), (d, i) -> {
                    d.dismiss();
                    if (dialog == null) return;
                    category = i == 0 ? "" : choices.get(i);
                    filter();
                }).setNegativeButton("取消", null).show();
    }

    private View emptyState() {
        var scroll = new ScrollView(host);
        scroll.setFillViewport(true);
        var column = ui.column();
        column.setGravity(Gravity.CENTER);
        ui.pad(column, 18, 16, 18, 48);
        illustration = ui.glyph(R.drawable.ic_chat_plugin, ui.accent);
        illustration.setBackground(ui.shape(ui.tint, 22, 0));
        ui.pad(illustration, 16, 16, 16, 16);
        column.addView(illustration, ui.dp(64), ui.dp(64));
        spinner = new ProgressBar(host);
        column.addView(spinner, ui.dp(26), ui.dp(26));
        emptyTitle = ui.label("", 18, ui.ink, true);
        emptyTitle.setGravity(Gravity.CENTER);
        ui.pad(emptyTitle, 0, 18, 0, 7);
        column.addView(emptyTitle, -1, -2);
        emptyHint = ui.label("", 14, ui.muted, false);
        emptyHint.setGravity(Gravity.CENTER);
        emptyHint.setLineSpacing(ui.dp(2), 1);
        column.addView(emptyHint, -1, -2);
        emptyAction = page.button("", this::emptyClick);
        emptyAction.setMinWidth(ui.dp(146));
        var space = new LinearLayout.LayoutParams(-2, -2);
        space.topMargin = ui.dp(20);
        column.addView(emptyAction, space);
        scroll.addView(column, -1, -2);
        return scroll;
    }

    private void emptyClick() {
        hideKeyboard();
        if (!category.isEmpty() || search.length() > 0) {
            category = "";
            if (search.length() > 0) search.setText("");
            else filter();
        } else if (!browse && !partial) switchTab(true);
        else load(true);
    }

    private void showEmpty(boolean searching) {
        boolean busy = loading || changing;
        spinner.setVisibility(busy ? View.VISIBLE : View.GONE);
        illustration.setVisibility(busy ? View.GONE : View.VISIBLE);
        emptyAction.setVisibility(busy ? View.GONE : View.VISIBLE);
        emptyHint.setVisibility(busy ? View.GONE : View.VISIBLE);
        if (busy) {
            emptyTitle.setText(changing ? "正在更新插件…" : "正在读取插件…");
            return;
        }
        int icon = searching ? R.drawable.ic_chat_search : partial ? R.drawable.ic_chat_web
                : browse ? R.drawable.ic_chat_empty : R.drawable.ic_chat_plugin;
        illustration.setImageResource(icon);
        emptyTitle.setText(searching ? "没找到匹配的插件" : partial ? "插件加载失败"
                : browse ? "暂无可用插件" : "还没有安装插件");
        emptyHint.setText(searching ? "可以换个关键词，或清除筛选条件。"
                : partial ? "请检查网络和账号后重试。"
                : browse ? "当前账号或工作区没有可用的插件源。" : "到插件市场发现能在对话中使用的工具和技能。");
        emptyAction.setText(searching ? "清除筛选" : partial || browse ? "重新加载" : "浏览插件市场");
    }

    private void filter() {
        String term = search.getText().toString().strip().toLowerCase(Locale.ROOT);
        visible.clear();
        for (var entry : entries) {
            if ((browse || entry.installed()) && (category.isEmpty() || category.equals(categoryName(entry)))
                    && entry.matches(term)) visible.add(entry);
        }
        categoryButton.setVisibility(categories.size() < 2 ? View.GONE : View.VISIBLE);
        categoryButton.setText(category.isEmpty() ? "全部分类" : category);
        categoryButton.setTextColor(category.isEmpty() ? ui.ink : ui.accent);
        String message = changing ? "正在更新插件…" : visible.isEmpty() ? "" : visible.size() + " 个插件";
        if (partial && !visible.isEmpty()) message += "  ·  部分插件源加载失败";
        status.setText(message);
        status.setTextColor(partial ? ui.danger : ui.muted);
        if (visible.isEmpty()) showEmpty(!category.isEmpty() || !term.isEmpty());
        rows.notifyDataSetChanged();
        list.setSelection(0);
    }

    private static final int[] LIGHT_BG = {0xffe4ebff, 0xffd9f1e9, 0xffeee6ff, 0xfffce8d8, 0xfff9e1e9};
    private static final int[] DARK_BG = {0xff263657, 0xff1e413c, 0xff3b2d54, 0xff4a3428, 0xff4a2a38};
    private static final int[] LIGHT_INK = {0xff244eb4, 0xff126857, 0xff6741ac, 0xff924516, 0xff9e3b61};
    private static final int[] DARK_INK = {0xffabc3ff, 0xff89deca, 0xffceb2ff, 0xffffba8d, 0xffffafce};

    private void monogram(TextView badge, Entry plugin, boolean large) {
        int tint = Math.floorMod(plugin.id().hashCode(), LIGHT_BG.length);
        int first = plugin.title().codePointAt(0);
        String letter = Character.isLetterOrDigit(first)
                ? new String(Character.toChars(Character.toUpperCase(first))) : "✦";
        badge.setText(letter);
        badge.setTextColor((ui.dark ? DARK_INK : LIGHT_INK)[tint]);
        badge.setBackground(ui.shape((ui.dark ? DARK_BG : LIGHT_BG)[tint], large ? 18 : 13, 0));
        badge.setGravity(Gravity.CENTER);
        badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    private void badge(TextView view, Entry plugin) {
        boolean enabled = plugin.installed() && plugin.enabled() && plugin.restriction().isEmpty();
        int color = enabled ? (ui.dark ? 0xff8edeca : 0xff146955)
                : !plugin.installed() && plugin.restriction().isEmpty() ? ui.accent : ui.muted;
        int back = enabled ? (ui.dark ? 0xff1b4037 : 0xffdff2e9)
                : color == ui.accent ? ui.tint : ui.line;
        view.setText(plugin.status());
        view.setTextColor(color);
        view.setBackground(ui.shape(back, 9, 0));
        ui.pad(view, 8, 4, 8, 4);
        view.setGravity(Gravity.CENTER);
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return visible.size(); }
        @Override public Entry getItem(int i) { return visible.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View row, ViewGroup parent) {
            if (row == null) {
                var root = ui.row();
                ui.pad(root, 13, 14, 9, 14);
                root.setMinimumHeight(ui.dp(76));
                var icon = ui.numeric("", 19, ui.accent);
                var iconSize = new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40));
                iconSize.setMarginEnd(ui.dp(12));
                root.addView(icon, iconSize);
                root.setBackground(ui.ripple(ui.surface, 16));
                var labels = ui.column();
                var title = ui.label("", 16, ui.ink, true);
                ui.single(title);
                labels.addView(title, -1, -2);
                var description = ui.label("", 13, ui.muted, false);
                description.setMaxLines(2);
                description.setEllipsize(TextUtils.TruncateAt.END);
                ui.pad(description, 0, 3, 0, 0);
                labels.addView(description, -1, -2);
                root.addView(labels, ui.flex());
                var tag = ui.label("", 12, ui.accent, true);
                var badgeSize = new LinearLayout.LayoutParams(-2, -2);
                badgeSize.setMarginStart(ui.dp(7));
                root.addView(tag, badgeSize);
                root.addView(page.chevron(), ui.dp(17), ui.dp(17));
                root.setTag(new TextView[]{title, description, tag, icon});
                row = root;
            }
            var plugin = getItem(i);
            var fields = (TextView[]) row.getTag();
            fields[0].setText(plugin.title());
            fields[1].setText(plugin.brief().isEmpty() ? plugin.marketLabel() : plugin.brief());
            badge(fields[2], plugin);
            monogram(fields[3], plugin, false);
            var config = host.getResources().getConfiguration();
            fields[3].setVisibility(config.screenWidthDp < 350 || config.fontScale > 1.2f ? View.GONE : View.VISIBLE);
            return row;
        }
    }

    private void openDetails(Entry p) {
        if (changing || detail != null) return;
        hideKeyboard();
        var sheet = window();
        detail = sheet;
        var layout = new SettingsLayout(ui);
        layout.title("插件详情", "返回插件列表", sheet::dismiss);
        var content = ui.column();
        layout.scroll(content);
        var head = ui.row();
        ui.pad(head, 3, 12, 3, 9);
        var logo = ui.numeric("", 28, ui.ink);
        monogram(logo, p, true);
        head.addView(logo, ui.dp(60), ui.dp(60));
        var text = ui.column();
        ui.pad(text, 14, 0, 0, 0);
        text.addView(ui.label(p.title(), 21, ui.ink, true), -1, -2);
        var sub = ui.row();
        ui.pad(sub, 0, 5, 0, 0);
        var status = ui.label("", 12, ui.accent, true);
        badge(status, p);
        sub.addView(status);
        if (!p.version().isBlank()) {
            var version = ui.label(p.version(), 13, ui.muted, false);
            ui.pad(version, 9, 0, 0, 0);
            sub.addView(version, ui.flex());
        }
        text.addView(sub, -1, -2);
        head.addView(text, ui.flex());
        content.addView(head, -1, -2);
        var intro = ui.label(p.brief(), 15, ui.ink, false);
        intro.setLineSpacing(ui.dp(3), 1f);
        ui.pad(intro, 4, 6, 4, 3);
        intro.setVisibility(p.brief().isBlank() ? View.GONE : View.VISIBLE);
        content.addView(intro, -1, -2);
        var extra = ui.column();
        content.addView(extra, -1, -2);
        layout.section(content, "插件信息");
        var metadata = ui.card(content, 0);
        fact(metadata, "开发者", p.developer());
        fact(metadata, "分类", p.category());
        fact(metadata, "标识", p.id());
        fact(metadata, "插件源", p.origin() + (p.source().isEmpty() ? "" : " · " + p.source()));
        layout.note(extra, "正在读取插件详情…", false);
        if (!p.restriction().isEmpty()) layout.note(content, p.restriction(), true);
        if (p.managed()) layout.note(content, "此插件由工作区管理。", false);
        var foot = ui.column();
        ui.pad(foot, 16, 6, 16, 12);
        layout.root.addView(foot, -1, -2);
        String action = p.installed() ? "卸载插件" : "安装插件";
        var button = layout.button(action, () -> ask(p));
        if (p.installed()) {
            button.setBackground(ui.ripple(ui.surface, 16));
            button.setTextColor(ui.danger);
        }
        boolean allowed = !p.managed() && (p.installed() || p.restriction().isEmpty());
        if (allowed) foot.addView(button, -1, -2);
        else foot.setVisibility(View.GONE);
        sheet.setOnDismissListener(d -> { if (detail == d) detail = null; });
        layout.show(sheet);
        host.act(s -> s.workspace.global("plugin/read", p.address(), (result, error) -> {
            var data = result == null ? null : result.optJSONObject("plugin");
            host.runOnUiThread(() -> {
                if (detail != sheet || !sheet.isShowing()) return;
                extra.removeAllViews();
                String description = p.description().isBlank() ? str(data, "description") : p.description();
                if (description.isBlank()) description = p.brief();
                if (!description.isBlank()) {
                    intro.setText(limit(description, 2600));
                    intro.setVisibility(View.VISIBLE);
                }
                if (data == null) {
                    layout.note(extra, "未能读取更多详情，当前显示列表信息。", false);
                    return;
                }
                var tools = ui.column();
                group(layout, tools, "技能", data, "skills", "name");
                group(layout, tools, "关联应用", data, "apps", "name");
                group(layout, tools, "MCP 服务", data, "mcpServers", "");
                group(layout, tools, "事件钩子", data, "hooks", "eventName");
                group(layout, tools, "定时任务", data, "scheduledTasks", "name");
                if (tools.getChildCount() > 0) {
                    layout.section(extra, "包含的功能");
                    extra.addView(tools, -1, -2);
                }
                var apps = array(data, "apps");
                if (p.installed()) for (int i = 0; i < apps.length(); i++) {
                    JSONObject app = apps.optJSONObject(i);
                    String url = str(app, "installUrl");
                    if (CodexAccount.allowedUrl(url))
                        layout.row(extra, "连接 " + limit(str(app, "name"), 80), "在浏览器中打开", "", () -> connect(url));
                }
            });
        }));
    }

    private void fact(LinearLayout metadata, String name, String value) {
        if (value.isBlank()) return;
        if (metadata.getChildCount() > 0) ui.divider(metadata, 15);
        var row = ui.row();
        ui.pad(row, 15, 13, 15, 13);
        var label = ui.label(name, 14, ui.muted, false);
        label.setMinWidth(ui.dp(66));
        row.addView(label);
        var detail = ui.label(value, 14, ui.ink, false);
        detail.setGravity(Gravity.END);
        row.addView(detail, ui.flex());
        metadata.addView(row, -1, -2);
    }

    private static void group(SettingsLayout page, LinearLayout root, String title,
                              JSONObject data, String key, String name) {
        String list = PluginCatalog.names(array(data, key), name);
        if (!list.isEmpty()) page.row(root, title, list, "", null);
    }

    private void connect(String url) {
        if (!CodexAccount.allowedUrl(url)) return;
        try {
            host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (RuntimeException unable) { ui.toast("无法打开授权页面，请检查浏览器"); }
    }

    private void ask(Entry plugin) {
        if (dialog == null || detail == null || changing) return;
        if (!state.canSwitchProvider()) {
            ui.toast("请等待当前任务和设置操作结束后再试");
            return;
        }
        String action = plugin.installed() ? "卸载" : "安装";
        String note = plugin.installed() ? "卸载后将无法使用此插件提供的功能。"
                : "插件可能提供工具、读取工作区内容或连接外部应用。请确认你信任这个插件源。";
        confirm = ui.dialog(action + "「" + plugin.title() + "」？")
                .setMessage("插件源：" + plugin.origin() + "\n" + plugin.id() + "\n\n" + note)
                .setNegativeButton("取消", null)
                .setPositiveButton(action, (d, i) -> apply(plugin)).show();
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }

    private void apply(Entry p) {
        if (dialog == null || changing || detail == null) return;
        int current = ++generation;
        detail.dismiss();
        changing = true;
        ui.enable(refresh, false);
        ui.enable(list, false);
        ui.enable(tabs, false);
        ui.enable(search, false);
        filter();
        boolean remove = p.installed();
        String method = remove ? "plugin/uninstall" : "plugin/install";
        JSONObject params = remove ? object("pluginId", p.id()) : p.address();
        host.act(s -> {
            if (!s.state().canSwitchProvider() || s.workspace.hasBackgroundWork()) {
                host.runOnUiThread(() -> completed(current, p, null, "请等待当前任务和设置操作结束后重试。"));
                return;
            }
            s.workspace.global(method, params, (result, error) -> {
                if (error == null) s.settings.refresh();
                host.runOnUiThread(() -> completed(current, p, result, error == null ? ""
                        : (remove ? "卸载" : "安装") + "未确认成功，请刷新列表并检查网络、账号与插件权限。"));
            });
        });
    }

    private void completed(int current, Entry p, JSONObject data, String error) {
        if (dialog == null || current != generation) return;
        changing = false;
        ui.enable(tabs, true);
        ui.enable(search, true);
        ui.enable(list, true);
        if (!error.isEmpty()) {
            confirm = ui.dialog(p.title()).setMessage(error).setPositiveButton("知道了", null).show();
            load(false);
            return;
        }
        String message = p.installed() ? "已卸载 " : "已安装 ";
        var apps = array(data, "appsNeedingAuth");
        if (apps.length() == 0) ui.toast(message + p.title());
        else {
            String labels = PluginCatalog.names(apps, "name");
            var prompt = ui.dialog(message + p.title()).setMessage("以下应用还需要授权：" + labels
                    + "。也可以稍后从插件详情或首次使用时连接。").setNegativeButton("关闭", null);
            String url = str(apps.optJSONObject(0), "installUrl");
            if (CodexAccount.allowedUrl(url)) prompt.setPositiveButton("前往授权", (d, which) -> connect(url));
            confirm = prompt.show();
        }
        switchTab(false);
    }
}
