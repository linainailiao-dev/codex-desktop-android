package com.ai.codex;

/** Explicit desktop target. The former component name now opens native chat. */
public final class CodexDesktopActivity extends CodexActivity {
    @Override public android.content.SharedPreferences getPreferences(int mode) {
        // Preserve the desktop's existing first-run and foldable keyboard choices.
        return getSharedPreferences(CodexActivity.class.getName(), mode);
    }
}
