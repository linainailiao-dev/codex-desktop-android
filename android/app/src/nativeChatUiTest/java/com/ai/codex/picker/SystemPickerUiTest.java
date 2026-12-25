package com.ai.codex.picker;

import static org.junit.Assert.*;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowContentResolver;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {34, 35}, qualifiers = "zh-rCN-w393dp-h852dp-xxhdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
public class SystemPickerUiTest {
    private static final String STORAGE = "com.android.externalstorage.documents";
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private void verifyLaunch(boolean project, boolean folder) {
        var app = RuntimeEnvironment.getApplication();
        var id = UUID.randomUUID().toString();
        var start = new Intent(app, SystemPickerActivity.class).putExtra("id", id)
                .putExtra("mode", project ? "project" : "refs").putExtra("folder", folder);
        var controller = Robolectric.buildActivity(SystemPickerActivity.class, start).setup();
        try {
            ShadowActivity activity = Shadow.extract(controller.get());
            Intent picker = activity.getNextStartedActivityForResult().intent;
            assertEquals(project || folder ? Intent.ACTION_OPEN_DOCUMENT_TREE : Intent.ACTION_OPEN_DOCUMENT, picker.getAction());
            assertNull(picker.getComponent());
            if (!project && !folder) {
                assertEquals("*/*", picker.getType());
                assertTrue(picker.hasCategory(Intent.CATEGORY_OPENABLE));
                assertTrue(picker.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false));
            }
            activity.receiveResult(picker, Activity.RESULT_CANCELED, null);
            assertTrue(controller.get().isFinishing());
            assertEquals(Activity.RESULT_CANCELED, activity.getResultCode());
            assertEquals(id, activity.getResultIntent().getStringExtra("id"));
        } finally { controller.pause().stop().destroy(); }
    }

    @Test public void referencesUseSystemMultiDocumentSelection() { verifyLaunch(false, false); }
    @Test public void projectsUseSystemTreeSelection() { verifyLaunch(true, false); }
    @Test public void folderReferencesUseSystemTreeSelection() { verifyLaunch(false, true); }

    @Test public void internalEntryRequiresMatchingRequestAndIsNotExported() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        var start = new Intent(app, SystemPickerActivity.class).putExtra("mode", "project").putExtra("id", "bad");
        assertFalse(app.getPackageManager().getActivityInfo(start.getComponent(), 0).exported);
        var controller = Robolectric.buildActivity(SystemPickerActivity.class, start).create();
        assertTrue(controller.get().isFinishing());
        controller.destroy();
    }

    @Test public void multiDocumentSelectionsDeduplicateAndPreserveLocalFiles() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        var paths = new PickPaths(temp.newFolder("private"), temp.newFolder("shared"));
        var first = Files.writeString(paths.phone.toPath().resolve("一.txt"), "a");
        var second = Files.writeString(paths.phone.toPath().resolve("b.pdf"), "b");
        Uri one = DocumentsContract.buildDocumentUri(STORAGE, "primary:一.txt");
        Uri two = DocumentsContract.buildDocumentUri(STORAGE, "primary:b.pdf");
        var clip = ClipData.newRawUri("1", one);
        clip.addItem(new ClipData.Item(two));
        var result = new Intent().setData(one);
        result.setClipData(clip);
        var files = SystemDocuments.selection(result, false);
        assertEquals(List.of(one, two), files);
        var loaded = new SystemDocuments(app, paths, new CancellationSignal()).load(files, false, false, false);
        assertFalse(loaded.copied());
        assertEquals(List.of(first.toString(), second.toString()), loaded.paths());
        assertThrows(IOException.class, () -> SystemDocuments.selection(result, true));
    }

    @Test public void projectsUseWritablePrimaryPathsAndCloudImportsMustBeConfirmed() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        var paths = new PickPaths(temp.newFolder("private"), temp.newFolder("shared"));
        var chosen = Files.createDirectory(paths.phone.toPath().resolve("手机项目"));
        Uri project = DocumentsContract.buildTreeDocumentUri(STORAGE, "primary:手机项目");
        var loader = new SystemDocuments(app, paths, new CancellationSignal());
        var files = SystemDocuments.selection(new Intent().setData(project), true);
        assertEquals(List.of(chosen.toString()), loader.load(files, true, true, false).paths());
        var cloud = DocumentsContract.buildTreeDocumentUri("example.cloud", "folder");
        assertThrows(SystemDocuments.FolderCopyRequired.class, () -> loader.load(List.of(cloud), true, true, false));
        assertThrows(IOException.class, () -> SystemDocuments.selection(new Intent().setData(Uri.fromFile(paths.local)), true));
        assertThrows(IOException.class, () -> SystemDocuments.selection(new Intent().setData(project), false));
        assertArrayEquals(new String[0], paths.local.list());
    }

    private static final class Cloud extends ContentProvider {
        File source;
        boolean invalidName;
        @Override public boolean onCreate() { return true; }
        @Override public Cursor query(Uri uri, String[] columns, String s, String[] args, String sort) {
            var cursor = new MatrixCursor(columns);
            if (!"children".equals(uri.getLastPathSegment())) cursor.addRow(new Object[]{"云端项目"});
            else if ("root".equals(DocumentsContract.getDocumentId(uri))) {
                cursor.addRow(new Object[]{"sub", "子目录", DocumentsContract.Document.MIME_TYPE_DIR});
                if (invalidName) cursor.addRow(new Object[]{"bad", "../escape", "text/plain"});
            } else cursor.addRow(new Object[]{"file", "说明.md", "text/plain"});
            return cursor;
        }
        @Override public String getType(Uri uri) { return "text/plain"; }
        @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
            return ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY);
        }
        @Override public Uri insert(Uri uri, ContentValues values) { throw new AssertionError(); }
        @Override public int delete(Uri uri, String s, String[] args) { throw new AssertionError(); }
        @Override public int update(Uri uri, ContentValues values, String s, String[] args) { throw new AssertionError(); }
    }

    @Test public void remoteTreeBecomesAnIndependentProjectAndBadChildrenRollback() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        var paths = new PickPaths(temp.newFolder("private"), null);
        var provider = new Cloud();
        var info = new ProviderInfo();
        info.authority = "example.cloud";
        provider.attachInfo(app, info);
        provider.source = temp.newFile("original");
        Files.writeString(provider.source.toPath(), "原始内容");
        ShadowContentResolver.registerProviderInternal(info.authority, provider);
        var loader = new SystemDocuments(app, paths, new CancellationSignal());
        var cloud = DocumentsContract.buildTreeDocumentUri(info.authority, "root");
        var imported = loader.load(List.of(cloud), true, true, true);
        assertTrue(imported.copied());
        var folder = paths.directory(imported.paths().get(0)).toPath();
        assertEquals("云端项目", folder.getFileName().toString());
        var target = folder.resolve("子目录/说明.md");
        assertEquals("原始内容", Files.readString(target));
        Files.writeString(target, "本地修改");
        assertEquals("原始内容", Files.readString(provider.source.toPath()));
        provider.invalidName = true;
        var retry = new SystemDocuments(app, paths, new CancellationSignal());
        assertThrows(IOException.class, () -> retry.load(List.of(cloud), true, true, true));
        assertEquals(1, paths.local.list().length);
        assertEquals("本地修改", Files.readString(target));
    }

    @Test public void codexConfigurationRootCannotAccidentallyBecomeAnImportedProject() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        var paths = new PickPaths(temp.newFolder("private"), null);
        var config = DocumentsContract.buildTreeDocumentUri(app.getPackageName() + ".documents", "codex:epoch:");
        var loader = new SystemDocuments(app, paths, new CancellationSignal());
        IOException failure = assertThrows(IOException.class, () -> loader.load(List.of(config), true, true, true));
        assertTrue(failure.getMessage().contains("登录凭据"));
        assertArrayEquals(new String[0], paths.local.list());
    }
}
