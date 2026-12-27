package com.ai.codex.nativechat;

import com.ai.codex.nativechat.files.ChatImage;
import com.ai.codex.nativechat.files.ViewerSource;

import android.os.Bundle;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import com.ai.codex.CodexChatFileProvider;
import com.ai.codex.R;
import com.ai.codex.picker.PickerStorage;
import com.ai.codex.picker.PickerTree;
import com.ai.codex.picker.PickerTree.Entry;
import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/** A single level of the active project. Navigation and scroll anchors belong to this workbench. */
final class ProjectBrowser extends LinearLayout {
    private record Anchor(String name, int top) {}
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private final ExecutorService io;
    private final ListView list;
    private final LinearLayout caption;
    private final TextView title, where, status;
    private final ImageButton up, more;
    private final Entries rows = new Entries();
    private final Map<File,Anchor> positions = new HashMap<>();
    private List<Entry> items = List.of();
    private File root, directory, highlighted;
    private String focus = "", savedRoot = "", savedPath = "";
    private Anchor restored;
    private boolean active;
    private int revision;
    private Future<?> loading;

    ProjectBrowser(NativeChatActivity host, ChatStyle ui, ExecutorService io, Runnable sessionFiles) {
        super(host);
        this.host = host;
        this.ui = ui;
        this.io = io;
        setOrientation(VERTICAL);
        var bar = ui.row();
        ui.pad(bar, 4, 0, 4, 0);
        up = ui.icon(R.drawable.ic_chat_back, "返回上级目录", this::back);
        bar.addView(up);
        caption = ui.column();
        title = ui.label("项目目录", 16, ui.ink, true);
        where = ui.label("", 12, ui.muted, false);
        ui.single(title);
        ui.single(where);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        where.setEllipsize(TextUtils.TruncateAt.START);
        caption.addView(title, -1, -2);
        caption.addView(where, -1, -2);
        caption.setGravity(Gravity.CENTER_VERTICAL);
        caption.setOnClickListener(v -> ancestors());
        caption.setBackground(ui.ripple(0, 12));
        bar.addView(caption, new LayoutParams(0, -1, 1));
        var recent = ui.action("会话文件", ui.accent, 0, sessionFiles);
        ui.pad(recent, 9, 0, 9, 0);
        bar.addView(recent);
        bar.addView(ui.icon(R.drawable.ic_chat_refresh, "刷新目录", this::refresh));
        more = ui.icon(R.drawable.ic_chat_more, "目录菜单", this::menu);
        bar.addView(more);
        addView(bar, -1, ui.dp(54));
        ui.divider(this, 0);
        list = new ListView(host);
        list.setDivider(null);
        list.setSelector(ui.ripple(0, 12));
        list.setClipToPadding(false);
        ui.pad(list, 5, 2, 5, 6);
        list.setAdapter(rows);
        list.setOnItemClickListener((p, v, i, id) -> {
            if (i >= 0 && i < items.size()) open(items.get(i), v);
        });
        list.setOnItemLongClickListener((p, v, i, id) -> {
            if (i < 0 || i >= items.size()) return false;
            File file = items.get(i).file();
            ui.dialog(file.getName()).setMessage(file.getPath())
                    .setPositiveButton("复制路径", (d, b) -> ui.copy(file.getPath()))
                    .setNegativeButton("关闭", null).show();
            return true;
        });
        status = ui.label("正在获取项目目录…", 14, ui.muted, false);
        status.setGravity(Gravity.CENTER);
        ui.pad(status, 20, 6, 20, 6);
        list.setEmptyView(status);
        addView(list, new LayoutParams(-1, 0, 1));
        addView(status, new LayoutParams(-1, 0, 1));
        heading();
    }

    void project(String path) {
        positions.clear();
        root = path.isBlank() ? null : new File(path);
        File start = root;
        if (root != null && path.equals(savedRoot) && !savedPath.isEmpty()) {
            var folder = new File(savedPath);
            if (inside(folder)) {
                start = folder;
                if (restored != null) positions.put(folder, restored);
            }
        }
        savedRoot = savedPath = "";
        restored = null;
        directory = null;
        navigate(start, "");
    }

