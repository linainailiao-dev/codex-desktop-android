package com.ai.codex;

import android.content.Context;
import com.ai.codex.install.GuestIdentity;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** Resolves the installer-owned publication pointer, never searches staging UUIDs. */
public final class CodexStoragePaths {
    private CodexStoragePaths() {}

    // Never create a dummy desktop installation. An existing desktop retains its original
    // home, while an independently initialized chat keeps its history across APK upgrades.
    public static boolean standalone(Context context) {
        Path files = context.getFilesDir().toPath();
        return Files.exists(files.resolve("native-runtime"), LinkOption.NOFOLLOW_LINKS)
                || (BuildConfig.NATIVE_STANDALONE
                && Files.notExists(files.resolve("debian"), LinkOption.NOFOLLOW_LINKS));
    }

    public static File chatRoot(Context context) {
        return new File(context.getFilesDir(), standalone(context) ? "native-runtime" : "debian");
    }
    public static Path guestRoot(Context context) throws IOException {
        Path files = context.getFilesDir().toPath().toRealPath();
        Path root = files.resolve("debian").toRealPath();
        if (!root.startsWith(files) || root.equals(files) || !Files.isDirectory(root))
            throw new IOException("Linux 运行环境尚未初始化或目录不可用");
        return root;
    }
    public static Path guestHome(Context context) throws IOException {
        if (standalone(context)) {
            Path files = context.getFilesDir().toPath().toRealPath();
            Path home = files.resolve("native-runtime/home/codex");
            if (!home.equals(home.toRealPath()) || !Files.isDirectory(home))
                throw new IOException("原生工作目录不可用");
            return home;
        }
        Path root = guestRoot(context);
        return root.resolve(GuestIdentity.load(root).home.substring(1));
    }
    public static Path codexHome(Context context) throws IOException {
        Path home = guestHome(context).resolve(".codex");
        if (!Files.isDirectory(home, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("请先启动 Codex，完成 .codex 目录初始化");
        return home.toRealPath();
    }
}
