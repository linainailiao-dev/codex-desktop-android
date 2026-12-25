package com.ai.codex.nativechat;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import com.ai.codex.CodexChatFileProvider;
import com.ai.codex.R;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** File names come from the target, never from an assistant-provided link label. */
final class ChatFileCards extends LinearLayout {
    private final ChatStyle ui;
    private final Consumer<String> remove;
    private List<String> paths = List.of();

    ChatFileCards(ChatStyle ui, Consumer<String> remove) {
        super(ui.activity);
        this.ui = ui;
        this.remove = remove;
        setOrientation(remove == null ? VERTICAL : HORIZONTAL);
        setVisibility(GONE);
    }

    void bind(List<String> next) {
        if (paths.equals(next)) return;
        paths = List.copyOf(next);
        removeAllViews();
        setVisibility(paths.isEmpty() ? GONE : VISIBLE);
        var images = new ArrayList<ChatImage>();
        for (String path : paths) {
            ChatImage image = ChatImage.attachment(path);
            if (image != null) images.add(image);
            var params = new LayoutParams(remove == null ? -1 : ui.dp(247), -2);
            if (remove == null) params.topMargin = ui.dp(6);
            else params.setMarginEnd(ui.dp(6));
            addView(card(path, image, images), params);
        }
    }

    private View card(String path, ChatImage image, List<ChatImage> images) {
        var file = new File(path);
        String name = file.getName();
        String ext = name.lastIndexOf('.') > 0 ? name.substring(name.lastIndexOf('.') + 1).toUpperCase(Locale.ROOT) : "";
        String kind = ext.isEmpty() || ext.length() > 10 ? "文件" : ext;
        var row = ui.row();
        row.setBackground(ui.ripple(remove == null ? ui.surface : ui.paper, 15));
        row.setMinimumHeight(ui.dp(56));
        ui.pad(row, 10, 6, 5, 6);
        if (image != null) {
            row.addView(ChatImageStrip.thumbnail(ui, image), ui.dp(42), ui.dp(42));
        } else {
            var icon = new ImageView(ui.activity);
            icon.setBackground(ui.shape(ui.tint, 11, 0));
            icon.setImageResource(R.drawable.ic_chat_clip);
            icon.setColorFilter(ui.accent);
            ui.pad(icon, 8, 8, 8, 8);
            row.addView(icon, ui.dp(36), ui.dp(36));
        }
        var labels = ui.column();
        ui.pad(labels, 10, 1, 5, 1);
        var title = ui.label(name, 14, ui.ink, true);
        ui.single(title);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        title.setTextDirection(View.TEXT_DIRECTION_LTR);
        labels.addView(title, -1, -2);
        String folder = file.getParentFile() == null ? "" : file.getParentFile().getName();
        var info = ui.label(kind + (folder.isEmpty() ? "" : "  ·  " + folder), 12, ui.muted, false);
        ui.single(info);
        labels.addView(info, -1, -2);
        row.addView(labels, ui.flex());
        row.setFocusable(true);
        row.setContentDescription((image == null ? "打开附件 " : "查看大图 ") + name + "，" + kind + "，长按查看路径");
        int index = images.size() - 1;
        row.setOnClickListener(v -> {
            if (image != null) ChatImageStrip.open(ui, images, index);
            else open(v, path);
        });
        row.setOnLongClickListener(v -> {
            var dialog = ui.dialog(name).setMessage(path).setPositiveButton("复制路径", (d, i) -> ui.copy(path))
                    .setNegativeButton("关闭", null);
            if (image != null) dialog.setNeutralButton("用其他应用打开", (d, i) -> {
                d.dismiss();
                v.post(() -> { if (v.isAttachedToWindow()) open(v, path); });
            });
            dialog.show();
            return true;
        });
        if (remove != null) row.addView(ui.icon(R.drawable.ic_chat_close, "移除附件 " + name, () -> remove.accept(path)),
                ui.dp(42), ui.dp(44));
        else {
            var arrow = new ImageView(ui.activity);
            arrow.setImageResource(R.drawable.ic_chat_chevron);
            arrow.setRotation(-90);
            arrow.setColorFilter(ui.muted);
            row.addView(arrow, ui.dp(24), ui.dp(19));
        }
        return row;
    }

    private void open(View card, String path) {
        if (!card.isEnabled()) return;
        card.setEnabled(false);
        CompletableFuture.supplyAsync(() -> {
            try { return CodexChatFileProvider.prepare(ui.activity.getApplicationContext(), path); }
            catch (Exception unavailable) { return (Uri) null; }
        }).whenCompleteAsync((uri, error) -> {
            card.setEnabled(true);
            if (ui.activity.isFinishing() || ui.activity.isDestroyed() || card.getParent() != this
                    || !card.isAttachedToWindow() || !ui.activity.hasWindowFocus()) return;
            if (uri == null) {
                ui.toast("附件已移动、无权读取或不允许用外部应用打开。长按可查看路径");
                return;
            }
            var view = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, CodexChatFileProvider.mime(new File(path).getName()))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            view.setClipData(ClipData.newRawUri("附件", uri));
            try { ui.activity.startActivity(view); }
            catch (ActivityNotFoundException missing) { ui.toast("没有可打开这种文件的应用，长按附件可复制路径"); }
            catch (RuntimeException denied) { ui.toast("系统未允许打开附件，请检查应用权限"); }
        }, ui.activity.getMainExecutor());
    }
}
