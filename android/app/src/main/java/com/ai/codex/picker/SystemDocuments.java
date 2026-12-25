package com.ai.codex.picker;

import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Process;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Resolve only URIs from the Android document picker, while its temporary grants are live. */
final class SystemDocuments {
    private static final String STORAGE = "com.android.externalstorage.documents";
    private final Context app;
    private final ContentResolver resolver;
    private final PickPaths paths;
    private final CancellationSignal cancel;
    private final Set<String> visited = new HashSet<>();
    record Result(ArrayList<String> paths, boolean copied) { }

    static final class FolderCopyRequired extends IOException {
        final boolean primary;
        FolderCopyRequired(boolean primary) { this.primary = primary; }
    }

    SystemDocuments(Context app, PickPaths paths, CancellationSignal cancel) {
        this.app = app;
        this.paths = paths;
        this.cancel = cancel;
        resolver = app.getContentResolver();
    }

    static Intent request(boolean folder) {
        if (folder) return new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        return new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    static ArrayList<Uri> selection(Intent data, boolean folder) throws IOException {
        LinkedHashSet<Uri> result = new LinkedHashSet<>();
        if (data.getData() != null) result.add(data.getData());
        ClipData clip = data.getClipData();
        if (clip != null) {
            if (clip.getItemCount() > PickPaths.LIMIT) throw new IOException("一次最多选择 64 个文件");
            for (int i = 0; i < clip.getItemCount(); i++) result.add(clip.getItemAt(i).getUri());
        }
        if (result.isEmpty() || result.size() > PickPaths.LIMIT || (folder && result.size() != 1))
            throw new IOException("请选择一个文件夹或最多 64 个文件");
        for (Uri uri : result) {
            if (uri == null || !"content".equals(uri.getScheme()) || uri.getAuthority() == null || uri.getAuthority().isBlank()
                    || uri.toString().length() > 8192 || DocumentsContract.isTreeUri(uri) != folder)
                throw new IOException("系统返回了不可用的文件地址");
        }
        return new ArrayList<>(result);
    }

    Result load(List<Uri> uris, boolean folder, boolean project, boolean copyFolder) throws Exception {
        ArrayList<String> selected = new ArrayList<>();
        try (DocumentImport batch = new DocumentImport(paths)) {
            for (Uri uri : uris) {
                cancel.throwIfCanceled();
                boolean storage = STORAGE.equals(uri.getAuthority());
                String id = folder ? DocumentsContract.getTreeDocumentId(uri) : null;
                if (!folder && storage) {
                    try { id = DocumentsContract.getDocumentId(uri); }
                    catch (IllegalArgumentException notDocument) { /* Use the granted stream below. */ }
                }
                boolean settings = (app.getPackageName() + ".documents").equals(uri.getHost())
                        || "com.ai.codex.documents".equals(uri.getHost());
                if (settings && folder && id.startsWith("codex:") && id.endsWith(":"))
                    throw new IOException("此目录包含登录凭据。请改选项目文件夹或配置目录内的具体文件。");
                File actual = storage ? DocumentImport.primary(paths, id) : null;
                if (actual != null && actual.isDirectory() == folder && (!project || actual.canWrite())) {
                    selected.add(actual.getPath());
                } else if (folder) {
                    if (!copyFolder) throw new FolderCopyRequired(storage && id.startsWith("primary:") && paths.phone == null);
                    Uri root = DocumentsContract.buildDocumentUriUsingTree(uri, id);
                    Path local = batch.folder(batch.root(true), name(root, "项目"));
                    children(batch, uri, id, local, 0);
                    selected.add(local.toString());
                } else {
                    // Some system pickers return a MediaStore or vendor content URI. Such a
                    // selection must carry its own read grant, even if the app has other permissions.
                    if (!DocumentsContract.isDocumentUri(app, uri)
                            && app.checkUriPermission(uri, Process.myPid(), Process.myUid(),
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED)
                        throw new IOException("未获得所选文件的读取权限，请重新选择。");
                    String fileName = name(uri, "文件");
                    if (settings && "auth.json".equalsIgnoreCase(fileName))
                        throw new IOException("不能将 Codex 登录凭据作为聊天附件导入。");
                    Path parent = batch.root(false);
                    if (uris.size() > 1) parent = batch.folder(parent, Integer.toString(selected.size() + 1));
                    selected.add(copyFile(batch, uri, parent, fileName).toString());
                }
            }
            paths.selection(project ? "project" : "refs", selected);
            DocumentImport.checkCanceled();
            cancel.throwIfCanceled();
            batch.commit();
            return new Result(selected, batch.copied());
        }
    }

    private String name(Uri uri, String fallback) throws IOException {
        try (Cursor c = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null, cancel)) {
            if (c == null || !c.moveToFirst()) return fallback;
            int column = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
            if (column < 0 || c.isNull(column)) return fallback;
            return DocumentImport.checkName(c.getString(column));
        }
    }

    private Path copyFile(DocumentImport batch, Uri uri, Path parent, String name) throws IOException {
        try (AssetFileDescriptor asset = resolver.openAssetFileDescriptor(uri, "r", cancel)) {
            if (asset == null) throw new IOException("文件提供程序未返回内容");
            try (InputStream in = asset.createInputStream()) {
                return batch.file(parent, name, in);
            }
        }
    }

    private void children(DocumentImport batch, Uri tree, String id, Path parent, int depth) throws IOException {
        if (depth > 32 || !visited.add(id)) throw new IOException("文件夹嵌套过深或包含循环引用");
        Uri list = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id);
        String[] columns = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE};
        try (Cursor rows = resolver.query(list, columns, null, null, null, cancel)) {
            if (rows == null || rows.getExtras().getBoolean(DocumentsContract.EXTRA_LOADING)
                    || rows.getExtras().containsKey(DocumentsContract.EXTRA_ERROR))
                throw new IOException("目录暂时不可用，请等待文件同步完成再试");
            while (rows.moveToNext()) {
                cancel.throwIfCanceled();
                String child = rows.getString(0);
                String display = DocumentImport.checkName(rows.getString(1));
                if (child == null || child.isEmpty()) throw new IOException("无法识别子文件");
                if (Document.MIME_TYPE_DIR.equals(rows.getString(2)))
                    children(batch, tree, child, batch.folder(parent, display), depth + 1);
                else copyFile(batch, DocumentsContract.buildDocumentUriUsingTree(tree, child), parent, display);
            }
        }
    }
}
