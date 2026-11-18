package com.botcosas.embeds;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.widget.Toast;
import androidx.core.content.FileProvider;
import java.io.File;
import java.io.FileInputStream;

public class ApkInstaller {
    private final Activity ctx;
    private String pendingUrl = null;
    private long dlId = -1L;
    private BroadcastReceiver receiver = null;

    public ApkInstaller(Activity ctx) {
        this.ctx = ctx;
    }

    @JavascriptInterface
    public boolean canInstallApks() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx.getPackageManager().canRequestPackageInstalls();
    }

    @JavascriptInterface
    public void requestInstallPermission() {
        ctx.runOnUiThread(() -> ctx.startActivity(
            new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.getPackageName()))
        ));
    }

    @JavascriptInterface
    public void installApk(String url) {
        ctx.runOnUiThread(() -> {
            if (!canInstallApks()) {
                pendingUrl = url;
                Toast.makeText(ctx, "Activa \"Permitir desde esta fuente\" y vuelve a la app", Toast.LENGTH_LONG).show();
                requestInstallPermission();
                return;
            }
            download(url);
        });
    }

    public void onResume() {
        if (pendingUrl != null && canInstallApks()) {
            String u = pendingUrl;
            pendingUrl = null;
            download(u);
        }
    }

    private void download(String url) {
        File dir = new File(ctx.getExternalFilesDir(null), "updates");
        if (!dir.exists()) dir.mkdirs();
        File file = new File(dir, "update.apk");
        if (file.exists()) file.delete();

        DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
        DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url))
            .setTitle("Actualizando la app")
            .setMimeType("application/vnd.android.package-archive")
            .setDestinationUri(Uri.fromFile(file))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE);

        dlId = dm.enqueue(request);

        if (receiver != null) {
            try { ctx.unregisterReceiver(receiver); } catch (Exception ignored) {}
        }

        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                if (i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) != dlId) return;
                try { ctx.unregisterReceiver(this); } catch (Exception ignored) {}
                receiver = null;

                if (isDownloadSuccessful(dm, dlId) && isValidApkFile(file)) {
                    open(file);
                } else {
                    Toast.makeText(ctx, "Error: el archivo descargado no es un APK válido", Toast.LENGTH_LONG).show();
                }
            }
        };

        IntentFilter filter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            ctx.registerReceiver(receiver, filter);
        }
    }

    private boolean isDownloadSuccessful(DownloadManager dm, long id) {
        DownloadManager.Query query = new DownloadManager.Query().setFilterById(id);
        try (Cursor cursor = dm.query(query)) {
            if (cursor != null && cursor.moveToFirst()) {
                int statusIndex = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS);
                if (statusIndex != -1) {
                    return cursor.getInt(statusIndex) == DownloadManager.STATUS_SUCCESSFUL;
                }
            }
        }
        return false;
    }

    private boolean isValidApkFile(File file) {
        if (!file.exists() || file.length() < 50000L) return false;
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] header = new byte[4];
            if (fis.read(header) < 4) return false;
            return header[0] == 0x50 && header[1] == 0x4B && header[2] == 0x03 && header[3] == 0x04;
        } catch (Exception e) {
            return false;
        }
    }

    private void open(File file) {
        Uri uri = FileProvider.getUriForFile(ctx, ctx.getPackageName() + ".fileprovider", file);
        ctx.startActivity(
            new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK)
        );
    }
}