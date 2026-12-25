package com.ai.codex.picker;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class DocumentImportTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private PickPaths paths;
    private File phone;

    @Before public void setup() throws Exception {
        phone = temp.newFolder("phone").getCanonicalFile();
        paths = new PickPaths(temp.newFolder("private"), phone);
    }

    @Test public void realPrimaryPathsAreReusedOnlyWhenAvailable() throws Exception {
        File file = new File(phone, "中文 文档.pdf");
        assertTrue(file.createNewFile());
        assertEquals(file, DocumentImport.primary(paths, "primary:中文 文档.pdf"));
        assertNull(DocumentImport.primary(paths, "primary:gone"));
        assertNull(DocumentImport.primary(paths, "cloud:中文 文档.pdf"));
        assertNull(DocumentImport.primary(new PickPaths(paths.local, null), "primary:中文 文档.pdf"));
    }

    @Test public void refusesAmbiguousPhysicalPathsEvenIfTheTargetIsReadable() throws Exception {
        for (String suffix : List.of("", "a/../abc", ".", "/abs", "nested//file", "a\nb", "a\\b", "a/", ".."))
            assertThrows(IOException.class, () -> DocumentImport.primary(paths, "primary:" + suffix));
        Files.createSymbolicLink(phone.toPath().resolve("app"), paths.local.toPath());
        assertThrows(IOException.class, () -> DocumentImport.primary(paths, "primary:app"));
    }

    @Test public void copiedFolderIsAnOrdinaryProjectAndSurvivesCommit() throws Exception {
        Path folder;
        try (var batch = new DocumentImport(paths)) {
            folder = batch.folder(batch.root(true), "项目 1");
            Path file = batch.file(folder, "说明.md", new ByteArrayInputStream(new byte[]{1, 2, 3}));
            assertEquals("folder", paths.selection("project", List.of(folder.toString())).getJSONObject(0).getString("kind"));
            assertEquals("file", paths.selection("refs", List.of(file.toString())).getJSONObject(0).getString("kind"));
            batch.commit();
        }
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(folder.resolve("说明.md")));
    }

    @Test public void limitsAreForTheWholeBatchAndFailuresCleanUpPartialWrites() throws Exception {
        Path root;
        try (var batch = new DocumentImport(paths, 3)) {
            root = batch.root(false);
            batch.file(root, "first", new ByteArrayInputStream(new byte[]{1, 2}));
            Path parent = root;
            assertThrows(IOException.class, () -> batch.file(parent, "next", new ByteArrayInputStream(new byte[]{3, 4})));
        }
        assertFalse(Files.exists(root));
    }

    @Test public void untrustedDisplayNamesAreNeverTreatedAsPaths() throws Exception {
        try (var batch = new DocumentImport(paths)) {
            Path root = batch.root(false);
            for (String name : List.of("..", "../escape", "/abs", ".", "a/b", "a\\b", "a\0", "中".repeat(86))) {
                assertThrows(IOException.class, () -> batch.folder(root, name));
            }
            assertThrows(IOException.class, () -> batch.folder(phone.toPath(), "outside"));
            Files.writeString(root.resolve("other"), "original");
            assertThrows(IOException.class, () -> batch.file(root, "other", new ByteArrayInputStream(new byte[0])));
            assertEquals("original", Files.readString(root.resolve("other")));
        }
    }
}
