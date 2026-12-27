package com.ai.codex.nativechat.provider;

import android.content.Context;
import com.ai.codex.termux.TermuxRuntime;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/** Keep each login and its user configuration private, with a single project/rollout store. */
public final class ProviderRuntime {
    public static final String KEY_ENV = "NCODE_PROVIDER_API_KEY";
    static final String HEADER_PREFIX = "NCODE_PROVIDER_HEADER_";
    private ProviderRuntime() { }

    private static Path directory(Path root, String name) throws IOException {
        Path path = root.resolve(name);
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS))
            Files.createDirectory(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
        return path;
    }

    // Only after the old CLI has exited. The UUID directory owns both login modes. Never follow
    // the session, archive or title-index links into the shared home (or any other symbolic link).
    static void deleteProfile(Context app, String id) throws IOException {
        if (!java.util.UUID.fromString(id).toString().equals(id)) throw new IOException();
        Path root = app.getNoBackupFilesDir().getCanonicalFile().toPath().resolve("native-profiles");
        if (Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) return;
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
        Path profile = root.resolve(id);
        if (Files.notExists(profile, LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(profile, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) throw error;
                Files.deleteIfExists(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    // Called only after the user selects direct BPS for this specific, isolated account.
    public static String readLogin(Context app, ProviderProfiles.Entry entry) throws IOException {
        if (entry.primary() || entry.keyed() || !java.util.UUID.fromString(entry.id()).toString().equals(entry.id()))
            throw new IOException();
        var root = app.getNoBackupFilesDir().getCanonicalFile().toPath().resolve("native-profiles");
        var profile = root.resolve(entry.id());
        var home = profile.resolve(".codex");
        var file = home.resolve("auth.json");
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return "";
        for (var folder : List.of(root, profile, home))
            if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 1024 * 1024)
            throw new IOException();
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            return BpsClient.read(in, 1024 * 1024);
        } catch (BpsGrant.Problem tooBig) { throw new IOException(); }
    }

    // An import only ever creates a fresh CLI home. Do not write to the original or a saved account.
    static Path importLogin(Context app, ProviderProfiles.Entry entry, ProviderJson.Login login) throws IOException {
        if (entry.primary() || entry.keyed() || login.excelOnly() || !java.util.UUID.fromString(entry.id()).toString().equals(entry.id()))
            throw new IOException();
        var profiles = directory(app.getNoBackupFilesDir().getCanonicalFile().toPath(), "native-profiles");
        var channel = Files.createDirectory(profiles.resolve(entry.id()),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        var home = directory(channel, ".codex");
        var file = Files.createFile(home.resolve("auth.json"),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        boolean complete = false;
        try {
            Files.writeString(file, login.json(), StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            complete = true;
            return file;
        } finally {
            if (!complete) Files.deleteIfExists(file);
        }
    }

    private static void share(Path home, Path original) throws IOException {
        Path link = home.resolve(original.getFileName());
        if (!Files.exists(link, LinkOption.NOFOLLOW_LINKS)) Files.createSymbolicLink(link, original);
        if (!Files.isSymbolicLink(link) || !Files.readSymbolicLink(link).equals(original)) throw new IOException();
    }

    public static void configure(Context app, TermuxRuntime runtime, ProcessBuilder builder,
                          ProviderProfiles.Entry profile, Map<String, String> headers, BpsBridge direct) throws IOException {
        if (profile.primary()) {
            if (runtime.standalone) {
                Path config = runtime.codexHome.toPath().resolve("config.toml");
                if (Files.notExists(config, LinkOption.NOFOLLOW_LINKS))
                    Files.writeString(config, "cli_auth_credentials_store = 'file'\n" + phoneTools(app, runtime),
                            StandardOpenOption.CREATE_NEW);
                if (!Files.isRegularFile(config, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
            }
            return;
        }
        var profiles = directory(app.getNoBackupFilesDir().getCanonicalFile().toPath(), "native-profiles");
        var home = directory(directory(profiles, profile.id()), profile.direct() ? ".codex-bps" : ".codex");
        var common = runtime.codexHome.getCanonicalFile().toPath();
        for (String folder : List.of("sessions", "archived_sessions")) share(home, directory(common, folder));
        // A supplementary title cache may be atomically replaced by the CLI. SQLite owns the index.
        Path index = home.resolve("session_index.jsonl");
        if (!Files.isRegularFile(index, LinkOption.NOFOLLOW_LINKS)) share(home, common.resolve(index.getFileName()));

        var config = home.resolve("config.toml");
        if (!Files.exists(config, LinkOption.NOFOLLOW_LINKS)) {
            String initial = "cli_auth_credentials_store = 'file'\n";
            if (profile.api()) initial += "model = '" + profile.modelIds().get(0) + "'\n";
            initial += phoneTools(app, runtime);
            Files.write(config, initial.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW);
        }
        if (!Files.isRegularFile(config, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
        builder.environment().put("CODEX_HOME", home.toString());
        builder.environment().put("CODEX_SQLITE_HOME", common.toString());
        // These overrides contain no secrets. The API credential is supplied only to the selected process.
        List<String> args = builder.command();
        args.addAll(List.of("-c", "model_provider='" + profile.providerId() + "'"));
        if (profile.api()) {
            if (profile.direct() != (direct != null)) throw new IOException();
            if (profile.direct()) {
                builder.environment().put("NO_PROXY", "127.0.0.1,localhost");
                builder.environment().put("no_proxy", "127.0.0.1,localhost");
            }
            String url = profile.direct() ? direct.baseUrl() : profile.endpoint();
            String providerName = profile.direct() ? "BPS Direct" : profile.sub2api() ? "Sub2API" : "Native API";
            // Keep hosted tools outside the direct adapter and avoid native fallback for gateway BPS.
            if (profile.bps()) args.addAll(List.of("-c", "web_search='disabled'", "-c", "features.image_generation=false"));
            var mapping = new StringJoiner(",", "{", "}");
            var excluded = new StringJoiner(",", "[", "]");
            excluded.add("'" + KEY_ENV + "'");
            int headerIndex = 0;
            for (var header : ProviderSecrets.checkedHeaders(headers).entrySet()) {
                String variable = HEADER_PREFIX + headerIndex++;
                builder.environment().put(variable, header.getValue());
                mapping.add("'" + header.getKey() + "'='" + variable + "'");
                excluded.add("'" + variable + "'");
            }
            args.addAll(List.of("-c", "model_providers." + profile.providerId()
                    + "={name='" + providerName + "',base_url='" + url + "',env_key='" + KEY_ENV
                    + "',wire_api='responses',requires_openai_auth=false,supports_websockets=false"
                    + (profile.direct() ? ",request_max_retries=0,stream_max_retries=0" : "")
                    + (headerIndex == 0 ? "" : ",env_http_headers=" + mapping) + "}",
                    "-c", "shell_environment_policy.exclude=" + excluded));
        }
    }

    // Use only the two APK-managed tool registrations, never copy another login's config or keys.
    private static String phoneTools(Context app, TermuxRuntime runtime) {
        File share = new File(runtime.environmentRoot, "usr/local/share/codex");
        File tools = new File(app.getFilesDir(), "codex-tools");
        File scripts = new File(share, "plugins/codex-android/scripts");
        File python = new File(runtime.prefix, "bin/python3");
        return server("phone", python, tools, new File(scripts, "phone_relay.py"),
                new File(tools, "phone-bridge.json"), 660)
                + server("codex_android", python, tools, new File(scripts, "server.py"),
                new File(share, "android-bridge.json"), 165);
    }

    private static String server(String name, File python, File cwd, File script, File bridge, int timeout) {
        if (!python.isFile() || !script.isFile() || !cwd.isDirectory()) return "";
        return "\n[mcp_servers." + name + "]\ncommand = '" + python + "'\n"
                + "args = ['-I','-B','" + script + "','" + bridge + "']\n"
                + "cwd = '" + cwd + "'\nenv = {PYTHONDONTWRITEBYTECODE='1'}\n"
                + "startup_timeout_sec = 15\ntool_timeout_sec = " + timeout + "\nenabled = true\n";
    }
}
