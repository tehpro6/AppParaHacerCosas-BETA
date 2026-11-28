package com.botcosas.embeds;

import android.content.Context;
import android.content.Intent;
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
        if (on) { if (canDraw()) ContextCompat.startForegroundService(ctx, new Intent(ctx, OverlayService.class)); }
        else { OverlayService.setAway(false); ctx.stopService(new Intent(ctx, OverlayService.class)); }
    }
    /** Mostrar (true) u ocultar (false) la burbuja de afuera. */
    @JavascriptInterface public void away(final boolean a) { ui.post(new Runnable() { public void run() { OverlayService.setAway(a); } }); }
}
