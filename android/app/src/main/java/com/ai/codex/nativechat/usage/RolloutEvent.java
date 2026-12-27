package com.ai.codex.nativechat.usage;

/**
 * Cheap rejection filter for the CLI's JSONL envelope. Avoid UTF-8 decoding and
 * allocating a regex matcher for every unrelated tool output, image and prompt.
 * Only the bounded type header is inspected here. JSON still decodes actual data.
 */
final class RolloutEvent {
    private static final String[] TYPES = {"task_started", "turn_context", "token_count",
            "task_complete", "turn_aborted", "model_reroute"};

    private RolloutEvent() {}

    static String type(byte[] bytes, int start, int size) {
        int end = start + Math.min(360, size);
        boolean envelope = false;
        for (int i = start; i + 8 < end; i++) {
            if (bytes[i] != '"' || !matches(bytes, i, end, "\"type\"")) continue;
            int colon = skipSpace(bytes, i + 6, end);
            if (colon == end || bytes[colon] != ':') continue;
            int quote = skipSpace(bytes, colon + 1, end);
            if (quote == end || bytes[quote] != '"') continue;
            int value = quote + 1;
            if (!envelope && matches(bytes, value, end, "event_msg\"")) {
                envelope = true;
                i = value + 9;
                continue;
            }
            for (String name : TYPES) {
                int close = value + name.length();
                if (close < end && bytes[close] == '"' && matches(bytes, value, end, name)) return name;
            }
            return null;
        }
        return null;
    }

    private static int skipSpace(byte[] bytes, int i, int end) {
        while (i < end && bytes[i] >= 0 && bytes[i] <= ' ') ++i;
        return i;
    }

    private static boolean matches(byte[] bytes, int offset, int end, String literal) {
        if (offset + literal.length() > end) return false;
        for (int i = 0; i < literal.length(); i++) if (bytes[offset + i] != literal.charAt(i)) return false;
        return true;
    }
}
