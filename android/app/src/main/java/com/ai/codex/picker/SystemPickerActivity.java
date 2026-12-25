package com.ai.codex.picker;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.widget.Toast;
import java.io.IOException;
import java.util.ArrayList;

/** Internal bridge shared by the desktop and native chat. Never pass a content: URI to the CLI. */
public final class SystemPickerActivity extends Activity {
    private static final int DOCUMENTS = 701, LOCAL = 702, ACCESS = 703;
    private String id;
    private boolean folder, project, shared, nativeChat;
    private ArrayList<Uri> selected;
    private AlertDialog dialog;
    private CancellationSignal cancel;
    private Thread worker;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setFinishOnTouchOutside(false);
        Intent start = getIntent();
        id = start.getStringExtra("id");
        project = "project".equals(start.getStringExtra("mode"));
        if (!PickerWire.validId(id) || (!project && !"refs".equals(start.getStringExtra("mode")))) {
            finish();
            return;
        }
        folder = project || start.getBooleanExtra("folder", false);
        shared = start.getBooleanExtra("shared", false);
        nativeChat = start.getBooleanExtra("nativeChat", false);
        setResult(RESULT_CANCELED, new Intent().putExtra("id", id));
        if (state == null) {
            launch();
        } else {
            selected = state.getParcelableArrayList("selection");
            if (state.getBoolean("retry")) error("选择已中断，请重新选择。");
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("retry", worker != null || dialog != null && dialog.isShowing());
        if (selected != null && selected.size() == 1) state.putParcelableArrayList("selection", selected);
    }

    private void launch() {
        selected = null;
        Intent picker = SystemDocuments.request(folder);
        String start = getIntent().getStringExtra("start");
        String primary = Environment.getExternalStorageDirectory().getPath() + "/";
        if (shared && start != null && start.startsWith(primary) && !start.contains("/../")) {
            Uri initial = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",
                    "primary:" + start.substring(primary.length()));
            picker.putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial);
        }
        try { startActivityForResult(picker, DOCUMENTS); }
        catch (RuntimeException unavailable) { error("手机没有可用的系统文件选择器，可以从应用内选择。"); }
    }

    private void local() {
        startActivityForResult(new Intent(this, NativePickerActivity.class).putExtra("id", id)
                .putExtra("mode", project ? "project" : "refs").putExtra("shared", shared)
                .putExtra("start", getIntent().getStringExtra("start")), LOCAL);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == ACCESS) {
            if (selected != null && PickerStorage.phoneRoot(this) != null) load(false);
            else error("未获得本地路径访问权限，请重新选择或导入副本。");
            return;
        }
        if (result != RESULT_OK || data == null) { finish(); return; }
        if (request == LOCAL) {
            if (id.equals(data.getStringExtra("id")))
                complete(data.getStringArrayListExtra("paths"), data.getBooleanArrayExtra("folders"));
            else finish();
            return;
        }
        if (request != DOCUMENTS) return;
        try {
            selected = SystemDocuments.selection(data, folder);
            load(false);
        } catch (IOException invalid) { error(invalid.getMessage()); }
        catch (RuntimeException invalid) { error("系统未能返回可用的选择结果。"); }
    }

    private void load(boolean snapshot) {
        CancellationSignal signal = new CancellationSignal();
        cancel = signal;
        var app = getApplicationContext();
        var uris = selected;
        dialog = prompt(snapshot ? "正在导入副本…" : "正在打开所选内容…")
                .setNegativeButton("取消", (d, i) -> finish()).create();
        dialog.setCanceledOnTouchOutside(false);
        // Local paths resolve in a few milliseconds. Avoid a flashing progress window.
        getWindow().getDecorView().postDelayed(() -> {
            if (active(signal)) dialog.show();
        }, 220);
        worker = new Thread(() -> {
            try {
                var docs = new SystemDocuments(app, PickerStorage.paths(app, shared), signal);
                var result = docs.load(uris, folder, project, snapshot);
                done(signal, () -> {
                    if (result.copied()) Toast.makeText(this, "已导入应用内副本，修改不会同步回原位置", Toast.LENGTH_LONG).show();
                    boolean[] folders = new boolean[result.paths().size()];
                    if (folder) java.util.Arrays.fill(folders, true);
                    complete(result.paths(), folders);
                });
            } catch (SystemDocuments.FolderCopyRequired unavailable) {
                done(signal, () -> offerCopy(unavailable.primary));
            } catch (Exception failure) {
                String reason = failure.getClass() == IOException.class ? failure.getMessage() : null;
                done(signal, () -> error(reason == null ? "无法读取所选内容，请检查可用空间、网络和文件授权。" : reason));
            }
        }, "codex-system-documents");
        worker.start();
    }

    private boolean active(CancellationSignal signal) {
        return cancel == signal && !signal.isCanceled() && !isFinishing() && !isDestroyed();
    }

    private void done(CancellationSignal signal, Runnable action) {
        runOnUiThread(() -> {
            if (!active(signal)) return;
            cancel = null;
            worker = null;
            dialog.dismiss();
            action.run();
        });
    }

    private AlertDialog.Builder prompt(String title) {
        return new AlertDialog.Builder(this).setTitle(title).setOnCancelListener(d -> finish());
    }

    private void offerCopy(boolean primary) {
        var prompt = prompt("无法直接打开这个文件夹")
                .setMessage((primary && nativeChat
                        ? "如需直接修改手机上的原文件，可在系统设置中允许此应用访问所有文件。\n\n"
                        : primary ? "要直接修改手机文件，请在授予文件访问权限后重新启动桌面版。\n\n" : "")
                        + "也可以导入应用内副本。对副本的修改不会同步回原位置。最多导入 2000 项、256 MB。")
                .setPositiveButton("导入副本", (d, i) -> load(true))
                .setNegativeButton("取消", (d, i) -> finish());
        if (primary && nativeChat) prompt.setNeutralButton("访问原文件", (d, i) -> {
            try {
                startActivityForResult(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())), ACCESS);
            } catch (RuntimeException unavailable) { error("请在系统设置中管理文件访问权限。"); }
        });
        dialog = prompt.show();
    }

    private void error(String message) {
        dialog = prompt("无法完成选择").setMessage(message)
                .setPositiveButton("重新选择", (d, i) -> launch())
                .setNeutralButton("应用内选择", (d, i) -> local())
                .setNegativeButton("取消", (d, i) -> finish()).show();
    }

    private void complete(ArrayList<String> paths, boolean[] folders) {
        if (paths != null && !paths.isEmpty()) setResult(RESULT_OK,
                new Intent().putExtra("id", id).putStringArrayListExtra("paths", paths).putExtra("folders", folders));
        finish();
    }

    @Override protected void onDestroy() {
        if (worker != null) worker.interrupt();
        if (cancel != null) {
            CancellationSignal dying = cancel;
            new Thread(dying::cancel, "codex-cancel-import").start();
        }
        if (dialog != null) dialog.dismiss();
        super.onDestroy();
    }
}
