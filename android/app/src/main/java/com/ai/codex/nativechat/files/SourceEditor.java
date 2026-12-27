package com.ai.codex.nativechat.files;

import android.content.Context;
import io.github.rosemoe.sora.lang.styling.color.ConstColor;
import io.github.rosemoe.sora.lang.styling.color.ResolvableColor;
import io.github.rosemoe.sora.widget.CodeEditor;
import io.github.rosemoe.sora.widget.EditorRenderer;

/** A read-only Sora view with a single changed range, independent of syntax spans. */
public final class SourceEditor extends CodeEditor {
    private final ConstColor highlight, gutter;
    private LineRange range = LineRange.EMPTY;

    public SourceEditor(Context context, boolean dark) {
        super(context);
        highlight = new ConstColor(dark ? 0xff243c5e : 0xffdfeeff);
        gutter = new ConstColor(dark ? 0xff365687 : 0xffc4ddff);
    }

    public void mark(int first, int last) {
        range = last > 0 ? new LineRange(first, last) : LineRange.EMPTY;
        invalidate();
    }

    @Override protected EditorRenderer onCreateRenderer() {
        // Called from the CodeEditor constructor, before subclass fields are initialized.
        return new EditorRenderer(this) {
            @Override protected ResolvableColor getUserBackgroundForLine(int line) {
                return range != null && range.contains(line) ? highlight : super.getUserBackgroundForLine(line);
            }

            @Override protected ResolvableColor getUserGutterBackgroundForLine(int line) {
                return range != null && range.contains(line) ? gutter : super.getUserGutterBackgroundForLine(line);
            }
        };
    }
}
