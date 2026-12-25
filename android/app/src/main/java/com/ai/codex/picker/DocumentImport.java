package com.ai.codex.picker;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.UUID;

/** A SAF URI is not a command-line pathname. Produce a private, bounded snapshot when needed. */
final class DocumentImport implements AutoCloseable {
    static final long MAX_BYTES = 256L * 1024 * 1024;
    static final int MAX_ENTRIES = 2000;
    private final PickPaths paths;
    private final ArrayDeque<Path> created = new ArrayDeque<>();
    private final byte[] block = new byte[65536];
    private long remaining;
    private Path root;

    DocumentImport(PickPaths paths) { this(paths, MAX_BYTES); }
    DocumentImport(PickPaths paths, long remaining) {
        this.paths = paths;
        this.remaining = remaining;
    }

    // Only system primary storage is mounted at the identical path in both backends.
    static File primary(PickPaths paths, String documentId) throws IOException {
        if (documentId == null || !documentId.startsWith("primary:")) return null;
        String relative = documentId.substring("primary:".length());
        if (relative.isEmpty() || relative.length() > 4000) throw new IOException("请选择具体的文件或子文件夹");
        for (String segment : relative.split("/", -1)) checkName(segment);
        if (paths.phone == null) return null;
        File file = new File(paths.phone, relative);
        if (!file.getCanonicalFile().equals(file)) throw new IOException("不能引用符号链接");
        try { return paths.checked(file.getPath()); }
        catch (IOException inaccessible) { return null; }
    }

    static String checkName(String name) throws IOException {
        if (name == null || name.isBlank() || name.equals(".") || name.equals("..")
                || name.contains("/") || name.contains("\\") || name.codePoints().anyMatch(Character::isISOControl)
                || name.getBytes(StandardCharsets.UTF_8).length > 255)
            throw new IOException("所选内容包含无效的文件名");
        return name;
    }

    static void checkCanceled() throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("已取消导入");
    }

    Path root(boolean folder) throws IOException {
        if (root != null) return root;
        File parent = paths.directory(paths.local.getPath());
        String type = folder ? "导入-" : ".attachments-";
        root = Files.createDirectory(parent.toPath().resolve(type + UUID.randomUUID().toString().substring(0, 12)));
        created.push(root);
        return root;
    }

    private Path resolve(Path parent, String name) throws IOException {
        checkCanceled();
        if (created.size() > MAX_ENTRIES) throw new IOException("单次最多导入 2000 个文件和目录");
        if (root == null || !parent.startsWith(root) || !parent.toFile().getCanonicalFile().toPath().equals(parent))
            throw new IOException("导入目录已变化");
        Path target = parent.resolve(checkName(name));
        if (target.toString().getBytes(StandardCharsets.UTF_8).length > 4000) throw new IOException("文件路径过长");
        return target;
    }

    Path folder(Path parent, String name) throws IOException {
        Path dir = Files.createDirectory(resolve(parent, name));
        created.push(dir);
        return dir;
    }

    Path file(Path parent, String name, InputStream input) throws IOException {
        if (input == null) throw new IOException("文件服务暂时不可用");
        Path target = resolve(parent, name);
        try (OutputStream out = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            created.push(target);
            for (int n; (n = input.read(block)) >= 0;) {
                checkCanceled();
                if (n > remaining) throw new IOException("单次导入上限为 256 MB，请分批选择或使用手机本地路径");
                remaining -= n;
                out.write(block, 0, n);
            }
        }
        return target;
    }

    boolean copied() { return root != null; }
    void commit() { created.clear(); }

    @Override public void close() {
        while (!created.isEmpty()) {
            Path path = created.pop();
            try {
                if (path.toFile().getCanonicalFile().toPath().equals(path)) Files.deleteIfExists(path);
            } catch (IOException | SecurityException ignored) { /* Keep unrelated files untouched. */ }
        }
    }
}
