package com.ai.codex.nativechat.skydive;

import com.ai.codex.nativechat.transport.Protocol;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.view.Display;
import org.json.JSONObject;

/** Speed and effort are negotiated once. Resolution is set on the local video capturer. */
public record SkydiveOptions(SkydiveEffort effort, Speed speed, Quality quality) {
    private static SharedPreferences prefs(Context app) {
        return app.getSharedPreferences("skydive-controls", Context.MODE_PRIVATE);
    }

    public static SkydiveOptions read(Context app) {
        var stored = prefs(app);
        return new SkydiveOptions(SkydiveEffort.read(app),
                stored.getBoolean("skydiveFast", false) ? Speed.FAST : Speed.STANDARD,
                Quality.decode(stored.getString("skydiveQuality", null)));
    }

    public enum Speed {
        STANDARD("sd-fast", "标准"), FAST("sd-ultrafast", "快速");
        public final String model, label;
        Speed(String model, String label) { this.model = model; this.label = label; }
        public void save(Context app) { prefs(app).edit().putBoolean("skydiveFast", this == FAST).apply(); }
        static Speed reported(JSONObject session) {
            String model = Protocol.str(session, "model");
            for (Speed mode : values()) if (mode.model.equalsIgnoreCase(model)) return mode;
            return null;
        }
    }

    public enum Quality {
        DATA("省流", 720), BALANCED("均衡", 1056), HD("高清", 1440), NATIVE("原画", 0);
        public final String label;
        private final int limit;
        Quality(String label, int limit) { this.label = label; this.limit = limit; }
        public void save(Context app) { prefs(app).edit().putString("skydiveQuality", name()).apply(); }
        static Quality decode(String name) {
            for (Quality q : values()) if (q.name().equals(name)) return q;
            return BALANCED;
        }

        /** Keep the source aspect ratio and use even dimensions for the video encoder.
         * The long edge is a ceiling, never an upscaling request. */
        public Size fit(Size source) {
            int longest = Math.max(source.width, source.height);
            double scale = limit == 0 ? 1.0 : Math.min(1.0, (double) limit / longest);
            return new Size(even(source.width, scale), even(source.height, scale));
        }
        private static int even(int original, double scale) {
            return Math.max(2, Math.min(original & ~1, 2 * (int) Math.round(original * scale / 2.0)));
        }
    }

    public record Size(int width, int height) {
        public Size {
            if (width <= 0 || height <= 0) throw new IllegalArgumentException("invalid screen size");
        }
        @SuppressWarnings("deprecation")
        public static Size display(Context app) {
            var display = app.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            var p = new Point();
            if (display != null) display.getRealSize(p);
            if (p.x <= 0 || p.y <= 0) {
                var metrics = app.getResources().getDisplayMetrics();
                p.set(metrics.widthPixels, metrics.heightPixels);
            }
            return new Size(p.x, p.y);
        }
        public String label() { return width + " × " + height; }
        boolean compatible(int w, int h) {
            return w > 0 && h > 0 && Math.abs((double) w * height / ((double) h * width) - 1.0) <= .04;
        }
        // Scale the previous 480x1056 bitrate budget with frame size, leaving room for adaptation.
        int startRate() { return (int) Math.max(360_000, Math.min(4_000_000, width * (double) height * 2.17)); }
        int maxRate() { return Math.min(9_000_000, startRate() * 29 / 10); }
    }
}
