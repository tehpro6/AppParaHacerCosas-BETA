package com.botcosas.embeds;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.IBinder;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.ImageView;

/** Burbuja con el icono de la app, encima de todas las apps. Tocarla abre la app con el panel flotante. */
public class OverlayService extends Service {
    private WindowManager wm;
    private ImageView bubble;
    private static OverlayService inst;
    private static boolean away = false;   // true = la app no está a la vista: se muestra la burbuja

    /** La app pasó a segundo plano (true) o volvió (false). Llamar desde el hilo principal. */
    public static void setAway(boolean a) { away = a; if (inst != null) inst.apply(); }
    static boolean isRunning() { return inst != null; }
    private void apply() { if (bubble != null) bubble.setVisibility(away ? View.VISIBLE : View.GONE); }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int startId) {
        String ch = "overlay";
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(new NotificationChannel(ch, "Burbuja", NotificationManager.IMPORTANCE_MIN));
        Notification n = (Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, ch) : new Notification.Builder(this))
                .setSmallIcon(getApplicationInfo().icon).setContentTitle("Burbuja activa").build();
        startForeground(1, n);
        inst = this;
        if (bubble == null) addBubble();
        return START_STICKY;
    }

    private void addBubble() {
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        final float d = getResources().getDisplayMetrics().density;
        final int size = (int) (60 * d), edge = (int) (6 * d);
        final int sw = getResources().getDisplayMetrics().widthPixels;
        final SharedPreferences prefs = getSharedPreferences("overlay", MODE_PRIVATE);
        final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(size, size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = prefs.getInt("x", sw - size - edge);
        lp.y = prefs.getInt("y", getResources().getDisplayMetrics().heightPixels / 2);

        final ImageView v = new ImageView(this);
        v.setImageDrawable(getPackageManager().getApplicationIcon(getApplicationInfo()));   // icono de la app
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        v.setClipToOutline(true);
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline o) { o.setOval(0, 0, view.getWidth(), view.getHeight()); }
        });
        v.setElevation(8 * d);

        v.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy; int ox, oy; boolean moved;
            @Override public boolean onTouch(View view, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN: sx = e.getRawX(); sy = e.getRawY(); ox = lp.x; oy = lp.y; moved = false; break;
                    case MotionEvent.ACTION_MOVE:
                        if (Math.abs(e.getRawX() - sx) > 10 * d || Math.abs(e.getRawY() - sy) > 10 * d) moved = true;
                        if (moved) { lp.x = ox + (int) (e.getRawX() - sx); lp.y = oy + (int) (e.getRawY() - sy); wm.updateViewLayout(v, lp); }
                        break;
                    case MotionEvent.ACTION_UP:
                        if (!moved) {
                            Intent it = new Intent(OverlayService.this, MainActivity.class)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                                    .putExtra("fl_open", true);
                            startActivity(it);
                        } else {
                            lp.x = (lp.x + size / 2 < sw / 2) ? edge : sw - size - edge;   // se pega al borde
                            wm.updateViewLayout(v, lp);
                            prefs.edit().putInt("x", lp.x).putInt("y", lp.y).apply();
                        }
                        break;
                }
                return true;
            }
        });
        wm.addView(v, lp);
        bubble = v;
        apply();
    }

    @Override public void onDestroy() {
        if (bubble != null && wm != null) { try { wm.removeView(bubble); } catch (Exception ignored) {} }
        bubble = null; inst = null;
        super.onDestroy();
    }
}
