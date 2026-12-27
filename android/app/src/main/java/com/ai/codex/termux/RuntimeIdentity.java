package com.ai.codex.termux;

import com.ai.codex.InputStreams;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.json.JSONObject;

/**
 * Small build-time identifier in the signed APK. The installer alone needs all
 * inventory entries. Never trust a receipt to supply a version or expected digest.
 */
record RuntimeIdentity(String version, String manifestSha256, int manifestBytes) {
    static final String SOURCE_ROOT = "/data/data/com.termux/files";
    private static final int HEADER_LIMIT = 4096;
    private static final int INVENTORY_LIMIT = 16 * 1024 * 1024;

    static RuntimeIdentity read(InputStream input) throws Exception {
        byte[] bytes = InputStreams.readNBytes(input, HEADER_LIMIT + 1);
        if (bytes.length > HEADER_LIMIT) throw new IOException("Oversized Termux runtime identity");
        var header = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        validate(header);
        long length = header.getLong("manifestBytes");
        String digest = header.getString("manifestSha256");
        if (length <= 0 || length > INVENTORY_LIMIT || digest.length() != 64)
            throw new IOException("Invalid Termux inventory identity");
        for (int i = 0; i < digest.length(); i++)
            if ("0123456789abcdef".indexOf(digest.charAt(i)) < 0) throw new IOException("Invalid inventory digest");
        return new RuntimeIdentity(header.getString("codexVersion"), digest, (int) length);
    }

    /** Verify the inventory before the first filesystem change of an installation. */
    JSONObject inventory(InputStream input) throws Exception {
        byte[] bytes = InputStreams.readNBytes(input, manifestBytes + 1);
        if (bytes.length != manifestBytes
                || !manifestSha256.equals(hex(MessageDigest.getInstance("SHA-256").digest(bytes))))
            throw new IOException("Termux inventory does not match its signed identity");
        var manifest = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        validate(manifest);
        if (!version.equals(manifest.getString("codexVersion"))) throw new IOException("Termux version mismatch");
        return manifest;
    }

    private static void validate(JSONObject metadata) throws Exception {
        if (!"codex.termux.runtime.v1".equals(metadata.getString("schema"))
                || !"aarch64".equals(metadata.getString("architecture"))
                || !SOURCE_ROOT.equals(metadata.getString("sourceRoot"))
                || !"equal-length-v1".equals(metadata.getString("prefixRelocation"))
                || metadata.getString("codexVersion").isBlank())
            throw new IOException("Unsupported embedded Termux runtime");
    }

    static String hex(byte[] bytes) {
        char[] alphabet = "0123456789abcdef".toCharArray(), value = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            value[i * 2] = alphabet[(bytes[i] & 255) >>> 4];
            value[i * 2 + 1] = alphabet[bytes[i] & 15];
        }
        return new String(value);
    }
}
