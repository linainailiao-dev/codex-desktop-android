package com.ai.codex.nativechat.files;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;
import static com.ai.codex.nativechat.transport.Protocol.*;

/** An image in chat. Keep the original value out of logs and accessibility labels. */
public record ChatImage(String source, String label, String viewKey, boolean attachment) {
    private static final Pattern MARKDOWN = Pattern.compile("!\\[([^\\]\\n]{0,160})\\]\\(([^\\n)]{1,4096})\\)");
    private static final Pattern IMAGE_FILE = Pattern.compile("(?i).+\\.(?:png|jpe?g|webp|gif|avif|heic|heif|bmp)");

    public ChatImage(String source) { this(source, "生成图片"); }
    public ChatImage(String source, String label) { this(source, label, ""); }
    public ChatImage(String source, String label, String viewKey) { this(source, label, viewKey, false); }
    public boolean viewed() { return !viewKey.isEmpty(); }

    public static ChatImage attachment(String path) {
        if (path == null || !path.startsWith("/") || path.length() > 4096) return null;
        String name = new File(path).getName();
        if (!IMAGE_FILE.matcher(name).matches()) return null;
        if (name.length() > 48) name = "…" + name.substring(name.length() - 47);
        return new ChatImage(path, name, "", true);
    }

    public static ChatImage viewed(String path, String cwd, String key) {
        if (key.isBlank() || path.isBlank() || path.length() > 4096 || path.indexOf('\0') >= 0) return null;
        File file = new File(path);
        if (!file.isAbsolute()) {
            if (path.contains(":") || cwd.isBlank()) return null;
            file = new File(cwd, path);
        }
        String name = file.getName();
        if (name.isBlank()) return null;
        if (name.length() > 90) name = "…" + name.substring(name.length() - 88);
        return new ChatImage(file.getPath(), name, key);
    }

    public ChatImage {
        if (source == null) source = "";
        if (label == null || label.isBlank() || label.length() > 100
                || label.startsWith("/") || label.contains("://") || label.startsWith("data:")) {
            label = "生成图片";
        }
    }

    @Override public String toString() { return "ChatImage"; }

    // Work only with actual image payloads. Never resolve remote Markdown URLs or search queries.
    private static boolean add(List<ChatImage> images, String data, String name, String cwd) {
        if (images.size() >= 32 || data.isBlank() || data.length() > 12 * 1024 * 1024) return false;
        if (!(data.startsWith("data:image/") || data.startsWith("/9j/") || data.startsWith("iVBOR")
                || data.startsWith("R0lGOD") || data.startsWith("UklGR") || data.startsWith("AAAA"))) {
            if (data.length() > 4096 || !IMAGE_FILE.matcher(data).matches()) return false;
            if (!data.startsWith("/") && !data.startsWith("file:/") && !data.startsWith("sandbox:/")) {
                if (data.contains(":") || cwd.isBlank()) return false;
                data = new File(cwd, data).getPath();
            }
            if (data.startsWith("/")) data = data.replace("%20", " ");
        }
        for (ChatImage previous : images) if (previous.source.equals(data)) return true;
        images.add(new ChatImage(data, name));
        return true;
    }

    public static String parseMarkdown(String text, String cwd, List<ChatImage> images) {
        if (!text.contains("![")) return text;
        Matcher match = MARKDOWN.matcher(text);
        StringBuilder remaining = new StringBuilder();
        int last = 0;
        while (match.find()) {
            String data = match.group(2).trim();
            if (data.startsWith("<") && data.endsWith(">")) data = data.substring(1, data.length() - 1);
            if (!add(images, data, match.group(1), cwd)) continue;
            remaining.append(text, last, match.start());
            last = match.end();
        }
        return last == 0 ? text : remaining.append(text, last, text.length()).toString().strip();
    }

    private static void image(List<ChatImage> images, JSONObject part, String cwd) {
        if (part == null) return;
        for (String key : List.of("savedPath", "path", "imageUrl", "image_url", "url", "result", "data", "b64_json")) {
            Object content = part.opt(key);
            String value = content instanceof JSONObject nested ? str(nested, "url")
                    : content instanceof String text ? text : "";
            if (add(images, value, str(part, "alt"), cwd)) return;
        }
    }

    public static List<ChatImage> from(JSONObject item, String cwd) {
        List<ChatImage> images = new ArrayList<>();
        String kind = str(item, "type");
        if (kind.equals("imageGeneration")) image(images, item, cwd);
        JSONArray parts = switch (kind) {
            case "dynamicToolCall" -> array(item, "contentItems");
            case "mcpToolCall" -> array(item.optJSONObject("result"), "content");
            case "functionCallOutput" -> array(item, "output");
            default -> array(item, "images");
        };
        for (int i = 0; i < parts.length() && images.size() < 32; i++) {
            JSONObject part = parts.optJSONObject(i);
            if (part == null) {
                if (parts.opt(i) instanceof String s) add(images, s, "", cwd);
                continue;
            }
            switch (str(part, "type")) {
                case "", "image", "input_image", "inputImage", "output_image", "localImage" -> image(images, part, cwd);
            }
        }
        return images;
    }
}
