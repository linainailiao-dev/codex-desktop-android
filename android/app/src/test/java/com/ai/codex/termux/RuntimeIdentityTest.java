package com.ai.codex.termux;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.json.JSONObject;
import org.junit.Test;

public class RuntimeIdentityTest {
    private static JSONObject metadata() throws Exception {
        return new JSONObject().put("schema", "codex.termux.runtime.v1").put("architecture", "aarch64")
                .put("sourceRoot", RuntimeIdentity.SOURCE_ROOT).put("prefixRelocation", "equal-length-v1")
                .put("codexVersion", "fixture");
    }

    private static RuntimeIdentity identity(byte[] manifest) throws Exception {
        var header = metadata().put("manifestBytes", manifest.length)
                .put("manifestSha256", RuntimeIdentity.hex(MessageDigest.getInstance("SHA-256").digest(manifest)));
        return RuntimeIdentity.read(new ByteArrayInputStream(header.toString().getBytes(StandardCharsets.UTF_8)));
    }

    @Test public void installerRejectsSubstitutionTruncationAndTrailingData() throws Exception {
        byte[] contents = metadata().toString().getBytes(StandardCharsets.UTF_8);
        var id = identity(contents);
        assertEquals("fixture", id.inventory(new ByteArrayInputStream(contents)).getString("codexVersion"));
        assertThrows(IOException.class, () -> id.inventory(new ByteArrayInputStream(new byte[contents.length])));
        assertThrows(IOException.class, () -> id.inventory(new ByteArrayInputStream(contents, 0, contents.length - 1)));
        assertThrows(IOException.class, () -> id.inventory(new ByteArrayInputStream(java.util.Arrays.copyOf(contents, contents.length + 1))));
    }

    @Test public void rejectsUnsupportedPayloadEvenIfDigestMatches() throws Exception {
        var data = metadata().put("architecture", "unknown").toString().getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> identity(data).inventory(new ByteArrayInputStream(data)));
        assertThrows(IOException.class, () -> RuntimeIdentity.read(new ByteArrayInputStream(new byte[4097])));
    }
}
