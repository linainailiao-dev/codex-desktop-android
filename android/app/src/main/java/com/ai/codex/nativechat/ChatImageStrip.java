package com.ai.codex.nativechat;

import com.ai.codex.nativechat.files.ChatImage;
import com.ai.codex.nativechat.files.ViewedImages;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.ai.codex.CodexChatFileProvider;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** A bounded gallery. Only visible cells decode thumbnails, one at a time. */
final class ChatImageStrip extends LinearLayout {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ThreadPoolExecutor LOADER = new ThreadPoolExecutor(0, 1, 20, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), task -> new Thread(task, "codex-image-preview"));
    private final ChatStyle ui;
    private List<ChatImage> shown = List.of();

    static void capture(Context app, ChatImage image) {
        LOADER.execute(() -> ViewedImages.capture(app, image));
    }

    ChatImageStrip(ChatStyle ui) {
        super(ui.activity);
        this.ui = ui;
        setOrientation(VERTICAL);
        setVisibility(GONE);
    }

    void bind(List<ChatImage> images) {
        if (shown.equals(images)) return;
        shown = List.copyOf(images);
        removeAllViews();
        setVisibility(shown.isEmpty() ? GONE : VISIBLE);
        // Four thumbnails at most. The viewer can navigate the whole group.
        int count = Math.min(4, shown.size());
        int columns = count == 1 ? 1 : 2;
        int height = ui.dp(count == 1 ? 240 : 154);
        for (int i = 0; i < count; i += columns) {
            LinearLayout row = ui.row();
            LayoutParams line = new LayoutParams(-1, height);
            if (i != 0) line.topMargin = ui.dp(6);
            addView(row, line);
            for (int j = i; j < Math.min(count, i + columns); j++) {
                int index = j;
                Tile tile = new Tile(ui, count == 1 ? 1024 : 576);
                tile.display(shown.get(index));
                tile.setContentDescription(shown.get(index).label() + "，第 " + (j + 1) + " 张，共 "
                        + shown.size() + " 张，点按查看大图");
                tile.setOnClickListener(v -> open(ui, shown, index));
                ChatImage image = shown.get(index);
                if (image.viewed()) {
                    tile.setOnLongClickListener(v -> {
                        var menu = new android.widget.PopupMenu(ui.activity, v);
                        menu.getMenu().add("查看大图").setOnMenuItemClickListener(item -> { open(ui, shown, index); return true; });
                        menu.getMenu().add("复制文件名").setOnMenuItemClickListener(item -> { ui.copy(image.label()); return true; });
                        menu.getMenu().add("复制路径").setOnMenuItemClickListener(item -> { ui.copy(image.source()); return true; });
                        menu.show();
                        return true;
                    });
                    if (count > 1) {
                        TextView filename = ui.label(image.label(), 11, 0xffffffff, false);
                        ui.single(filename);
                        filename.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                        filename.setBackgroundColor(0xa6000000);
                        ui.pad(filename, 9, 4, 9, 4);
                        tile.addView(filename, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
                    }
                }
                if (j == 3 && shown.size() > 4) {
                    TextView more = ui.label("+" + (shown.size() - 4), 21, 0xffffffff, true);
                    more.setBackgroundColor(0x7c000000);
                    more.setGravity(Gravity.CENTER);
                    tile.addView(more, -1, -1);
                }
                LayoutParams cell = new LayoutParams(0, -1, 1);
                if (j != i) cell.setMarginStart(ui.dp(6));
                row.addView(tile, cell);
            }
        }
    }

    static View thumbnail(ChatStyle ui, ChatImage image) {
        Tile tile = new Tile(ui, 160, true);
        tile.display(image);
        return tile;
    }

    static void open(ChatStyle ui, List<ChatImage> images, int index) {
        if (index < 0 || index >= images.size() || ui.activity.isFinishing() || ui.activity.isDestroyed()) return;
        Tile preview = new Tile(ui, 2560);
        preview.enableZoom();
        LinearLayout body = ui.column();
        ui.pad(body, 12, 10, 12, 0);
        body.addView(preview, -1, Math.round(ui.activity.getResources().getDisplayMetrics().heightPixels * .65f));
        var builder = ui.dialog(images.get(index).label()).setView(body).setNegativeButton("关闭", null);
        if (images.size() > 1) builder.setNeutralButton("上一张", null).setPositiveButton("下一张", null);
        AlertDialog dialog = builder.show();
        if (images.size() == 1) { preview.display(images.get(index)); return; }
        var prev = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        var next = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        class Pages {
            int position;
            void show(int i) {
                if (i < 0 || i >= images.size()) return;
                position = i;
                prev.setEnabled(i > 0);
                next.setEnabled(i < images.size() - 1);
                dialog.setTitle((i + 1) + " / " + images.size() + "   " + images.get(i).label());
                preview.display(images.get(i));
            }
        }
        Pages pages = new Pages();
        prev.setOnClickListener(v -> pages.show(pages.position - 1));
        next.setOnClickListener(v -> pages.show(pages.position + 1));
        pages.show(index);
    }

    private static final class Tile extends FrameLayout {
        private final ImageView picture;
        private final TextView status;
        private final int edge;
        private final boolean thumbnail;
        private ChatImage image;
        private Runnable pending;
        private int generation;

        Tile(ChatStyle ui, int edge) {
            this(ui, edge, false);
        }

        Tile(ChatStyle ui, int edge, boolean thumbnail) {
            super(ui.activity);
            this.edge = edge;
            this.thumbnail = thumbnail;
            setBackground(ui.shape(ui.surface, thumbnail ? 9 : 14, ui.line));
            setClipToOutline(true);
            picture = new ImageView(ui.activity);
            picture.setScaleType(thumbnail ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
            addView(picture, -1, -1);
            status = ui.label("", thumbnail ? 11 : 13, ui.muted, false);
            status.setGravity(Gravity.CENTER);
            addView(status, -1, -1);
        }

        void enableZoom() {
            // Listen on the fixed frame so zooming the image doesn't transform touch coordinates.
            var scale = new ScaleGestureDetector(getContext(), new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(ScaleGestureDetector detector) {
                    zoom(picture.getScaleX() * detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                    return true;
                }
            });
            scale.setQuickScaleEnabled(false);
            var touch = new GestureDetector(getContext(), new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDown(MotionEvent e) { return true; }
                @Override public boolean onDoubleTap(MotionEvent e) {
                    zoom(picture.getScaleX() > 1f ? 1f : 2.5f, e.getX(), e.getY());
                    return true;
                }
                @Override public boolean onScroll(MotionEvent start, MotionEvent now, float dx, float dy) {
                    if (!scale.isInProgress() && now.getPointerCount() == 1)
                        pan(picture.getTranslationX() - dx, picture.getTranslationY() - dy);
                    return true;
                }
            });
            setOnTouchListener((v, event) -> {
                scale.onTouchEvent(event);
                touch.onTouchEvent(event);
                return true;
            });
        }

        private void zoom(float scale, float x, float y) {
            if (picture.getDrawable() == null) return;
            scale = Math.max(1f, Math.min(6f, scale));
            float ratio = scale / picture.getScaleX();
            picture.setScaleX(scale);
            picture.setScaleY(scale);
            pan(picture.getTranslationX() * ratio + (x - getWidth() / 2f) * (1f - ratio),
                    picture.getTranslationY() * ratio + (y - getHeight() / 2f) * (1f - ratio));
        }

        private void pan(float x, float y) {
            var drawable = picture.getDrawable();
            if (drawable == null) return;
            float w = drawable.getIntrinsicWidth(), h = drawable.getIntrinsicHeight();
            float factor = Math.min(getWidth() / w, getHeight() / h) * picture.getScaleX();
            float dx = Math.max(0, (w * factor - getWidth()) / 2f);
            float dy = Math.max(0, (h * factor - getHeight()) / 2f);
            picture.setTranslationX(Math.max(-dx, Math.min(dx, x)));
            picture.setTranslationY(Math.max(-dy, Math.min(dy, y)));
        }

        void display(ChatImage value) {
            reset();
            image = value;
            if (isAttachedToWindow()) load();
        }

        private void load() {
            if (image == null || pending != null) return;
            int token = generation;
            Context app = getContext().getApplicationContext();
            ChatImage requested = image;
            pending = () -> {
                Bitmap result = decode(app, requested, edge);
                MAIN.post(() -> {
                    if (token != generation) return;
                    pending = null;
                    if (result == null) {
                        status.setText(thumbnail ? "图片" : requested.attachment() ? "无法预览图片，长按附件可用其他应用打开"
                                : requested.viewed() ? "预览已失效或无权访问\n" + requested.label() : "图片不可用");
                    } else {
                        picture.setImageBitmap(result);
                        status.setVisibility(GONE);
                    }
                });
            };
            LOADER.execute(pending);
        }

        private void reset() {
            generation++;
            if (pending != null) LOADER.remove(pending);
            pending = null;
            picture.setImageDrawable(null);
            picture.setScaleX(1f);
            picture.setScaleY(1f);
            picture.setTranslationX(0);
            picture.setTranslationY(0);
            status.setText(thumbnail ? "图片" : "载入图片…");
            status.setVisibility(VISIBLE);
        }

        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); load(); }
        @Override protected void onDetachedFromWindow() { reset(); super.onDetachedFromWindow(); }
    }

    private static Bitmap decode(Context app, ChatImage image, int edge) {
        String data = image.source();
        try {
            ImageDecoder.Source source;
            if (image.attachment()) {
                // Reuse the provider's path checks and no-follow open. Never grant access to an external app here.
                source = ImageDecoder.createSource(() -> {
                    Uri uri = CodexChatFileProvider.prepare(app, image.source());
                    var input = app.getContentResolver().openAssetFileDescriptor(uri, "r");
                    if (input == null) throw new IOException("Attachment unavailable");
                    long bytes = input.getLength();
                    if (bytes > 0 && bytes <= 32L * 1024 * 1024) return input;
                    input.close();
                    throw new IOException("Invalid attachment size");
                });
            } else if (data.length() <= 4096 && (data.startsWith("/") && !data.startsWith("/9j/")
                    || data.startsWith("file:/") || data.startsWith("sandbox:/"))) {
                Uri uri = Uri.parse(data);
                if (uri.getAuthority() != null && !uri.getAuthority().isEmpty()) return null;
                File file = ViewedImages.resolve(app, image, data.startsWith("/") ? data : uri.getPath());
                source = ImageDecoder.createSource(file);
            } else {
                if (data.isEmpty() || data.length() > 12 * 1024 * 1024) return null;
                if (data.startsWith("data:image/")) {
                    int comma = data.indexOf(',');
                    if (comma < 0 || comma > 100 || !data.substring(0, comma).endsWith(";base64")) return null;
                    data = data.substring(comma + 1);
                } else if (data.indexOf(':') >= 0) return null;
                source = ImageDecoder.createSource(ByteBuffer.wrap(Base64.decode(data, Base64.DEFAULT)));
            }
            return ImageDecoder.decodeBitmap(source, (decoder, info, src) -> {
                int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                if (w < 1 || h < 1 || w > 32768 || h > 32768 || (long) w * h > 96_000_000L)
                    throw new IllegalArgumentException("Invalid image dimensions");
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                float scale = edge / (float) Math.max(w, h);
                if (scale < 1) decoder.setTargetSize(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)));
            });
        } catch (IOException | RuntimeException | OutOfMemoryError ignored) {
            // A moved image, revoked access or invalid model payload must not disrupt text chat.
            return null;
        }
    }
}
