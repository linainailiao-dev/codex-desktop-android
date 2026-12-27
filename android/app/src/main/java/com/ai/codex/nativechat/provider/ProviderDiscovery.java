package com.ai.codex.nativechat.provider;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** One explicit, worker-thread model lookup. Never surface a server body or exception text. */
public final class ProviderDiscovery {
    public record Item(String id, String name, int context, List<String> efforts, String defaultEffort) {
        public Item(String id, String name) { this(id, name, 0, List.of(), ""); }
        public boolean reasoning() { return !efforts.isEmpty(); }
    }
    public record Result(List<Item> items, String error) { }

    private static final int MAX_MODELS = 2000;
    private static final Pattern MODEL = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_./:@+~-]{0,179}");
    private ProviderDiscovery() { }

    private static Result failure(String message) { return new Result(List.of(), message); }

    public static Result fetch(String endpoint, String token, Map<String, String> headers) {
        return fetch(endpoint, token, headers, false);
    }

    public static Result fetch(String endpoint, String token, Map<String, String> headers, boolean manifest) {
        var response = ProviderHttp.get(manifest ? ProviderHttp.Route.CODEX : ProviderHttp.Route.MODELS,
                endpoint, token, headers);
        return response.error().isEmpty() ? parse(response.body(), token) : failure(response.error());
    }

    public static Result parse(String json, String token) {
        var items = new LinkedHashMap<String, Item>();
        boolean found = false;
        try (var in = new JsonReader(new StringReader(json))) {
            boolean object = in.peek() == JsonToken.BEGIN_OBJECT;
            if (object) in.beginObject();
            while (!object || in.hasNext()) {
                String key = object ? in.nextName() : "data";
                if ((key.equals("data") || key.equals("models")) && in.peek() == JsonToken.BEGIN_ARRAY) {
                    found = true;
                    in.beginArray();
                    while (in.hasNext()) {
                        Item item = readItem(in, token);
                        if (item != null) items.putIfAbsent(item.id(), item);
                        if (items.size() > MAX_MODELS) return failure("模型数量过多，请手动添加模型");
                    }
                    in.endArray();
                } else in.skipValue();
                if (!object) break;
            }
            if (object) in.endObject();
            if (!found || in.peek() != JsonToken.END_DOCUMENT) return failure("未识别模型列表，请检查 API 基础地址");
        } catch (IOException | RuntimeException malformed) {
            return failure("渠道返回的模型列表格式有误，可手动添加模型");
        }
        return items.isEmpty() ? failure("渠道已连接，未返回可用模型，可手动添加")
                : new Result(List.copyOf(items.values()), "");
    }

    private static Item readItem(JsonReader in, String token) throws IOException {
        String id = "", name = "", slug = "";
        int context = 0;
        var efforts = new java.util.LinkedHashSet<String>();
        String preferred = "";
        if (in.peek() == JsonToken.STRING) id = in.nextString();
        else if (in.peek() == JsonToken.BEGIN_OBJECT) {
            in.beginObject();
            while (in.hasNext()) {
                String key = in.nextName();
                // Keep only display/capability fields. Ignore remote instructions and tool definitions.
                if (key.equals("context_window") && in.peek() == JsonToken.NUMBER) {
                    double size = in.nextDouble();
                    if (size >= 1024 && size <= 2_000_000 && size == (int) size) context = (int) size;
                    continue;
                }
                if (key.equals("supported_reasoning_levels") && in.peek() == JsonToken.BEGIN_ARRAY) {
                    in.beginArray();
                    while (in.hasNext()) {
                        String level = "";
                        if (in.peek() == JsonToken.STRING) level = in.nextString();
                        else if (in.peek() == JsonToken.BEGIN_OBJECT) {
                            in.beginObject();
                            while (in.hasNext()) {
                                if (in.nextName().equals("effort") && in.peek() == JsonToken.STRING) level = in.nextString();
                                else in.skipValue();
                            }
                            in.endObject();
                        } else in.skipValue();
                        if (efforts.size() < 16 && level.matches("[a-z0-9_-]{1,32}")
                                && (token.isEmpty() || !level.contains(token))) efforts.add(level);
                    }
                    in.endArray();
                    continue;
                }
                if (in.peek() != JsonToken.STRING) { in.skipValue(); continue; }
                switch (key) {
                    case "id" -> id = in.nextString();
                    case "slug" -> slug = in.nextString();
                    case "default_reasoning_level" -> preferred = in.nextString();
                    case "context_window" -> {
                        String raw = in.nextString();
                        try { context = ProviderProfiles.contextTokens(raw); }
                        catch (IllegalArgumentException invalid) { context = 0; }
                    }
                    case "display_name", "displayName" -> name = in.nextString();
                    case "name" -> { if (name.isBlank()) name = in.nextString(); else in.skipValue(); }
                    default -> in.skipValue();
                }
            }
            in.endObject();
        } else in.skipValue();
        id = (id.isBlank() ? slug : id).strip();
        if (!MODEL.matcher(id).matches() || id.equals(token) || (token.length() >= 8 && id.contains(token))) return null;
        name = name.strip();
        if (name.isEmpty() || name.length() > 120 || !token.isEmpty() && name.contains(token)
                || name.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT))
            name = id;
        return new Item(id, name, context, List.copyOf(efforts), efforts.contains(preferred) ? preferred : "");
    }
}
