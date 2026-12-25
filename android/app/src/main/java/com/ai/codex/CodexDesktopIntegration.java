package com.ai.codex;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.json.JSONObject;

/** Installs desktop adapters and Android MCP assets; no project executor or GNU backend. */
public final class CodexDesktopIntegration {
    private CodexDesktopIntegration() { }

    public static File install(Context context, File root) throws Exception {
        root = root.getCanonicalFile();
        File tools = directory(context.getFilesDir(), "codex-tools");
        File library = directory(root, "usr/local/lib/codex");
        File share = directory(root, "usr/local/share/codex");
        File provider = directory(share, "workspace-runtime");
        Files.writeString(new File(provider, "provider.json").toPath(),
                new JSONObject().put("schema", "codex.workspace-provider.v1").put("source", "official-catalog").toString() + "\n");
        for (String name : new String[]{"codex-workspace-provider.cjs", "install-workspace-provider.py",
                "codex_phone_profile.py", "install_phone_mcp.py", "codex_native_dialogs.py", "codex-phone-dialogs.css",
                "codex_ime.py", "keyboard-focus.js", "codex_foldable.py", "foldable-layout.js",
                "codex-graphics.sh", "codex-software-probe.py", "workspace-node-check.cjs",
                "workspace-python-check.py", "workspace-render-check.py", "codex-file-picker.cjs"})
            asset(context, "codex-tools/" + name, new File(library, name), false);
        File bin = directory(root, "usr/local/bin");
        asset(context, "codex-tools/codex-session.sh", new File(bin, "codex-session"), true);
        asset(context, "codex-tools/codex-pulse.pa", new File(share, "pulseaudio-native.pa"), false);
        asset(context, "codex-tools/termux-cli-bridge.py", new File(bin, "codex-termux"), true);
        asset(context, "codex-tools/terminal.py", new File(bin, "codex-terminal"), true);
        asset(context, "codex-tools/terminal.py", new File(tools, "terminal.py"), false);
        installTree(context, "codex-android", directory(share, "plugins/codex-android"));
        JSONObject device = new JSONObject().put("schema", "codex.android.bridge.v1")
                .put("androidUid", android.os.Process.myUid()).put("httpUrl", "http://127.0.0.1:" + CodexDeviceHttp.PORT)
                .put("httpToken", CodexDeviceHttp.token(context));
        Files.writeString(new File(share, "android-bridge.json").toPath(), device.toString() + "\n");
        return tools;
    }

    private static void installTree(Context context, String source, File destination) throws Exception {
        String[] children = context.getAssets().list(source);
        if (children == null) throw new IllegalStateException("Missing desktop integration assets");
        for (String name : children) {
            if (!name.matches("[A-Za-z0-9_.-]+")) throw new IllegalStateException("Invalid integration asset name");
            String path = source + "/" + name;
            String[] nested = context.getAssets().list(path);
            if (nested != null && nested.length > 0) installTree(context, path, directory(destination, name));
            else asset(context, path, new File(destination, name), false);
        }
    }

    private static File directory(File root, String relative) throws Exception {
        File current = root;
        for (String part : relative.split("/")) {
            current = new File(current, part);
            try { Os.mkdir(current.getPath(), 0700); }
            catch (ErrnoException exists) { if (exists.errno != OsConstants.EEXIST) throw exists; }
            StructStat state = Os.lstat(current.getPath());
            if (!OsConstants.S_ISDIR(state.st_mode) || state.st_uid != android.os.Process.myUid())
                throw new IllegalStateException("Desktop integration directory is not app-owned");
        }
        return current;
    }

    private static void asset(Context context, String name, File destination, boolean executable) throws Exception {
        byte[] data;
        try (InputStream input = context.getAssets().open(name)) { data = InputStreams.readNBytes(input, 262145); }
        if (data.length > 262144) throw new IllegalStateException("Desktop integration asset exceeds bound");
        if (Files.isRegularFile(destination.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
                && java.util.Arrays.equals(Files.readAllBytes(destination.toPath()), data)) {
            Os.chmod(destination.getPath(), executable ? 0700 : 0600);
            return;
        }
        File temporary = File.createTempFile(".codex-integration-", ".next", destination.getParentFile());
        try {
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                output.write(data);
                Os.fchmod(output.getFD(), executable ? 0700 : 0600);
                output.getFD().sync();
            }
            Os.rename(temporary.getPath(), destination.getPath());
        } finally { Files.deleteIfExists(temporary.toPath()); }
    }
}
