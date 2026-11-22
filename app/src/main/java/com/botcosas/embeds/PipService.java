package com.botcosas.embeds;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.VideoView;

/** Ventana flotante con el video: se arrastra, tocar = pausa/play, "✕" la cierra, "⤢" vuelve a la app. */
public class PipService extends Service {
    private WindowManager wm;
    private FrameLayout root;
    private VideoView video;
    private WindowManager.LayoutParams lp;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent in, int flags, int id) {
        if (in == null) return START_NOT_STICKY;
        close();
        final String url = in.getStringExtra("url");
        final int pos = in.getIntExtra("pos", 0);
        final float rate = in.getFloatExtra("rate", 1f);
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        float d = getResources().getDisplayMetrics().density;
        int w = (int) (240 * d), h = (int) (135 * d);
        int type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        lp = new WindowManager.LayoutParams(w, h, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START; lp.x = (int) (16 * d); lp.y = (int) (120 * d);

        root = new FrameLayout(this); root.setBackgroundColor(Color.BLACK);
        video = new VideoView(this);
        root.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        root.addView(btn("✕", Gravity.TOP | Gravity.END, d, v -> { close(); stopSelf(); }));
        root.addView(btn("⤢", Gravity.TOP | Gravity.START, d, v -> {
            Intent b = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            startActivity(b); close(); stopSelf();
        }));

        // arrastrar / tocar para pausar
        root.setOnTouchListener(new View.OnTouchListener() {
            int sx, sy; float tx, ty; boolean moved;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN: sx = lp.x; sy = lp.y; tx = e.getRawX(); ty = e.getRawY(); moved = false; return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - tx, dy = e.getRawY() - ty;
                        if (Math.abs(dx) + Math.abs(dy) > 12) moved = true;
                        lp.x = sx + (int) dx; lp.y = sy + (int) dy; wm.updateViewLayout(root, lp); return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) { if (video.isPlaying()) video.pause(); else video.start(); }
                        return true;
                }
                return false;
            }
        });

        video.setOnPreparedListener(mp -> {
            mp.setLooping(true);
            if (Build.VERSION.SDK_INT >= 23) { try { mp.setPlaybackParams(mp.getPlaybackParams().setSpeed(rate)); } catch (Exception ignored) {} }
            if (pos > 0) video.seekTo(pos);
            video.start();
        });
        video.setOnErrorListener((mp, a, b) -> { close(); stopSelf(); return true; });
        video.setVideoURI(Uri.parse(url));
        wm.addView(root, lp);
        return START_NOT_STICKY;
    }

    private TextView btn(String t, int g, float d, View.OnClickListener c) {
        TextView b = new TextView(this); b.setText(t); b.setTextColor(Color.WHITE); b.setTextSize(16);
        b.setGravity(Gravity.CENTER); b.setBackgroundColor(0x88000000);
        int s = (int) (34 * d);
        b.setLayoutParams(new FrameLayout.LayoutParams(s, s, g)); b.setOnClickListener(c);
        return b;
    }

    private void close() {
        try { if (video != null) video.stopPlayback(); } catch (Exception ignored) {}
        try { if (root != null && wm != null) wm.removeView(root); } catch (Exception ignored) {}
        root = null; video = null;
    }

    @Override public void onDestroy() { close(); super.onDestroy(); }
}
