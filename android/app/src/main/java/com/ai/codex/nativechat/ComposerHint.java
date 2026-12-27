package com.ai.codex.nativechat;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputFilter;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import java.util.function.BooleanSupplier;

/** Ghost text is a hint. Only a deliberate Enter can turn it into draft text. */
final class ComposerHint {
    private static final String PREF = "composer-predictions";
    private static final String MESSAGE = "给 Codex 发送消息";
    private static final String STEER = "补充要求，点「插话」发送";
    private static final String ACCEPT = "回车确认";
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private final EditText input;
    private final BooleanSupplier hasFiles;
    private final SharedPreferences prefs;
    private final Runnable sample = this::request;
    private ChatSession.State current;
    private String suggestion = "", dismissed = "";
    private boolean enabled, scheduled, swallowed;

    ComposerHint(NativeChatActivity host, ChatStyle ui, EditText input, BooleanSupplier hasFiles) {
        this.host = host;
        this.ui = ui;
        this.input = input;
        this.hasFiles = hasFiles;
        prefs = host.getSharedPreferences("native-chat", Context.MODE_PRIVATE);
        enabled = prefs.getBoolean(PREF, true);
        input.setFilters(new InputFilter[]{this::filter, new InputFilter.LengthFilter(64000)});
        input.setOnEditorActionListener((v, action, event) -> {
            if (event != null) return enter(event);
            return switch (action) {
                case EditorInfo.IME_ACTION_UNSPECIFIED, EditorInfo.IME_ACTION_NONE, EditorInfo.IME_ACTION_DONE,
                     EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_SEND -> accept();
                default -> false;
            };
        });
    }

    boolean enabled() { return enabled; }

    void enabled(boolean on) {
        if (enabled == on) return;
        enabled = on;
        prefs.edit().putBoolean(PREF, on).apply();
        if (!enabled) dismiss();
        update(current);
    }

    void update(ChatSession.State next) {
        current = next;
        if (next == null || !next.prediction().offered()) dismissed = "";
        if (next != null && next.prediction().offered() && (input.length() > 0 || hasFiles.getAsBoolean())) {
            dismiss();
            return;
        }
        if (!eligible()) {
            unschedule();
            show("");
            return;
        }
        var prediction = next.prediction();
        show(prediction.text());
        if (!prediction.requested() && !scheduled && host.hasWindowFocus()) {
            scheduled = true;
            input.postDelayed(sample, 350);
        }
    }

    private boolean eligible() {
        return enabled && current != null && current.ready() && current.access().queued() == null
                && current.prediction().offered() && !current.prediction().turn().equals(dismissed)
                && input.length() == 0 && !hasFiles.getAsBoolean() && input.isEnabled();
    }

    private void request() {
        scheduled = false;
        if (!eligible() || current.prediction().requested() || !host.hasWindowFocus()
                || !input.isAttachedToWindow() || !input.isShown()) return;
        String thread = current.threadId(), turn = current.prediction().turn();
        host.act(session -> {
            if (session.id().equals(thread)) session.prediction.request(turn);
        });
    }

    void focus(boolean visible) {
        if (visible) update(current);
        else {
            swallowed = false;
            unschedule();
        }
    }

    private void unschedule() {
        if (scheduled) input.removeCallbacks(sample);
        scheduled = false;
    }

    void edited() {
        if (input.length() != 0 || hasFiles.getAsBoolean()) dismiss();
    }

    private void dismiss() {
        unschedule();
        if (current != null && current.prediction().offered() && !current.prediction().turn().equals(dismissed)) {
            String thread = current.threadId(), turn = current.prediction().turn();
            dismissed = turn;
            host.act(session -> {
                if (session.id().equals(thread)) session.prediction.dismiss(turn);
            });
        }
        show("");
    }

    private void show(String text) {
        if (text.isEmpty()) {
            suggestion = "";
            String normal = current != null && !current.steerTurn().isEmpty() ? STEER : MESSAGE;
            if (!TextUtils.equals(input.getHint(), normal)) input.setHint(normal);
        } else if (!suggestion.equals(text)) {
            suggestion = text;
            var hint = new SpannableString(text + "   ↵ " + ACCEPT);
            int from = text.length() + 3;
            hint.setSpan(new ForegroundColorSpan(ui.accent), from, hint.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            hint.setSpan(new RelativeSizeSpan(.78f), from, hint.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            input.setHint(hint);
        }
    }

    boolean enter(KeyEvent event) {
        int key = event.getKeyCode();
        if (key != KeyEvent.KEYCODE_ENTER && key != KeyEvent.KEYCODE_NUMPAD_ENTER) return false;
        if (event.getAction() == KeyEvent.ACTION_UP) {
            boolean wasAccepted = swallowed;
            swallowed = false;
            return wasAccepted;
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN || !event.hasNoModifiers()) return false;
        if (event.getRepeatCount() == 0) swallowed = accept();
        return swallowed;
    }

    private boolean accept() {
        if (suggestion.isEmpty() || !eligible()) return false;
        String value = suggestion;
        dismiss();
        input.getText().replace(0, 0, value);
        input.setSelection(input.length());
        return true;
    }

    // Android multiline keyboards can commit a newline directly without a KeyEvent.
    // Transform only an isolated newline inserted into the actual empty editable.
    private CharSequence filter(CharSequence src, int start, int end, Spanned dest, int from, int to) {
        if (suggestion.isEmpty() || dest != input.getText() || dest.length() != 0
                || end <= start || end - start > 2 || !eligible()) return null;
        String value = src.subSequence(start, end).toString();
        return value.equals("\n") || value.equals("\r") || value.equals("\r\n") ? suggestion : null;
    }
}
