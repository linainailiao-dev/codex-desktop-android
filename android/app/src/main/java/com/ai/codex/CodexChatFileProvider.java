package com.ai.codex;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import java.io.File;
import java.io.FileNotFoundException;
import java.util.ArrayList;
import java.util.Locale;

/** A read-only, single-file grant for an explicit tap on a chat attachment. */
public final class CodexChatFileProvider extends ContentProvider {
    private static final String PHONE = "/phone/", PROJECTS = "/projects/";
    private static final String SHARED = "/storage/emulated/0/";

    private static File projects(Context context) { return new File(context.getFilesDir(), "projects"); }

    public static Uri prepare(Context context, String path) throws Exception {
        String target;
        if (path.startsWith(SHARED)) target = PHONE + path.substring(SHARED.length());
        else if (path.startsWith("/sdcard/")) target = PHONE + path.substring("/sdcard/".length());
        else {
            String local = projects(context).getPath() + "/";
            String alias = "/data/data/" + context.getPackageName() + "/files/projects/";
            if (path.startsWith(local)) target = PROJECTS + path.substring(local.length());
            else if (path.startsWith(alias)) target = PROJECTS + path.substring(alias.length());
            else throw new SecurityException();
        }
        Uri uri = new Uri.Builder().scheme("content").authority(context.getPackageName() + ".attachments")
                .path(target).build();
        try (var ignored = open(context, uri)) { return uri; }
    }

    /** The browser can filter a name without opening the file or granting access. */
    public static boolean visible(String path) {
        try {
            checkName(path);
            return true;
        } catch (IllegalArgumentException | SecurityException denied) {
            return false;
        }
    }

    private static void checkName(String path) {
        DeviceFilePolicy.checkComponents(path);
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.contains("/android/data/") || lower.contains("/android/obb/")
                || lower.endsWith("/android/data") || lower.endsWith("/android/obb")
                || path.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT))
            throw new SecurityException();
        for (String part : lower.split("/")) {
            if (part.equals("signing") || part.equals("storepass") || part.equals("auth.json")
                    || part.equals(".git") || part.equals(".env") || part.startsWith(".env.")
                    || part.endsWith(".key") || part.endsWith(".pem") || part.endsWith(".p12")
                    || part.endsWith(".pfx") || part.endsWith(".jks") || part.endsWith(".keystore"))
                throw new SecurityException();
        }
    }

    private static ParcelFileDescriptor open(Context context, Uri uri) throws Exception {
        String path = uri.getPath();
        checkName(path);
        ParcelFileDescriptor input;
        if (path.startsWith(PHONE)) input = CodexDeviceSharedFiles.openInput(SHARED + path.substring(PHONE.length()));
        else if (path.startsWith(PROJECTS))
            input = CodexDeviceSharedFiles.openProjectInput(projects(context), path.substring(PROJECTS.length()));
        else throw new SecurityException();
        try {
            CodexDeviceSharedFiles.size(input); // Reject directories, FIFOs and non-regular files.
            return input;
        } catch (Exception invalid) {
            input.close();
            throw invalid;
        }
    }

    public static String mime(String name) {
        String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        return switch (ext) {
            case "apk" -> CodexApkProvider.MIME_TYPE;
            case "md", "markdown", "log", "java", "kt", "py", "rs", "sh", "yaml", "yml", "toml" -> "text/plain";
            default -> {
                String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                yield type == null ? "application/octet-stream" : type;
            }
        };
    }

    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) { return mime(String.valueOf(uri.getLastPathSegment())); }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("read_only");
        try { return open(getContext(), uri); }
        catch (Exception unavailable) { throw new FileNotFoundException("attachment_unavailable"); }
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        if (projection == null) projection = new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        var columns = new ArrayList<String>();
        for (String col : projection) {
            if (OpenableColumns.DISPLAY_NAME.equals(col) || OpenableColumns.SIZE.equals(col)) columns.add(col);
        }
        var result = new MatrixCursor(columns.toArray(new String[0]), 1);
        try (var input = openFile(uri, "r")) {
            long size = CodexDeviceSharedFiles.size(input);
            var row = result.newRow();
            for (String col : columns) row.add(OpenableColumns.DISPLAY_NAME.equals(col) ? uri.getLastPathSegment() : size);
        } catch (Exception unavailable) { /* The file may have moved since the tap. */ }
        return result;
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String where, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String where, String[] args) { throw new UnsupportedOperationException(); }
}