    private boolean inside(File dir) {
        return root != null && dir != null && dir.toPath().normalize().startsWith(root.toPath())
                && CodexChatFileProvider.visible(dir.getPath());
    }

    boolean locate(String path) {
        var file = new File(path);
        if (!inside(file.getParentFile())) return false;
        navigate(file.getParentFile(), file.getName());
        return true;
    }

    private void open(Entry entry, View view) {
        String path = entry.file().getPath();
        if (entry.folder()) navigate(entry.file(), "");
        else if (ViewerSource.supports(path)) host.openSource(path, List.of());
        else {
            ChatImage image = ChatImage.attachment(path);
            if (image != null) ChatImageStrip.open(ui, List.of(image), 0);
            else ChatFileCards.external(ui, view, path);
        }
    }

    private void heading() {
        boolean nested = directory != null && !directory.equals(root);
        up.setVisibility(nested ? VISIBLE : GONE);
        ui.pad(caption, nested ? 0 : 12, 0, 4, 0);
        title.setText(directory == null ? "项目目录" : directory.getName());
        String label = nested ? root.getName() + "/" + root.toPath().relativize(directory.toPath()) : "项目目录";
        where.setText(items.isEmpty() ? label : label + "  ·  " + items.size() + " 项");
    }

    private void ancestors() {
        if (directory == null) return;
        if (directory.equals(root)) { menu(); return; }
        List<File> dirs = new java.util.ArrayList<>();
        for (File f = directory; f != null; f = f.getParentFile()) {
            dirs.add(0, f);
            if (f.equals(root)) break;
        }
        var labels = new String[dirs.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = dirs.get(i).getName();
        var owner = root;
        ui.dialog("项目目录").setSingleChoiceItems(labels, labels.length - 1, (d, i) -> {
            d.dismiss();
            if (owner.equals(root)) navigate(dirs.get(i), "");
        }).show();
    }

    private void menu() {
        var popup = new PopupMenu(host, more);
        var menu = popup.getMenu();
        if (directory != null && !directory.equals(root))
            menu.add("回到项目根目录").setOnMenuItemClickListener(i -> { navigate(root, ""); return true; });
        if (directory != null)
            menu.add("复制目录路径").setOnMenuItemClickListener(i -> { ui.copy(directory.getPath()); return true; });
        menu.add("从其他位置打开").setOnMenuItemClickListener(i -> { host.pickSource(); return true; });
        popup.show();
    }

    boolean back() {
        if (directory == null || directory.equals(root)) return false;
        navigate(directory.getParentFile(), "");
        return true;
    }

    void active(boolean shown) {
        if (shown == active) return;
        active = shown;
        if (shown) refresh();
        else { remember(); cancel(); }
    }

    private void remember() {
        int index = list.getFirstVisiblePosition();
        if (directory != null && index >= 0 && index < items.size() && list.getChildCount() > 0)
            positions.put(directory, new Anchor(items.get(index).file().getName(),
                    list.getChildAt(0).getTop() - list.getPaddingTop()));
    }

    private void navigate(File target, String name) {
        remember();
        cancel();
        directory = target;
        focus = name;
        highlighted = name.isEmpty() ? null : new File(target, name);
        items = List.of();
        rows.notifyDataSetChanged();
        heading();
        status.setText(directory == null ? "正在获取项目目录…" : "正在读取目录…");
        if (active) refresh();
    }

    private void cancel() {
        revision++;
        if (loading != null) loading.cancel(true);
        loading = null;
    }

    void refresh() {
        if (!active || directory == null) return;
        cancel();
        int ticket = revision;
        File target = directory, base = root;
        var context = host.getApplicationContext();
        if (items.isEmpty()) status.setText("正在读取目录…");
        loading = io.submit(() -> {
            try {
                var paths = PickerStorage.paths(context, true);
                File project = paths.directory(base.getPath());
                if (!target.toPath().normalize().startsWith(project.toPath())
                        || !CodexChatFileProvider.visible(target.getPath())) throw new IOException();
                var found = PickerTree.children(paths, target, f -> CodexChatFileProvider.visible(f.getPath()));
                host.runOnUiThread(() -> display(ticket, found, found.isEmpty() ? "此目录没有可显示的文件" : ""));
            } catch (IOException | RuntimeException unavailable) {
                host.runOnUiThread(() -> display(ticket, List.of(), "目录已移动或无法访问，请检查存储授权后刷新"));
            }
        });
    }

    private void display(int ticket, List<Entry> files, String message) {
        if (ticket != revision || !active) return;
        loading = null;
        remember();
        Anchor anchor = positions.get(directory);
        String target = focus.isEmpty() && anchor != null ? anchor.name() : focus;
        int offset = focus.isEmpty() && anchor != null ? anchor.top() : 0;
        items = files;
        status.setText(message);
        rows.notifyDataSetChanged();
        heading();
        int at = 0;
        if (!target.isEmpty()) {
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i).file().getName().equals(target)) { at = i; break; }
            }
        }
        if (!items.isEmpty()) list.setSelectionFromTop(at, offset);
        focus = "";
    }

    void save(Bundle out) {
        if (root == null || directory == null) return;
        if (active) remember();
        out.putString("browser-project", root.getPath());
        out.putString("browser-dir", directory.getPath());
        Anchor pos = positions.get(directory);
        if (pos != null) {
            out.putString("browser-name", pos.name());
            out.putInt("browser-offset", pos.top());
        }
    }

    void restore(Bundle in) {
        savedRoot = in.getString("browser-project", "");
        savedPath = in.getString("browser-dir", "");
        if (in.containsKey("browser-name"))
            restored = new Anchor(in.getString("browser-name", ""), in.getInt("browser-offset"));
    }

    private final class Entries extends BaseAdapter {
        public int getCount() { return items.size(); }
        public Entry getItem(int pos) { return items.get(pos); }
        public long getItemId(int pos) { return pos; }
        public View getView(int pos, View old, ViewGroup parent) {
            var cell = old instanceof Cell recycled ? recycled : new Cell();
            cell.bind(getItem(pos));
            return cell;
        }
    }

    private final class Cell extends LinearLayout {
        private final TextView name = ui.label("", 15, ui.ink, false);
        private final TextView size = ui.label("", 12, ui.muted, false);
        private final ImageView icon = new ImageView(host);
        private final ImageView arrow = ui.glyph(R.drawable.ic_chat_chevron, ui.muted);

        Cell() {
            super(host);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(ui.dp(49));
            ui.pad(this, 10, 6, 10, 6);
            addView(icon, ui.dp(23), ui.dp(23));
            ui.single(name);
            name.setTextDirection(TEXT_DIRECTION_LTR);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            ui.pad(name, 12, 0, 10, 0);
            addView(name, ui.flex());
            arrow.setRotation(-90);
            addView(arrow, ui.dp(18), ui.dp(18));
            addView(size);
        }

        void bind(Entry item) {
            String label = item.file().getName();
            boolean dir = item.folder();
            boolean selected = item.file().equals(highlighted);
            setBackground(selected ? ui.shape(ui.tint, 12, 0) : null);
            name.setText(label);
            name.setTextColor(selected ? ui.accent : ui.ink);
            icon.setImageResource(dir ? R.drawable.ic_chat_folder :
                    ViewerSource.supports(label) ? R.drawable.ic_source_file : R.drawable.ic_chat_clip);
            icon.setColorFilter(dir ? ui.accent : ui.muted);
            size.setVisibility(dir ? GONE : VISIBLE);
            arrow.setVisibility(dir ? VISIBLE : GONE);
            if (!dir) size.setText(Formatter.formatShortFileSize(host, item.bytes()));
            setContentDescription((dir ? "文件夹 " : "文件 ") + label + "，长按查看路径");
        }
    }
}
