package com.ai.codex.nativechat;

import android.content.Context;
import android.graphics.BitmapFactory;
import android.util.Base64;
import com.ai.codex.install.GuestIdentity;
import com.ai.codex.picker.PickerStorage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/** Only explicit imageView events can reference a temporary preview. Never follow links out of an allowed root. */
final class ViewedImages {
    private static final Pattern EXTENSION = Pattern.compile("(?i).+\\.(?:png|jpe?g|webp|gif|avif|heic|heif|bmp)");
    private static final long MAX_IMAGE = 32L * 1024 * 1024;
    private static final long MAX_CACHE = 96L * 1024 * 1024;

    private static File original(Context app, String path, boolean viewed) throws IOException {
        File root = new File(app.getFilesDir(), "debian").getCanonicalFile();
        File file = (path.startsWith("/home/") ? new File(root, path.substring(1)) : new File(path)).getCanonicalFile();
        Path local = file.toPath();
        if (!file.isFile() || file.length() < 1 || file.length() > MAX_IMAGE
                || (!viewed && !EXTENSION.matcher(file.getName()).matches())) throw new IOException();
        if (local.startsWith(root.toPath().resolve("home"))) {
            var account = GuestIdentity.load(root.toPath());
            Path home = root.toPath().resolve(account.home.substring(1));
            if (!local.startsWith(home)) throw new IOException();
            Path relative = home.relativize(local);
            boolean generated = relative.getNameCount() >= 3 && relative.startsWith(".codex")
                    && List.of("generated_images", "images", "artifacts", "visualizations", "outputs")
                    .contains(relative.getName(1).toString());
            if (!generated && !(viewed && relative.startsWith(".cache"))) throw new IOException();
        } else if (!viewed || !local.startsWith(app.getCacheDir().getCanonicalFile().toPath())) {
            PickerStorage.paths(app, true).rootOf(file);
        }
        return file;
    }

    private static File snapshot(Context app, ChatImage image) throws IOException {
        File cache = new File(app.getCacheDir(), "native-chat-views");
        if (!cache.isDirectory() && !cache.mkdirs()) throw new IOException();
        if (Files.isSymbolicLink(cache.toPath())) throw new IOException();
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(
                    (image.viewKey() + "\0" + image.source()).getBytes(StandardCharsets.UTF_8));
            return new File(cache, Base64.encodeToString(hash, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING) + ".img");
        } catch (java.security.NoSuchAlgorithmException failure) { throw new IOException(failure); }
    }

    static File resolve(Context app, ChatImage image, String path) throws IOException {
        if (image.viewed()) {
            try {
                File saved = snapshot(app, image);
                if (Files.isRegularFile(saved.toPath(), LinkOption.NOFOLLOW_LINKS)
                        && saved.length() > 0 && saved.length() <= MAX_IMAGE) return saved;
            } catch (IOException ignored) { /* A full cache must not hide the original. */ }
        }
        return original(app, path, image.viewed());
    }

    // Called on the image worker, separate from the RPC reader and UI. The first copy wins, even
    // when a tool repeatedly overwrites preview.png in the same turn. History never populates it.
    static void capture(Context app, ChatImage image) {
        File temp = null;
        try {
            File saved = snapshot(app, image);
            if (saved.exists()) return;
            File source = original(app, image.source(), true);
            File folder = saved.getParentFile();
            temp = new File(folder, saved.getName() + ".part");
            Files.deleteIfExists(temp.toPath());
            try (var in = Files.newInputStream(source.toPath(), LinkOption.NOFOLLOW_LINKS);
                 var out = Files.newOutputStream(temp.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW)) {
                byte[] chunk = new byte[65536];
                long total = 0;
                for (int n; (n = in.read(chunk)) != -1;) {
                    if ((total += n) > MAX_IMAGE) return;
                    out.write(chunk, 0, n);
                }
            }
            var bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(temp.getPath(), bounds);
            if (bounds.outWidth < 1 || bounds.outHeight < 1 || !temp.renameTo(saved)) return;
            File[] files = folder.listFiles();
            if (files == null) return;
            Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
            long bytes = 0;
            for (int i = 0; i < files.length; i++) {
                bytes += files[i].length();
                if (i >= 96 || bytes > MAX_CACHE || files[i].getName().endsWith(".part")) files[i].delete();
            }
        } catch (IOException | RuntimeException | OutOfMemoryError ignored) {
            // A missing or evicted image still has a filename in the conversation.
        } finally {
            if (temp != null) temp.delete();
        }
    }
}
