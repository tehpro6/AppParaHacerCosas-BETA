package com.botcosas.embeds;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Actualiza TODO el APK desde dentro de la app, sin abrir el navegador ni el archivo descargado:
 * descarga el APK del release (solo de este repositorio), comprueba su firma con la clave OTA
 * y lo entrega al PackageInstaller del sistema. Android además exige que el APK nuevo esté firmado
 * con el mismo certificado que el instalado.
 *
 * Android 12+: si esta app fue la que instaló la versión actual, la actualización se aplica sin diálogo.
 * La primera vez (o si la instalaste a mano / en versiones anteriores) Android pide confirmar una vez.
 */
public class ApkInstaller {
    private final Activity act;
    private volatile boolean busy;

    public ApkInstaller(Activity a) { act = a; }

    private void toast(final String t) {
        act.runOnUiThread(() -> Toast.makeText(act, t, Toast.LENGTH_LONG).show());
    }

    public void install(final String url) {
        if (!OtaUpdater.isAllowedUrl(url)) { toast("Enlace de actualización no permitido"); return; }
        if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
            toast("Permite instalar desde esta app y vuelve a tocar Actualizar");
            final Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.getPackageName()));
            act.runOnUiThread(() -> { try { act.startActivity(i); } catch (Exception ignored) {} });
            return;
        }
        if (busy) return;
        busy = true;
        toast("Descargando la actualización...");
        new Thread(() -> {
            File dir = new File(act.getFilesDir(), "apk");
            File apk = new File(dir, "update.apk");
            try {
                dir.mkdirs();
                OtaUpdater.download(url, apk, new OtaUpdater.Listener() {
                    @Override public void onProgress(int pct) { }
                    @Override public void onDone(boolean ok, boolean needsApk, String version, String error) { }
                });
                OtaUpdater.verifySignature(apk, OtaUpdater.downloadSmall(url + ".sig", 4096));
                toast("Instalando...");
                commit(apk);
            } catch (Exception e) {
                toast("No se pudo actualizar: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
            } finally {
                apk.delete();
                busy = false;
            }
        }, "apk-update").start();
    }

    private void commit(File apk) throws Exception {
        PackageInstaller pi = act.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(act.getPackageName());
        if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = pi.createSession(p);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = s.openWrite("app.apk", 0, apk.length())) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                s.fsync(out);
            }
            Intent cb = new Intent(act, InstallReceiver.class);
            int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            s.commit(PendingIntent.getBroadcast(act, id, cb, fl).getIntentSender());
        } catch (Exception e) {
            try { pi.abandonSession(id); } catch (Exception ignored) {}
            throw e;
        }
    }
}
