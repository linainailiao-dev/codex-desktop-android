package com.ai.codex.nativechat;

import com.ai.codex.nativechat.timeline.Timeline;
import com.ai.codex.nativechat.transport.AppServer;
import com.ai.codex.nativechat.transport.Protocol;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/** Exercises the production stdio transport and reducer with a temporary CLI home. */
public final class NativeChatProbe implements AutoCloseable {
    private final LinkedBlockingQueue<String> inbox = new LinkedBlockingQueue<>();
    private final AppServer server;
    private final ChatSession session;
    private boolean sawStream;

    private NativeChatProbe(File root, String executable) throws Exception {
        String cwd = new File(root, "project").getCanonicalPath();
        String home = new File(root, "home").getCanonicalPath();
        ProcessBuilder builder = new ProcessBuilder(executable, "app-server", "--stdio").directory(new File(cwd));
        if (new File("/system/bin/linker64").isFile()) builder.command().add(0, "/system/bin/linker64");
        Map<String,String> env = builder.environment();
        env.keySet().removeIf(k -> !k.matches("PATH|PREFIX|TERMUX_.*|LD_.*|ANDROID_.*|LANG|CODEX_TERMUX_(PREFIX|PRELOAD)"));
        env.put("HOME", home);
        env.put("CODEX_HOME", home + "/.codex");
        env.put("TMPDIR", root + "/tmp");
        env.put("HTTP_PROXY", "http://127.0.0.1:1");
        env.put("HTTPS_PROXY", "http://127.0.0.1:1");
        env.put("NO_PROXY", "127.0.0.1,localhost");
        env.put("CODEX_TERMUX", "1");
        env.put("CODEX_TERMUX_WORKSPACE", cwd);
        if (env.containsKey("PREFIX")) env.put("SHELL", env.get("PREFIX") + "/bin/bash");
        server = new AppServer(builder.start(), inbox::add, () -> inbox.add("EOF"));
        session = new ChatSession("/data/data/com.ai.ncode/env/usr", cwd, p -> {
            if (!p.equals(cwd)) throw new java.io.IOException();
            return p;
        }, server::send, System::currentTimeMillis);
        server.start();
        session.connect();
    }

