package com.botcosas.embeds;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.File;

/**
 * Descarga el APK de una actualización y abre el instalador del sistema
 * ("¿Quieres actualizar esta aplicación?").
 *
 * Antes de abrir el instalador comprueba que el archivo sea un APK de verdad,
 * que sea de esta misma app, que no sea una versión más vieja y que esté firmado
 * con la misma clave. Si algo falla, muestra un mensaje claro en vez del genérico
 * "Hubo un error al analizar el paquete".
 */
public class ApkInstaller {
    private final Activity ctx;
    private String pendingUrl = null;   // URL a descargar cuando el usuario conceda "instalar apps desconocidas"
    private long dlId = -1L;
    private boolean handled = true;     // true = no hay una descarga pendiente de procesar
    private File apkFile = null;
    private BroadcastReceiver receiver = null;

    public ApkInstaller(Activity ctx) {
        this.ctx = ctx;
    }

    public boolean canInstallApks() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx.getPackageManager().canRequestPackageInstalls();
    }

    /** Abre la pantalla "Permitir desde esta fuente" de ESTA app. */
    public void requestInstallPermission() {
        ctx.runOnUiThread(() -> {
            try {
                ctx.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + ctx.getPackageName())));
            } catch (Exception e) {
                Toast.makeText(ctx, "Activa \"Instalar apps desconocidas\" para esta app en Ajustes", Toast.LENGTH_LONG).show();
            }
        });
    }

    /** Punto de entrada: descarga el .apk de la URL y abre el instalador. Solo acepta enlaces de github.com. */
    public void installApk(final String url) {
        ctx.runOnUiThread(() -> {
            if (url == null || !url.startsWith("https://github.com/")) {
                Toast.makeText(ctx, "Enlace de actualización no permitido", Toast.LENGTH_LONG).show();
                return;
            }
            if (!canInstallApks()) {
                pendingUrl = url;
                Toast.makeText(ctx, "Activa \"Permitir desde esta fuente\" y vuelve a la app", Toast.LENGTH_LONG).show();
                requestInstallPermission();
                return;
            }
            download(url);
        });
    }

    /** Llamar desde Activity.onResume(). */
    public void onResume() {
        if (pendingUrl != null && canInstallApks()) {
            String u = pendingUrl;
            pendingUrl = null;
            download(u);
            return;
        }
        // Por si el aviso de "descarga completa" llegó mientras la app estaba en segundo plano.
        if (!handled && dlId != -1L) finishDownload();
    }

    /** Llamar desde Activity.onDestroy(). */
    public void onDestroy() {
        unregister();
    }

    private void download(String url) {
        File base = ctx.getExternalFilesDir(null);
        if (base == null) {
            Toast.makeText(ctx, "No hay almacenamiento disponible para descargar", Toast.LENGTH_LONG).show();
            return;
        }
        File dir = new File(base, "updates");
        if (!dir.exists()) dir.mkdirs();
        apkFile = new File(dir, "update.apk");
        if (apkFile.exists()) apkFile.delete();

        DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
        DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url))
                .setTitle("Actualizando la app")
                .setMimeType("application/vnd.android.package-archive")
                .setDestinationUri(Uri.fromFile(apkFile))
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);

        unregister();
        handled = false;
        try {
            dlId = dm.enqueue(request);
        } catch (Exception e) {
            handled = true;
            Toast.makeText(ctx, "No se pudo iniciar la descarga", Toast.LENGTH_LONG).show();
            return;
        }

        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                if (i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) != dlId) return;
                finishDownload();
            }
        };
        IntentFilter filter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            ctx.registerReceiver(receiver, filter);
        }
        Toast.makeText(ctx, "Descargando la actualización...", Toast.LENGTH_SHORT).show();
    }

    private void unregister() {
        if (receiver != null) {
            try { ctx.unregisterReceiver(receiver); } catch (Exception ignored) {}
            receiver = null;
        }
    }

    /** Devuelve el estado de DownloadManager, o -1 si la descarga ya no existe. */
    private int queryStatus() {
        DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
        try (Cursor c = dm.query(new DownloadManager.Query().setFilterById(dlId))) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(DownloadManager.COLUMN_STATUS);
                if (idx != -1) return c.getInt(idx);
            }
        } catch (Exception ignored) {}
        return -1;
    }

    private void finishDownload() {
        if (handled || dlId == -1L) return;
        int status = queryStatus();
        if (status == DownloadManager.STATUS_RUNNING
                || status == DownloadManager.STATUS_PENDING
                || status == DownloadManager.STATUS_PAUSED) {
            return;   // todavía descargando
        }
        handled = true;
        unregister();

        if (status == -1) return;   // el usuario canceló/borró la descarga
        if (status != DownloadManager.STATUS_SUCCESSFUL) {
            showError("La descarga falló. Revisa tu conexión e inténtalo de nuevo.\n\n"
                    + "Si el problema sigue, puede que el release de GitHub no tenga el archivo appparahacercosas.apk.");
            return;
        }
        String err = validateApk(apkFile);
        if (err != null) {
            try { apkFile.delete(); } catch (Exception ignored) {}
            showError(err);
            return;
        }
        open(apkFile);
    }

    /** Devuelve null si el APK es instalable, o el motivo en español si no. */
    @SuppressWarnings("deprecation")
    private String validateApk(File f) {
        if (f == null || !f.exists() || f.length() < 100_000L) {
            return "El archivo descargado es demasiado pequeño para ser un APK.";
        }
        PackageManager pm = ctx.getPackageManager();
        String path = f.getAbsolutePath();

        // 1) Que sea un APK de verdad (un .zip de GitHub Actions o una página HTML no se pueden analizar).
        PackageInfo neu;
        try { neu = pm.getPackageArchiveInfo(path, 0); } catch (Exception e) { neu = null; }
        if (neu == null) {
            return "El archivo descargado no es un APK válido (es lo que provoca \"error al analizar el paquete\").\n\n"
                    + "Suele pasar cuando al release se sube el .zip del artifact en vez del .apk. Sube el .apk directamente.";
        }

        // 2) Que sea esta misma app.
        if (!ctx.getPackageName().equals(neu.packageName)) {
            return "El APK descargado es de otra aplicación (" + neu.packageName + ").";
        }

        // 3) Que no sea una versión más vieja.
        try {
            PackageInfo cur = pm.getPackageInfo(ctx.getPackageName(), 0);
            long newCode = Build.VERSION.SDK_INT >= 28 ? neu.getLongVersionCode() : neu.versionCode;
            long curCode = Build.VERSION.SDK_INT >= 28 ? cur.getLongVersionCode() : cur.versionCode;
            if (newCode < curCode) {
                return "El APK descargado (código " + newCode + ") es más viejo que el instalado (código " + curCode + ").";
            }
        } catch (Exception ignored) {}

        // 4) Que esté firmado con la misma clave que la app instalada (Android 9+).
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                PackageInfo n = pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNING_CERTIFICATES);
                PackageInfo c = pm.getPackageInfo(ctx.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
                if (n != null && n.signingInfo != null && c != null && c.signingInfo != null) {
                    Signature[] a = n.signingInfo.getApkContentsSigners();
                    Signature[] b = c.signingInfo.getApkContentsSigners();
                    boolean same = false;
                    if (a != null && b != null) {
                        for (Signature x : a) for (Signature y : b) if (x.equals(y)) same = true;
                        if (!same) {
                            return "La actualización está firmada con otra clave distinta a la de la app instalada, "
                                    + "así que Android no la deja instalar encima.\n\n"
                                    + "Solución (solo esta vez): desinstala la app e instala la nueva versión manualmente.";
                        }
                    }
                }
            } catch (Exception ignored) {}
        }
        return null;
    }

    /** Muestra "¿Quieres actualizar esta aplicación?". */
    private void open(File file) {
        try {
            Uri uri = FileProvider.getUriForFile(ctx, ctx.getPackageName() + ".fileprovider", file);
            ctx.startActivity(new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            showError("No se pudo abrir el instalador: " + e.getMessage());
        }
    }

    private void showError(String msg) {
        try {
            new AlertDialog.Builder(ctx)
                    .setTitle("No se pudo actualizar")
                    .setMessage(msg)
                    .setPositiveButton("Aceptar", null)
                    .show();
        } catch (Exception e) {
            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show();
        }
    }
}
