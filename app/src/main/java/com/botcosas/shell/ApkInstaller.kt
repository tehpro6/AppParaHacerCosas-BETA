/*
 * ApkInstaller.kt — parte NATIVA (shell Android) para que update.js pueda actualizar la app.
 * Hace: 1) pide "Instalar apps desconocidas" (fuentes externas) si falta, 2) descarga el .apk,
 *       3) abre el instalador del sistema ("¿Quieres actualizar esta aplicación?").
 *
 * ---------- 1) AndroidManifest.xml ----------
 *   <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES"/>
 *   <uses-permission android:name="android.permission.INTERNET"/>
 *   <application ...>
 *     <provider
 *         android:name="androidx.core.content.FileProvider"
 *         android:authorities="${applicationId}.fileprovider"
 *         android:exported="false"
 *         android:grantUriPermissions="true">
 *         <meta-data android:name="android.support.FILE_PROVIDER_PATHS" android:resource="@xml/file_paths"/>
 *     </provider>
 *   </application>
 *
 * ---------- 2) res/xml/file_paths.xml ----------
 *   <?xml version="1.0" encoding="utf-8"?>
 *   <paths><external-files-path name="updates" path="updates/"/></paths>
 *
 * ---------- 3) En tu WebView (donde ya defines window.Native) ----------
 *   val installer = ApkInstaller(this)
 *   webView.addJavascriptInterface(installer, "NativeInstaller")
 *   // y en tu interfaz Native existente (o usando NativeInstaller directamente desde JS, ver update.js):
 *   //   Native.installApk(url)  ->  installer.installApk(url)
 *   // En onResume() de la Activity:  installer.onResume()   (continúa si el usuario acaba de dar el permiso)
 */
package com.tuapp.shell   // <-- cambia al package de tu proyecto

import android.app.DownloadManager
import android.content.*
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

class ApkInstaller(private val ctx: android.app.Activity) {
    private var pendingUrl: String? = null
    private var dlId = -1L
    private var receiver: BroadcastReceiver? = null

    @JavascriptInterface fun canInstallApks(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx.packageManager.canRequestPackageInstalls()

    /** Abre la pantalla "Permitir desde esta fuente" de ESTA app (fuentes externas). */
    @JavascriptInterface fun requestInstallPermission() {
        ctx.runOnUiThread {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")))
        }
    }

    /** Descarga el .apk y abre el instalador del sistema. Si falta el permiso, lo pide primero y sigue al volver. */
    @JavascriptInterface fun installApk(url: String) {
        ctx.runOnUiThread {
            if (!canInstallApks()) {
                pendingUrl = url
                Toast.makeText(ctx, "Activa \"Permitir desde esta fuente\" y vuelve a la app", Toast.LENGTH_LONG).show()
                requestInstallPermission()
                return@runOnUiThread
            }
            download(url)
        }
    }

    /** Llamar desde Activity.onResume(): si estaba esperando el permiso y ya se dio, continúa. */
    fun onResume() {
        val u = pendingUrl ?: return
        if (canInstallApks()) { pendingUrl = null; download(u) }
    }

    private fun download(url: String) {
        val dir = File(ctx.getExternalFilesDir(null), "updates").apply { mkdirs() }
        val file = File(dir, "update.apk").apply { if (exists()) delete() }
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        dlId = dm.enqueue(
            DownloadManager.Request(Uri.parse(url))
                .setTitle("Actualizando la app")
                .setDestinationUri(Uri.fromFile(file))
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
        )
        receiver?.let { try { ctx.unregisterReceiver(it) } catch (_: Exception) {} }
        receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1) != dlId) return
                try { ctx.unregisterReceiver(this) } catch (_: Exception) {}
                receiver = null
                open(file)
            }
        }
        val f = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(receiver, f, Context.RECEIVER_EXPORTED) else ctx.registerReceiver(receiver, f)
    }

    /** Muestra "¿Quieres actualizar esta aplicación?" */
    private fun open(file: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
