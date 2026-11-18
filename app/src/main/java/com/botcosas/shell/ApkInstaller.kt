package com.botcosas.embeds

import android.app.Activity
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream

class ApkInstaller(private val ctx: Activity) {
    private var pendingUrl: String? = null
    private var dlId = -1L
    private var receiver: BroadcastReceiver? = null

    @JavascriptInterface
    fun canInstallApks(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx.packageManager.canRequestPackageInstalls()

    /** Abre la pantalla "Permitir desde esta fuente" de ESTA app. */
    @JavascriptInterface
    fun requestInstallPermission() {
        ctx.runOnUiThread {
            ctx.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${ctx.packageName}")
                )
            )
        }
    }

    /** Descarga el .apk y abre el instalador del sistema. */
    @JavascriptInterface
    fun installApk(url: String) {
        ctx.runOnUiThread {
            if (!canInstallApks()) {
                pendingUrl = url
                Toast.makeText(
                    ctx,
                    "Activa \"Permitir desde esta fuente\" y vuelve a la app",
                    Toast.LENGTH_LONG
                ).show()
                requestInstallPermission()
                return@runOnUiThread
            }
            download(url)
        }
    }

    /** Llamar desde Activity.onResume() */
    fun onResume() {
        val u = pendingUrl ?: return
        if (canInstallApks()) {
            pendingUrl = null
            download(u)
        }
    }

    private fun download(url: String) {
        val dir = File(ctx.getExternalFilesDir(null), "updates").apply { mkdirs() }
        val file = File(dir, "update.apk").apply { if (exists()) delete() }

        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle("Actualizando la app")
            .setMimeType("application/vnd.android.package-archive")
            .setDestinationUri(Uri.fromFile(file))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)

        dlId = dm.enqueue(request)

        receiver?.let {
            try {
                ctx.unregisterReceiver(it)
            } catch (_: Exception) {
            }
        }

        receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1) != dlId) return
                try {
                    ctx.unregisterReceiver(this)
                } catch (_: Exception) {
                }
                receiver = null

                if (isDownloadSuccessful(dm, dlId) && isValidApkFile(file)) {
                    open(file)
                } else {
                    Toast.makeText(
                        ctx,
                        "Error: el archivo descargado no es un APK válido",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            ctx.registerReceiver(receiver, filter)
        }
    }

    private fun isDownloadSuccessful(dm: DownloadManager, id: Long): Boolean {
        val query = DownloadManager.Query().setFilterById(id)
        dm.query(query)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val statusIndex = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                if (statusIndex != -1) {
                    return cursor.getInt(statusIndex) == DownloadManager.STATUS_SUCCESSFUL
                }
            }
        }
        return false
    }

    /** Verifica que el archivo exista, tenga tamaño razonable y empiece con cabecera ZIP (PK). */
    private fun isValidApkFile(file: File): Boolean {
        if (!file.exists() || file.length() < 50_000L) return false
        return try {
            FileInputStream(file).use { fis ->
                val header = ByteArray(4)
                if (fis.read(header) < 4) return false
                // Cabecera mágica de archivos ZIP/APK: 0x50 0x4B 0x03 0x04 ("PK\u0003\u0004")
                header[0] == 0x50.toByte() &&
                        header[1] == 0x4B.toByte() &&
                        header[2] == 0x03.toByte() &&
                        header[3] == 0x04.toByte()
            }
        } catch (_: Exception) {
            false
        }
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