package com.botcosas.embeds;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.webkit.JavascriptInterface;

/** Puente JS -> Android. Se registra como window.NativePip. */
public class PipBridge {
    private final Activity act;
    public PipBridge(Activity a) { act = a; }

    /** Devuelve "ok", "permission" (se abrió Ajustes para dar el permiso) o "error". */
    @JavascriptInterface
    public String start(String url, int posMs, String title, float rate) {
        try {
            Context c = act.getApplicationContext();
            if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(c)) {
                Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + c.getPackageName()));
                act.runOnUiThread(() -> act.startActivity(i));
                return "permission";
            }
            Intent s = new Intent(c, PipService.class)
                    .putExtra("url", url).putExtra("pos", posMs).putExtra("title", title).putExtra("rate", rate);
            c.startService(s);
            return "ok";
        } catch (Exception e) { return "error"; }
    }

    @JavascriptInterface
    public boolean hasPermission() {
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(act.getApplicationContext());
    }
}
