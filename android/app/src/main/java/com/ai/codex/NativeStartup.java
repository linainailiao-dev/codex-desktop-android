package com.ai.codex;

import android.content.Context;
import com.ai.codex.install.GuestIdentity;
import com.ai.codex.install.PhoneRuntimeInstaller;
import com.ai.codex.termux.TermuxRuntime;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.PosixFilePermissions;

/** Worker-thread setup for the native launcher. Never starts X11 or Electron. */
public final class NativeStartup {
    private NativeStartup() { }

    public static RuntimeLease acquire(Context app) throws IOException, InterruptedException {
        // The desktop's stopped broadcast can precede release of its cleanup lock.
        for (int attempt = 0; ; attempt++) {
            RuntimeLease lease = RuntimeLease.acquire(app.getFilesDir());
            if (lease != null || attempt == 15) return lease;
            Thread.sleep(100);
        }
    }

    /** Called while the native service has exclusive ownership of the runtime. */
    public static TermuxRuntime prepare(Context app) throws Exception {
        boolean standalone = CodexStoragePaths.standalone(app);
        File root = CodexStoragePaths.chatRoot(app);
        TermuxRuntime runtime;
        if (standalone) {
            CodexDesktopIntegration.directory(app.getFilesDir(), "native-runtime/home/codex");
            runtime = new TermuxRuntime(app, "/home/codex", true);
        } else {
            if (!root.exists()) PhoneRuntimeInstaller.ensureInstalled(app, detail -> { });
            GuestIdentity guest = GuestIdentity.load(root.toPath());
            runtime = new TermuxRuntime(app, guest.home);
        }
        try {
            runtime.requireInstalled();
            return runtime;
        } catch (IOException missingOrOutdated) {
            // Use the same signed archives, account home and tools as the desktop.
            // A small update APK has no archive and must not attempt a fresh install.
            String[] files = app.getAssets().list("termux-runtime");
            if (files == null || !java.util.Arrays.asList(files).contains("runtime.tgz"))
                throw missingOrOutdated;
        }
        var home = runtime.codexHome.toPath();
        if (Files.notExists(home, LinkOption.NOFOLLOW_LINKS))
            Files.createDirectory(home, PosixFilePermissions.asFileAttribute(
                    PosixFilePermissions.fromString("rwx------")));
        if (!Files.isDirectory(home, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Invalid Codex home");
        CodexDesktopIntegration.install(app, root);
        runtime.install();
        runtime.requireInstalled();
        return runtime;
    }
}
