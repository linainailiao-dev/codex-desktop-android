package com.ai.codex.install;

import java.nio.file.Files;
import java.nio.file.Path;

/** Local test executables. This never changes a guest command or production environment. */
final class HostPrograms {
    private HostPrograms() {}

    static String python() {
        String prefix = System.getenv("PREFIX");
        if (prefix != null && !prefix.isBlank()) {
            Path bin = Path.of(prefix, "bin", "python3");
            if (bin.isAbsolute() && Files.isExecutable(bin)) return bin.toString();
        }
        return "/usr/bin/python3";
    }

    static String env() {
        return Files.isExecutable(Path.of("/usr/bin/env")) ? "/usr/bin/env" : "/system/bin/env";
    }
}
