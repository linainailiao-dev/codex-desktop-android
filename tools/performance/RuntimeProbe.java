package com.ai.codex.termux;

import java.io.File;
import java.io.FileInputStream;

/** Read the actual signed build metadata on every invocation. */
public final class RuntimeProbe {
    public static long read(File folder) {
        try (var input = new FileInputStream(new File(folder, "identity.json"))) {
            var identity = RuntimeIdentity.read(input);
            return identity.version().hashCode() * 31L + identity.manifestSha256().hashCode();
        } catch (Exception failure) { throw new IllegalStateException(failure); }
    }
}
