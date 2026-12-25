package com.ai.codex.termux;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.junit.Test;

public class PrefixRelocatorTest {
    @Test public void relocatesAcrossArbitraryReadBoundariesWithoutChangingSourceDigest() throws Exception {
        String from = "/data/data/com.termux/files", to = "/data/data/com.ai.ncode/env";
        byte[] prefix = from.getBytes(StandardCharsets.UTF_8);
        for (int block : new int[]{1, 2, 13, 65536}) {
            byte[] data = new byte[131200];
            java.util.Arrays.fill(data, (byte) 'x');
            for (int offset : new int[]{0, 65529, data.length - prefix.length})
                System.arraycopy(prefix, 0, data, offset, prefix.length);
            ByteArrayInputStream input = new ByteArrayInputStream(data) {
                @Override public synchronized int read(byte[] buffer, int offset, int length) {
                    return super.read(buffer, offset, Math.min(block, length));
                }
            };
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            assertEquals(data.length, PrefixRelocator.copy(input, output, from, to, digest));
            assertArrayEquals(new String(data, StandardCharsets.UTF_8).replace(from, to).getBytes(StandardCharsets.UTF_8), output.toByteArray());
            assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(data), digest.digest());
        }
    }

    @Test public void preservesBinaryDataAndPartialMatches() throws Exception {
        byte[] data = new byte[10000];
        new java.util.Random(71).nextBytes(data);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        PrefixRelocator.copy(new ByteArrayInputStream(data), output, "prefix", "target", MessageDigest.getInstance("SHA-256"));
        assertArrayEquals(data, output.toByteArray());
    }

    @Test(expected = java.io.IOException.class) public void refusesElfOffsetChangingRelocation() throws Exception {
        PrefixRelocator.copy(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream(),
                "short", "longer", MessageDigest.getInstance("SHA-256"));
    }
}
