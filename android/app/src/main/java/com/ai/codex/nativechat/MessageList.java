package com.ai.codex.nativechat;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.AlertDialog;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.widget.ImageView;
import com.ai.codex.R;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Recycle visible rows. Append plain streaming text and format only the final message. */
final class MessageList extends ListView {
    private final ChatStyle ui;
    private final Messages adapter = new Messages();
    private List<Timeline.Row> data = List.of();
    private List<Timeline.Row> source = List.of();
    private Map<String, CommandSummary> groups = Map.of();
    private final Map<String, String> commandParents = new HashMap<>();
    private final ChatTextActions actions;
    private final Paint branch = new Paint();
    private String motionKey = "";
    private float reveal = 1f;
    private ValueAnimator motion;
    private final Set<String> expanded = new HashSet<>();
    private boolean alignEnd, touching, readingCommands;
    private int gesture;

    MessageList(ChatStyle ui, java.util.function.Consumer<String> quote) {
        super(ui.activity);
        this.ui = ui;
        actions = new ChatTextActions(ui, quote);
        branch.setColor(ui.line);
        branch.setStrokeWidth(Math.max(1, ui.dp(1)));
        setItemsCanFocus(true);
        setDivider(null);
        setSelector(new ColorDrawable(0));
        setClipToPadding(false);
        ui.pad(this, 16, 6, 16, 16);
        setAdapter(adapter);
    }

    private List<Timeline.Row> project(List<Timeline.Row> rows) {
        commandParents.clear();
        var visible = new ArrayList<Timeline.Row>();
        var updated = new HashMap<String, CommandSummary>();
        for (int i = 0; i < rows.size();) {
            Timeline.Row first = rows.get(i);
            if (!CommandSummary.isCommand(first)) {
                visible.add(first);
                i++;
                continue;
            }
            int start = i++;
            while (i < rows.size() && CommandSummary.isCommand(rows.get(i))
                    && CommandSummary.sameTurn(first, rows.get(i))) i++;
            var commands = rows.subList(start, i);
            String key = CommandSummary.cardKey(first);
            var group = groups.get(key);
            if (group == null || !group.commands.equals(commands)) group = new CommandSummary(commands, group);
            updated.put(key, group);
            visible.add(group.card);
            if (expanded.contains(key)) {
                for (Timeline.Row command : commands) {
                    commandParents.put(command.key(), key);
                    visible.add(command);
                }
            }
        }
        groups = updated;
        return visible;
    }

    void update(List<Timeline.Row> rows, boolean reset) {
        if (rows == source && !reset) return;
        source = rows;
        if (reset) {
            actions.clear();
            cancelMotion();
            expanded.clear();
            readingCommands = false;
        }
        List<Timeline.Row> next = project(rows);
        int first = getFirstVisiblePosition();
        int delta = next.size() - data.size();
        // A fast page can arrive within one frame, without a loading state ever being drawn.
        boolean earlier = !reset && delta > 0 && !data.isEmpty()
                && next.get(delta).key().equals(data.get(0).key());
        int y = getChildCount() == 0 ? 0 : getChildAt(0).getTop() - getPaddingTop();
        boolean pin = reset || data.isEmpty() || (!earlier && !touching && !readingCommands && !actions.selecting() && motion == null && (alignEnd || !canScrollVertically(1)));
        boolean contentOnly = !reset && delta == 0;
        data = next;
        alignEnd = pin;
        if (contentOnly) {
            for (int i = 0; i < getChildCount() && i + first < data.size(); i++)
                ((Cell) getChildAt(i)).bind(data.get(i + first));
        } else adapter.notifyDataSetChanged();
        if (earlier && delta > 0) setSelectionFromTop(first + delta, y);
        else if (pin && !contentOnly) latest();
    }

    private void cancelMotion() {
        if (motion == null) return;
        motion.removeAllListeners();
        motion.cancel();
        motion = null;
        motionKey = "";
        reveal = 1f;
    }

