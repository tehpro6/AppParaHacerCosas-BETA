package com.botcosas.embeds;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import androidx.core.content.ContextCompat;

/** Lo que usa index.html como window.OverlayBridge */
public class OverlayBridge {
    private final Context ctx;
    private final Handler ui = new Handler(Looper.getMainLooper());
    public OverlayBridge(Context ctx) { this.ctx = ctx; }

    @JavascriptInterface public boolean canDraw() { return Settings.canDrawOverlays(ctx); }

    @JavascriptInterface public void requestPermission() {
        ctx.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.getPackageName())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }
    /** Modo flotante activado/desactivado. Se arranca con la app a la vista (así Android lo permite); la burbuja queda oculta hasta que salgas. */
    @JavascriptInterface public void enable(boolean on) {
        prefs(ctx).edit().putBoolean("on", on).apply();   // se recuerda: si el permiso se da después en Ajustes, la burbuja arranca al volver
        if (on) { restoreIfEnabled(ctx); }
        else { OverlayService.setAway(false); ctx.stopService(new Intent(ctx, OverlayService.class)); }
    }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("overlay", Context.MODE_PRIVATE); }

    /** Arranca la burbuja si está activada, hay permiso y todavía no corre. Llamar con la app a la vista (onStart). */
    static void restoreIfEnabled(Context c) {
        if (!prefs(c).getBoolean("on", false) || !Settings.canDrawOverlays(c) || OverlayService.isRunning()) return;
        try { ContextCompat.startForegroundService(c, new Intent(c, OverlayService.class)); } catch (Exception ignored) {}
    }
    /** Mostrar (true) u ocultar (false) la burbuja de afuera. */
    @JavascriptInterface public void away(final boolean a) { ui.post(new Runnable() { public void run() { OverlayService.setAway(a); } }); }
}
