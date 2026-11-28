package com.botcosas.embeds;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import androidx.core.content.ContextCompat;

/** Lo que usa index.html como window.OverlayBridge */
public class OverlayBridge {
    private final Context ctx;
    public OverlayBridge(Context ctx) { this.ctx = ctx; }

    @JavascriptInterface public boolean canDraw() { return Settings.canDrawOverlays(ctx); }

    @JavascriptInterface public void requestPermission() {
        ctx.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.getPackageName())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }
    @JavascriptInterface public void show() { if (canDraw()) ContextCompat.startForegroundService(ctx, new Intent(ctx, OverlayService.class)); }
    @JavascriptInterface public void hide() { ctx.stopService(new Intent(ctx, OverlayService.class)); }
}
