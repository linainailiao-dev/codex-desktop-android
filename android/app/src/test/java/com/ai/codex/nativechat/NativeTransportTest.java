package com.ai.codex.nativechat;

import com.ai.codex.nativechat.transport.AppServer;
import com.ai.codex.nativechat.transport.Protocol;

import static org.junit.Assert.*;

import com.ai.codex.RuntimeLease;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class NativeTransportTest {
    @Rule public final TemporaryFolder tmp = new TemporaryFolder();

    @Test public void framesSupportUtf8ButRejectTruncatedAndOversizedMessages() throws Exception {
        var frames = new ArrayList<String>();
        var input = new ByteArrayInputStream("中文\n\n{}\n".getBytes(StandardCharsets.UTF_8));
        AppServer.readFrames(input, 6, frames::add);
        assertEquals(List.of("中文", "{}"), frames);
        for (String raw : List.of("{}", "123\n")) {
            var invalid = new ByteArrayInputStream(raw.getBytes(StandardCharsets.UTF_8));
            assertThrows(IOException.class, () -> AppServer.readFrames(invalid, 2, frames::add));
        }
    }

    @Test public void longHistoryFramesKeepSplitUnicodeIntactAndApplyBoundAcrossChunks() throws Exception {
        String row = "x".repeat(32767) + "原生".repeat(27000);
        byte[] bytes = (row + "\n{}\n").getBytes(StandardCharsets.UTF_8);
        var frames = new ArrayList<String>();
        AppServer.readFrames(new ByteArrayInputStream(bytes), bytes.length - 4, frames::add);
        assertEquals(List.of(row, "{}"), frames);
        assertThrows(IOException.class, () -> AppServer.readFrames(new ByteArrayInputStream(bytes),
                bytes.length - 5, frames::add));
        assertEquals(2, frames.size());
    }

    public static final class OtherProcess {
        public static void main(String[] args) throws IOException {
            try (RuntimeLease lease = RuntimeLease.acquire(new File(args[0]))) {
                if ((lease != null) != Boolean.parseBoolean(args[1])) throw new AssertionError();
            }
        }
    }

    private void checkOtherProcess(File directory, boolean expected) throws Exception {
        String java = new File(System.getProperty("java.home"), "bin/java").getAbsolutePath();
        String classpath = new File(OtherProcess.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                + File.pathSeparator + new File(RuntimeLease.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Process child = new ProcessBuilder(java, "-cp", classpath,
                OtherProcess.class.getName(), directory.getPath(), String.valueOf(expected)).inheritIO().start();
        try {
            assertTrue(child.waitFor(15, TimeUnit.SECONDS));
            assertEquals(0, child.exitValue());
        } finally { if (child.isAlive()) child.destroyForcibly(); }
    }

    @Test public void desktopAndNativeProcessesAreMutuallyExclusiveUntilCleanup() throws Exception {
        File dir = tmp.newFolder();
        try (RuntimeLease held = RuntimeLease.acquire(dir)) {
            assertNotNull(held);
            checkOtherProcess(dir, false);
        }
        checkOtherProcess(dir, true);
    }

    @Test public void lockedRuntimeRejectsSecondOwnerAndStaleCloseDoesNotReleaseNewOwner() throws Exception {
        File dir = tmp.newFolder();
        RuntimeLease first = RuntimeLease.acquire(dir);
        assertNotNull(first);
        try { assertNull(RuntimeLease.acquire(dir)); }
        finally { first.close(); }
        try (RuntimeLease next = RuntimeLease.acquire(dir)) {
            assertNotNull(next);
            first.close();
            assertNull(RuntimeLease.acquire(dir));
        }
    }

    @Test public void readOnlyConversationCannotSilentlyGrantLongCommandsOrMissingDiffs() {
        UserRequest command = UserRequest.parse(3, "item/commandExecution/requestApproval",
                Protocol.object("command", "x".repeat(50_000)), "");
        assertFalse(command.actionable);
        assertEquals("decline", command.result(true, List.of()).optString("decision"));
        UserRequest files = UserRequest.parse(4, "item/fileChange/requestApproval", Protocol.object(), "");
        assertFalse(files.actionable);
        assertEquals("decline", files.result(true, List.of()).optString("decision"));
    }

    @Test public void questionIdsArePreservedIncludingFreeText() throws Exception {
        UserRequest questions = UserRequest.parse("q", "item/tool/requestUserInput",
                Protocol.object("questions", new org.json.JSONArray()
                        .put(Protocol.object("id", "first", "question", "名称"))
                        .put(Protocol.object("id", "second", "question", "其他"))), "");
        var result = questions.result(true, List.of("项目", "补充")).getJSONObject("answers");
        assertEquals("项目", result.getJSONObject("first").getJSONArray("answers").getString(0));
        assertEquals("补充", result.getJSONObject("second").getJSONArray("answers").getString(0));
    }
}