    private ChatSession.State await(String action, Predicate<ChatSession.State> ready) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(35);
        for (;;) {
            ChatSession.State state = session.state();
            if (!state.message().isEmpty()) throw new AssertionError(action + " failed: " + state.message());
            if (ready.test(state)) return state;
            if (System.nanoTime() >= deadline)
                throw new AssertionError(action + " timed out in " + state.phase() + ", rows=" + state.rows().size());
            String line = inbox.poll(1, TimeUnit.SECONDS);
            if (line == null) continue;
            if (line.equals("EOF")) throw new AssertionError("Unexpected CLI exit during " + action);
            if (Boolean.getBoolean("probe.verbose")) {
                var frame = new org.json.JSONObject(line);
                if (frame.optString("method").matches("(item|turn)/.*|error"))
                    System.out.println(Protocol.limit(line, 360));
            }
            if (line.contains("item/agentMessage/delta")) sawStream = true;
            session.receive(line);
        }
    }

    @Override public void close() { server.close(); }

    private static boolean matchesFixture(UserRequest request, File root) throws Exception {
        if (request == null || request.type != UserRequest.Type.COMMAND || !request.actionable) return false;
        String cwd = new File(root, "project").getCanonicalPath();
        String prefix = "Local confirmation test\n\n目录  " + cwd + "\n\n";
        String script = "printf 'native-codex-ok' > '原生测试.txt'";
        for (String shell : List.of("/bin/sh", "/system/bin/sh", "/bin/bash", "/usr/bin/bash",
                System.getenv("PREFIX") + "/bin/bash")) {
            if (request.details.equals(prefix + shell + " -lc \"" + script + "\"")) return true;
        }
        return false;
    }

    private static boolean initialized(ChatSession.State state) {
        return state.ready() && !state.loadingHistory() && !state.projects().loading()
                && state.settings().editable() && state.account().loaded();
    }

    private void changeAccess(ChatAccess.Mode target) throws Exception {
        ChatSession.State before = session.state();
        if (before.threadId().isEmpty() || !before.ready()) throw new AssertionError("Expected idle thread");
        session.selectAccess(before.threadId(), before.cwd(), before.access(), target);
        ChatSession.State confirmed = await("change access to " + target, ChatSession.State::ready);
        if (confirmed.access().current() != target || !confirmed.threadId().equals(before.threadId()))
            throw new AssertionError("Wrong permission confirmation: " + confirmed.access().current());
    }

    private static void accounts(File sandbox, String cli) throws Exception {
        try (NativeChatProbe test = new NativeChatProbe(sandbox, cli)) {
            var initial = test.await("account/read", NativeChatProbe::initialized);
            if (!initial.account().required() || initial.account().signedIn()) throw new AssertionError("Expected empty account");
            test.session.account.begin("apiKey", "sk-synthetic-local-test-" + java.util.UUID.randomUUID(), initial.settings());
            test.await("synthetic login", s -> "apiKey".equals(s.account().type()) && !s.account().busy());
        }
        try (NativeChatProbe second = new NativeChatProbe(sandbox, cli)) {
            var loaded = second.await("account restart", NativeChatProbe::initialized);
            if (!"apiKey".equals(loaded.account().type())) throw new AssertionError("API key login not restored");
            second.session.account.logout();
            second.await("logout", s -> !s.account().busy() && !s.account().signedIn());
            System.out.println("PASS  isolated synthetic API key, CLI credential reload and logout");
        }
    }

    public static void main(String[] args) throws Exception {
        File root = new File(args[0]).getCanonicalFile();
        accounts(new File(root, "auth-test"), args[1]);
        String id, projectId;
        try (NativeChatProbe first = new NativeChatProbe(root, args[1])) {
            var initial = first.await("initialize", NativeChatProbe::initialized);
            first.session.addProject(initial.cwd(), "临时原生项目");
            var project = first.await("project creation", s -> initialized(s) && !s.projectId().isEmpty());
            projectId = project.projectId();
            first.session.catalog.rename(project.projects().find(projectId), "中文测试项目");
            first.await("project rename", s -> initialized(s) && "中文测试项目".equals(s.projectName()));
            System.out.println("PASS  project/create, project/update and project/list");
            first.session.settings.prompt(initial.settings().version(), "NATIVE_CUSTOM_PROMPT_FIXTURE");
            first.await("prompt", s -> s.settings().editable()
                    && "NATIVE_CUSTOM_PROMPT_FIXTURE".equals(s.settings().get(ChatSettings.PROMPT)));
            first.session.loadModels();
            ChatSession.State catalog = first.await("model/list", s -> !s.loadingModels());
            if (catalog.models().stream().noneMatch(m -> !m.id().isBlank()))
                throw new AssertionError("Empty model list");
            var chosen = catalog.models().stream().filter(m -> "gpt-6.1-sol".equals(m.id())).findFirst().orElseThrow();
            first.session.saveModel(catalog.settings().version(), chosen.id(), "high");
            first.await("model settings", s -> s.settings().editable() && "high".equals(s.settings().get(ChatSettings.EFFORT)));
            System.out.println("PASS  model/list, user config version, instructions, model and reasoning");
            first.session.selectAccess("", initial.cwd(), initial.access(), ChatAccess.Mode.READ_ONLY);
            first.session.submit("d1", "请回答中文 ✓");
            ChatSession.State state = first.await("first reply", s -> s.ready() && !s.loadingHistory());
            if (!first.sawStream || !"d1".equals(state.acceptedDraft()) || !state.rows().stream()
                    .filter(r -> !r.key().startsWith("usage/")).map(Timeline.Row::text).toList().equals(List.of("请回答中文 ✓", "你好，原生 Codex！")))
                throw new AssertionError("Wrong streamed transcript " + state.rows());
            id = state.threadId();
            if (state.access().current() != ChatAccess.Mode.READ_ONLY)
                throw new AssertionError("New thread ignored the selected access mode");
            if (!projectId.equals(state.projectId()) || !"high".equals(state.effort()))
                throw new AssertionError("New conversation lost project or configured reasoning");
            System.out.println("PASS  initialize, thread/start, turn/start, Unicode deltas, completion");
        }
        try (NativeChatProbe next = new NativeChatProbe(root, args[1])) {
            ChatSession.State state = next.await("history", NativeChatProbe::initialized);
            ChatSession.ThreadInfo item = state.history().stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow();
            if (!projectId.equals(item.projectId()) || state.projects().find(projectId) == null
                    || !state.settings().get(ChatSettings.PROMPT).equals("NATIVE_CUSTOM_PROMPT_FIXTURE"))
                throw new AssertionError("Restart lost project or custom prompt");
            next.session.resume(item);
            state = next.await("resume", ChatSession.State::ready);
            if (!id.equals(state.threadId()) || state.rows().stream().filter(r -> !r.key().startsWith("usage/")).count() != 2
                    || !"你好，原生 Codex！".equals(state.rows().get(1).text()))
                throw new AssertionError("Wrong resumed transcript " + state.rows());
            System.out.println("PASS  restart, thread/list, thread/resume, thread/turns/list");
            // Exchange settings on the idle test thread. No tools or turns run with elevated permissions.
            var config = new File(root, "home/.codex/config.toml").toPath();
            String original = java.nio.file.Files.readString(config);
            for (var mode : List.of(ChatAccess.Mode.AUTO, ChatAccess.Mode.READ_ONLY, ChatAccess.Mode.FULL, ChatAccess.Mode.ASK))
                next.changeAccess(mode);
            if (!original.equals(java.nio.file.Files.readString(config))) throw new AssertionError("Changed the user layer");
            System.out.println("PASS  read-only draft, live permission changes, original config preserved");
            next.session.submit("d2", "INTERRUPT_FIXTURE");
            next.await("second reply", s -> s.phase() == ChatSession.Phase.RUNNING
                    && s.rows().stream().anyMatch(r -> r.text().contains("正在等待")));
            next.session.stop();
            state = next.await("interrupt", ChatSession.State::ready);
            if (state.rows().stream().noneMatch(r -> r.text().equals("已停止生成")))
                throw new AssertionError("Missing interruption receipt");
            System.out.println("PASS  turn/interrupt, terminal notification");
            next.session.submit("d3", "APPROVAL_FIXTURE");
            state = next.await("approval", s -> s.prompt() != null || s.ready());
            if (state.prompt() == null || state.prompt().type != UserRequest.Type.COMMAND
                    || !state.prompt().details.contains("approval_fixture"))
                throw new AssertionError("Missing user approval: " + state.rows());
            next.session.answer(state.prompt(), false, List.of());
            state = next.await("approval declined", ChatSession.State::ready);
            if (state.rows().stream().noneMatch(row -> row.kind() == Timeline.Kind.TOOL
                    && row.title().contains("已拒绝") && row.text().contains("approval_fixture")))
                throw new AssertionError("Missing rejection status " + state.rows());
            System.out.println("PASS  real command approval request, explicit decline, completion");
            next.session.submit("switch", "MODE_SWITCH_FIXTURE");
            state = next.await("mode switch approval", s -> s.prompt() != null || s.ready());
            if (state.prompt() == null || !state.prompt().details.contains("switch_fixture"))
                throw new AssertionError("Missing permission-change fixture");
            next.session.selectAccess(id, state.cwd(), state.access(), ChatAccess.Mode.READ_ONLY);
            var stopping = next.session.state();
            if (stopping.prompt() != null || stopping.phase() != ChatSession.Phase.STOPPING
                    || stopping.access().queued() != ChatAccess.Mode.READ_ONLY)
                throw new AssertionError("Permission restart did not retire old approval");
            state = next.await("permission continuation", s -> s.ready() && s.acceptedDraft().startsWith("permission-"));
            if (!state.threadId().equals(id) || state.access().current() != ChatAccess.Mode.READ_ONLY
                    || state.rows().stream().noneMatch(r -> r.text().equals("已停止上一轮以切换权限")))
                throw new AssertionError("Missing read-only continuation");
            next.changeAccess(ChatAccess.Mode.ASK);
            System.out.println("PASS  permission change retires pending approval and resumes in read-only mode");
            next.session.submit("d4", "WRITE_FIXTURE");
            state = next.await("write request", s -> s.prompt() != null || s.ready());
            UserRequest request = state.prompt();
            if (!matchesFixture(request, root))
                throw new AssertionError("Unexpected fixture command. No approval sent.");
            next.session.answer(request, true, List.of());
            state = next.await("local file", ChatSession.State::ready);
            if (state.rows().stream().noneMatch(row -> row.kind() == Timeline.Kind.TOOL
                    && row.title().contains("退出码 0") && row.text().contains("原生测试.txt")))
                throw new AssertionError("Missing command receipt " + state.rows());
            System.out.println("PASS  single-use command approval in temporary project, exit code 0");
        }
    }
}