    private void redrawMotion() {
        for (int i = 0; i < getChildCount(); i++) {
            Cell child = (Cell) getChildAt(i);
            if (child.bound != null && (motionKey.equals(child.bound.key()) || motionKey.equals(child.parentKey)))
                child.forceLayout();
        }
        requestLayout();
    }

    private void toggle(Cell cell) {
        if (motion != null) motion.end();
        int position = getPositionForView(cell);
        if (position < 0 || position >= data.size() || cell.bound == null) return;
        String key = cell.bound.key();
        if (!key.equals(data.get(position).key())) return;
        boolean opening = !expanded.contains(key);
        int available = getHeight() - getPaddingTop() - getPaddingBottom();
        int top = Math.max(0, cell.getTop() - getPaddingTop());
        if (opening) top = Math.min(top, Math.max(0, available - ui.dp(groups.containsKey(key) ? 135 : 215)));
        alignEnd = false;
        readingCommands = opening || !groups.containsKey(key);
        gesture++;
        motionKey = key;
        reveal = opening ? 0f : 1f;
        if (opening) {
            expanded.add(key);
            data = project(source);
            adapter.notifyDataSetChanged();
            setSelectionFromTop(position, top);
        }
        motion = ValueAnimator.ofFloat(reveal, opening ? 1f : 0f);
        motion.setDuration(opening ? 200 : 150);
        motion.setInterpolator(new android.view.animation.DecelerateInterpolator());
        motion.addUpdateListener(a -> {
            reveal = (float) a.getAnimatedValue();
            redrawMotion();
        });
        motion.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animator) {
                if (!opening) {
                    expanded.remove(key);
                    data = project(source);
                    adapter.notifyDataSetChanged();
                }
                redrawMotion();
                motion = null;
                motionKey = "";
                reveal = 1f;
            }
        });
        motion.start();
    }

    @Override protected void onDetachedFromWindow() {
        if (motion != null) motion.end();
        actions.clear();
        super.onDetachedFromWindow();
    }

    void latest() {
        if (data.isEmpty()) return;
        readingCommands = false;
        alignEnd = true;
        setSelection(data.size() - 1);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                touching = true;
                alignEnd = false;
                gesture++;
            }
            case MotionEvent.ACTION_MOVE -> readingCommands = false;
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touching = false;
        }
        return super.dispatchTouchEvent(event);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (!alignEnd) return;
        alignEnd = false;
        if (getChildCount() == 0 || getLastVisiblePosition() != data.size() - 1) return;
        View last = getChildAt(getChildCount() - 1);
        int overflow = last.getBottom() - (getHeight() - getPaddingBottom());
        if (overflow <= 0) return;
        int available = getHeight() - getPaddingTop() - getPaddingBottom();
        if (overflow < available) scrollListBy(overflow);
        else {
            // setSelection alone positions a tall final answer at its first line.
            int offset = available - last.getHeight();
            int position = data.size() - 1;
            int current = gesture;
            post(() -> {
                if (current == gesture && position == data.size() - 1 && getLastVisiblePosition() == position)
                    setSelectionFromTop(position, offset);
            });
        }
    }

    private final class Messages extends BaseAdapter {
        @Override public int getCount() { return data.size(); }
        @Override public Timeline.Row getItem(int position) { return data.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public boolean isEnabled(int position) { return false; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Cell cell = recycled instanceof Cell c ? c : new Cell();
            cell.bind(getItem(position));
            return cell;
        }
    }

    private final class Cell extends LinearLayout {
        final TextView caption = ui.label("", 13, ui.muted, true);
        final TextView body = ui.label("", 16, ui.ink, false);
        final ChatImageStrip photos = new ChatImageStrip(ui);
        ChatFileCards files;
        final LinearLayout heading = ui.row();
        final ImageView terminal = new ImageView(ui.activity);
        final TextView command = ui.label("", 13, ui.muted, false);
        final ImageView arrow = new ImageView(ui.activity);
        ShellPanel shell;
        Timeline.Row bound;
        boolean open;
        String parentKey;

        Cell() {
            super(ui.activity);
            setOrientation(VERTICAL);
            setClipChildren(true);
            setWillNotDraw(false);
            heading.setBackground(ui.ripple(0, 8));
            heading.setMinimumHeight(ui.dp(39));
            heading.setFocusable(true);
            terminal.setImageResource(R.drawable.ic_chat_terminal);
            heading.addView(terminal, ui.dp(17), ui.dp(17));
            ui.single(command);
            ui.pad(command, 7, 3, 3, 3);
            heading.addView(command, new LinearLayout.LayoutParams(-2, -2, 1));
            arrow.setImageResource(R.drawable.ic_chat_chevron);
            heading.addView(arrow, ui.dp(17), ui.dp(17));
            heading.setOnClickListener(v -> toggle(this));
            heading.setOnLongClickListener(v -> {
                var group = groups.get(bound.key());
                if (group != null && group.commands.size() > 1) {
                    var menu = new android.widget.PopupMenu(ui.activity, v);
                    menu.getMenu().add(open ? "收起命令列表" : "展开命令列表")
                            .setOnMenuItemClickListener(item -> { if (bound == group.card) toggle(this); return true; });
                    menu.getMenu().add("复制全部命令和输出").setOnMenuItemClickListener(item -> {
                        StringBuilder text = new StringBuilder();
                        for (var entry : group.commands) {
                            if (text.length() + entry.text().length() > 240000) {
                                ui.toast("输出过长，请逐条复制");
                                return true;
                            }
                            text.append(entry.text()).append("\n\n");
                        }
                        ui.copy(text.toString().stripTrailing());
                        return true;
                    });
                    menu.show();
                } else {
                    var row = group == null ? bound : group.commands.get(0);
                    actions.menu(v, row.text(), () -> {
                        String key = CommandSummary.cardKey(row);
                        if (group != null) {
                            expanded.add(row.key());
                            if (bound.key().equals(key) && !open) toggle(this);
                            else updateExpanded();
                        } else if (bound.key().equals(row.key()) && !open) toggle(this);
                        ui.toast("长按 Shell 中的文字可拖动选区");
                    });
                }
                return true;
            });
            addView(heading, -2, -2);
            addView(caption, -2, -2);
            addView(body, -2, -2);
            addView(photos, -1, -2);
            body.setLineSpacing(ui.dp(2), 1.06f);
            actions.selectable(body, () -> bound == null ? "" : bound.text());
            caption.setOnClickListener(v -> {
                if (bound.kind() == Timeline.Kind.TOOL) inspect(bound);
                else if (bound.kind() != Timeline.Kind.IMAGES) textMenu(v);
            });
            caption.setOnLongClickListener(v -> { textMenu(v); return true; });
        }

        private void updateExpanded() {
            data = project(source);
            adapter.notifyDataSetChanged();
        }

        private void textMenu(View anchor) {
            Timeline.Row current = bound;
            actions.menu(anchor, current.text(), () -> inspect(current));
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (parentKey != null) {
                int x = ui.dp(8);
                canvas.drawLine(x, 0, x, getHeight(), branch);
            }
        }

        @Override protected void onMeasure(int width, int height) {
            super.onMeasure(width, height);
            if (bound == null || heading.getVisibility() != VISIBLE) return;
            boolean moving = bound.key().equals(motionKey);
            arrow.setRotation(-90f * (1f - (moving ? reveal : open ? 1f : 0f)));
            if (motionKey.equals(parentKey)) {
                // Bound work for very large command groups instead of measuring hundreds of zero-height rows.
                CommandSummary group = groups.get(parentKey);
                if (group != null && group.commands.size() <= 24)
                    setMeasuredDimension(getMeasuredWidth(), Math.max(1, Math.round(getMeasuredHeight() * reveal)));
            } else if (moving && parentKey != null && shell != null && open) {
                int base = heading.getMeasuredHeight();
                setMeasuredDimension(getMeasuredWidth(), base + Math.round((getMeasuredHeight() - base) * reveal));
            }
        }

        private void commandRow(Timeline.Row row, CommandSummary group) {
            boolean child = parentKey != null;
            ui.pad(this, child ? 23 : 0, 0, 0, child && open ? 7 : 0);
            setGravity(Gravity.START);
            caption.setVisibility(GONE);
            body.setVisibility(GONE);
            heading.setVisibility(VISIBLE);
            boolean failed = child ? CommandSummary.failed(row) : group.failures > 0;
            int color = failed ? ui.danger : row.streaming() ? ui.accent : open ? ui.ink : ui.muted;
            String text = child ? CommandSummary.label(row) : row.title();
            if (!TextUtils.equals(command.getText(), text)) command.setText(text);
            command.setTextColor(color);
            terminal.setColorFilter(color);
            arrow.setColorFilter(ui.muted);
            arrow.setRotation(open ? 0 : -90);
            heading.setContentDescription(text + (open ? "，点按收起" : child ? "，展开 Shell 输出" : "，展开命令列表"));
            if (child && open) {
                if (shell == null) {
                    shell = new ShellPanel(ui, actions);
                    addView(shell, -1, -2);
                }
                shell.setVisibility(VISIBLE);
                shell.bind(row);
            } else if (shell != null) shell.setVisibility(GONE);
        }

        void bind(Timeline.Row row) {
            CommandSummary group = groups.get(row.key());
            String parent = commandParents.get(row.key());
            boolean expandedNow = expanded.contains(row.key());
            if (bound == row && open == expandedNow && java.util.Objects.equals(parentKey, parent)) return;
            if (bound != null && !bound.key().equals(row.key()) && hasFocus()) clearFocus();
            boolean images = row.kind() == Timeline.Kind.IMAGES;
            photos.bind(images ? row.images() : List.of());
            if (!row.files().paths().isEmpty() && files == null) {
                files = new ChatFileCards(ui, null);
                addView(files, -1, -2);
            }
            if (files != null) files.bind(row.files().paths());
            parentKey = parent;
            open = expandedNow;
            if (group != null || parent != null) {
                bound = row;
                commandRow(row, group);
                return;
            }
            heading.setVisibility(GONE);
            if (shell != null) shell.setVisibility(GONE);
            boolean tool = row.kind() == Timeline.Kind.TOOL;
            boolean user = row.kind() == Timeline.Kind.USER;
            boolean note = row.kind() == Timeline.Kind.NOTICE;
            if (bound != null && bound.key().equals(row.key()) && bound.kind() == row.kind()
                    && row.streaming() && bound.streaming() && !tool && !user && !images
                    && row.text().length() > 24000 && bound.text().length() > 24000
                    && row.text().regionMatches(0, bound.text(), 0, 24000)) {
                // The visible preview is unchanged. A tap must still open the latest full text.
                bound = row;
                return;
            }
            if (bound != null && bound.key().equals(row.key()) && row.streaming() && bound.streaming()
                    && !tool && !user && !images && row.text().length() <= 24000 && row.text().startsWith(bound.text())) {
                body.append(row.text(), bound.text().length(), row.text().length());
                bound = row;
                return;
            }
            bound = row;
            setGravity(user ? Gravity.END : note ? Gravity.CENTER_HORIZONTAL : Gravity.START);
            int space = tool ? 3 : 10;
            ui.pad(this, user ? 32 : 0, space, 0, space);
            caption.setVisibility(user || note ? GONE : VISIBLE);
            String title = row.title().isEmpty() ? (images ? "图片" : "Codex") : row.title();
            caption.setText(tool ? title + preview(row) + (row.streaming() ? "  ·  执行中" : "  ›") : title);
            caption.setTextColor(tool && row.streaming() ? ui.accent : ui.muted);
            caption.setBackground(tool ? ui.ripple(ui.surface, 10) : null);
            ui.pad(caption, tool ? 12 : 0, tool ? 9 : 0, tool ? 12 : 0, tool ? 9 : 4);
            body.setVisibility(tool || images ? GONE : VISIBLE);
            if (images || tool) {
                caption.setMaxLines(2);
                caption.setEllipsize(TextUtils.TruncateAt.END);
                return;
            }
            caption.setMaxLines(Integer.MAX_VALUE);
            caption.setEllipsize(null);
            body.setBackground(user ? ui.shape(ui.surface, 18, 0) : null);
            ui.pad(body, user ? 14 : 0, user ? 9 : 0, user ? 14 : 0, user ? 9 : 0);
            body.setTextColor(note ? ui.muted : ui.ink);
            body.setTextSize(note ? 13 : 16);
            String text = row.files().paths().isEmpty() ? row.text() : row.files().body();
            if (!row.streaming() && text.isEmpty()) body.setVisibility(GONE);
            String visible = Protocol.limit(text, 24000);
            boolean truncated = text.length() > 24000;
            if (truncated) visible += "\n\n轻点查看全文";
            body.setOnClickListener(truncated ? v -> inspect(bound) : null);
            if (row.streaming()) body.setText(visible, TextView.BufferType.EDITABLE);
            else body.setText(user || note ? visible : markdown(visible));
        }
    }

    private static String preview(Timeline.Row row) {
        String shortText = Protocol.limit(row.text(), 70);
        int end = shortText.indexOf('\n');
        if (end >= 0) shortText = shortText.substring(0, end);
        return shortText.isEmpty() ? "" : "   " + shortText;
    }

    private void inspect(Timeline.Row row) {
        if (row.text().isBlank()) return;
        TextView content = ui.label(row.text(), 15, ui.ink, false);
        if (row.kind() == Timeline.Kind.TOOL) content.setTypeface(Typeface.MONOSPACE);
        actions.selectable(content, row::text);
        ui.pad(content, 22, 12, 22, 12);
        ScrollView scroll = new ScrollView(ui.activity);
        scroll.addView(content);
        AlertDialog dialog = ui.dialog(row.title().isEmpty() ? "消息原文" : row.title()).setView(scroll)
                .setPositiveButton("复制", (d, i) -> ui.copy(row.text()))
                .setNegativeButton("关闭", null).create();
        dialog.show();
    }

    private static final Pattern INLINE = Pattern.compile("\\*\\*([^*\\n]+)\\*\\*|\u0060([^\u0060\\n]+)\u0060");
    private static final String FENCE = "\u0060\u0060\u0060";

    private CharSequence markdown(String input) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        boolean code = false;
        for (String line : input.split("\n", -1)) {
            if (line.startsWith(FENCE)) { code = !code; continue; }
            int start = out.length();
            if (code) {
                out.append(line);
                mono(out, start);
            } else {
                int heading = 0;
                while (heading < line.length() && heading < 6 && line.charAt(heading) == '#') heading++;
                if (heading > 0 && line.startsWith(" ", heading)) line = line.substring(heading + 1);
                else heading = 0;
                if (line.startsWith("- ") || line.startsWith("* ")) line = "•  " + line.substring(2);
                Matcher matcher = INLINE.matcher(line);
                int pos = 0;
                while (matcher.find()) {
                    out.append(line, pos, matcher.start());
                    int begin = out.length();
                    if (matcher.group(1) != null) {
                        out.append(matcher.group(1));
                        span(out, begin, new StyleSpan(Typeface.BOLD));
                    } else {
                        out.append(matcher.group(2));
                        mono(out, begin);
                    }
                    pos = matcher.end();
                }
                out.append(line, pos, line.length());
                if (heading > 0) {
                    span(out, start, new StyleSpan(Typeface.BOLD));
                    span(out, start, new RelativeSizeSpan(heading <= 2 ? 1.15f : 1.04f));
                }
            }
            out.append('\n');
        }
        if (out.length() == 0) return input;
        return out.delete(out.length() - 1, out.length());
    }

    private void mono(SpannableStringBuilder out, int start) {
        span(out, start, new TypefaceSpan("monospace"));
        span(out, start, new RelativeSizeSpan(.94f));
        span(out, start, new BackgroundColorSpan(ui.surface));
    }

    private static void span(SpannableStringBuilder out, int start, Object style) {
        if (start < out.length()) out.setSpan(style, start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }
}
