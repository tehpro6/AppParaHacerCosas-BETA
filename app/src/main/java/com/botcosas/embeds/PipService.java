package com.botcosas.embeds;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

/**
 * Ventana flotante (picture-in-picture) con el video. Se arrastra; tocar el video = pausa/play.
 * Arriba: ajustes (velocidad), tamaño, volver a la app y cerrar. Abajo: anterior / pausa / siguiente.
 * Anterior, siguiente y "terminó" (si hay desplazamiento automático) se avisan a la página con {@link #listener}
 * para que cambie de embed igual que el FYP; la página responde con {@link #load}.
 */
public class PipService extends Service {
    /** Eventos hacia la página: "prev", "next", "ended", "expand" (con la posición en ms) y "close". */
    public interface Listener { void on(String name, int posMs); }
    public static volatile Listener listener;
    static volatile PipService cur;

    private static final float[] SPEEDS = {1f, 1.25f, 1.5f, 2f, 0.5f};
    private static final float ASPECT = 16f / 9f;   // el alto siempre sale del ancho: grande y pequeño tienen exactamente la misma proporción
    private final Handler ui = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private FrameLayout root;
    private VideoView video;
    private WindowManager.LayoutParams lp;
    private ImageView btnPlay, btnPrev, btnNext;
    private TextView pill;
    private MediaPlayer mp;
    private float d, rate = 1f;
    private boolean auto, nav, big = true;
    private volatile int lastPos;
    private int genId;   // descarta los "prepared" de un video que ya se cambió
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            try { if (video != null && mp != null) lastPos = video.getCurrentPosition(); } catch (Exception ignored) {}
            ui.postDelayed(this, 400);
        }
    };

    @Override public IBinder onBind(Intent i) { return null; }

    /** Posición actual (ms) y cierra la ventana: la página lo usa al volver a la app. */
    static int stopNow() {
        final PipService s = cur; if (s == null) return 0;
        final int p = s.lastPos;
        s.ui.post(() -> { s.close(); s.stopSelf(); });
        return p;
    }
    /** Cambia a otro video (siguiente / anterior) sin cerrar la ventana. */
    static void swap(final String url, final String title, final boolean auto, final boolean nav) {
        final PipService s = cur; if (s == null) return;
        s.ui.post(() -> s.load(url, 0, title, auto, nav));
    }

    @Override public int onStartCommand(Intent in, int flags, int id) {
        if (in == null) return START_NOT_STICKY;
        close();
        cur = this;
        rate = in.getFloatExtra("rate", 1f);
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        d = getResources().getDisplayMetrics().density;
        int type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE;
        lp = new WindowManager.LayoutParams(dp(300), Math.round(dp(300) / ASPECT), type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START; lp.x = dp(16); lp.y = dp(120);
        build();
        wm.addView(root, lp);
        load(in.getStringExtra("url"), in.getIntExtra("pos", 0), in.getStringExtra("title"), in.getBooleanExtra("auto", false), in.getBooleanExtra("nav", false));
        ui.post(tick);
        return START_NOT_STICKY;
    }

    private int dp(int v) { return (int) (v * d); }

    private void build() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        final int r = dp(22);
        root.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r); }
        });
        root.setClipToOutline(true);
        video = new VideoView(this);
        root.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        View dim = new View(this); dim.setBackgroundColor(0x66000000);   // oscurece el video como en el diseño
        root.addView(dim, new FrameLayout.LayoutParams(-1, -1));

        // fila de arriba: ajustes (izquierda) · tamaño · volver a la app · cerrar (derecha)
        LinearLayout top = new LinearLayout(this); top.setOrientation(LinearLayout.HORIZONTAL); top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(8), dp(8), 0);
        top.addView(icon(R.drawable.ic_pip_gear, v -> cycleSpeed()));
        View sp = new View(this); top.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));
        top.addView(icon(R.drawable.ic_pip_size, v -> toggleSize()));
        top.addView(icon(R.drawable.ic_pip_expand, v -> expand()));
        top.addView(icon(R.drawable.ic_pip_close, v -> { send("close"); close(); stopSelf(); }));
        root.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        // fila de abajo: título (izquierda) y controles al centro
        pill = new TextView(this); pill.setTextColor(0xFFE6E6E6); pill.setTextSize(12); pill.setSingleLine(true); pill.setEllipsize(TextUtils.TruncateAt.END);
        pill.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable pg = new GradientDrawable(); pg.setColor(0x88000000); pg.setCornerRadius(dp(8)); pill.setBackground(pg);
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(dp(110), -2, Gravity.BOTTOM | Gravity.START); pl.setMargins(dp(12), 0, 0, dp(14));
        root.addView(pill, pl);
        LinearLayout bar = new LinearLayout(this); bar.setOrientation(LinearLayout.HORIZONTAL); bar.setGravity(Gravity.CENTER);
        btnPrev = icon(R.drawable.ic_pip_prev, v -> send("prev"));
        btnPlay = icon(R.drawable.ic_pip_pause, v -> togglePlay());
        btnNext = icon(R.drawable.ic_pip_next, v -> send("next"));
        bar.addView(btnPrev); bar.addView(btnPlay); bar.addView(btnNext);
        for (int i = 0; i < 3; i++) { LinearLayout.LayoutParams q = (LinearLayout.LayoutParams) bar.getChildAt(i).getLayoutParams(); q.setMargins(dp(10), 0, dp(10), 0); }
        root.addView(bar, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        ((FrameLayout.LayoutParams) bar.getLayoutParams()).bottomMargin = dp(8);

        // arrastrar / tocar para pausar
        root.setOnTouchListener(new View.OnTouchListener() {
            int sx, sy; float tx, ty; boolean moved;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN: sx = lp.x; sy = lp.y; tx = e.getRawX(); ty = e.getRawY(); moved = false; return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - tx, dy = e.getRawY() - ty;
                        if (Math.abs(dx) + Math.abs(dy) > 12) moved = true;
                        if (moved) { lp.x = sx + (int) dx; lp.y = sy + (int) dy; try { wm.updateViewLayout(root, lp); } catch (Exception ignored) {} }
                        return true;
                    case MotionEvent.ACTION_UP: if (!moved) togglePlay(); return true;
                }
                return false;
            }
        });
        video.setOnPreparedListener(m -> {
            mp = m;
            m.setLooping(!auto);   // con desplazamiento automático no se repite: al terminar se pasa al siguiente embed
            applyRate();
            if (pendingPos > 0) video.seekTo(pendingPos);
            video.start(); syncPlay();
        });
        video.setOnCompletionListener(m -> { if (auto) send("ended"); });
        video.setOnErrorListener((m, a, b) -> { send("close"); close(); stopSelf(); return true; });
    }

    private int pendingPos;

    private ImageView icon(int res, View.OnClickListener c) {
        ImageView b = new ImageView(this); b.setImageResource(res);
        int p = dp(8); b.setPadding(p, p, p, p);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        b.setOnClickListener(c);
        return b;
    }

    private void load(String url, int pos, String title, boolean autoNext, boolean hasNav) {
        if (video == null || url == null) return;
        auto = autoNext; nav = hasNav; pendingPos = pos; lastPos = pos; mp = null;
        pill.setText(title == null ? "" : title);
        btnPrev.setVisibility(nav ? View.VISIBLE : View.GONE);   // sin lista de embeds que seguir (detalle / reproductor) no hay anterior ni siguiente
        btnNext.setVisibility(nav ? View.VISIBLE : View.GONE);
        applySize();
        video.setVideoURI(Uri.parse(url));
    }

    private void applyRate() {
        if (mp == null || Build.VERSION.SDK_INT < 23) return;
        try { boolean pl = video.isPlaying(); mp.setPlaybackParams(mp.getPlaybackParams().setSpeed(rate)); if (!pl && video.isPlaying()) video.pause(); } catch (Exception ignored) {}
    }
    private void cycleSpeed() {
        int k = 0; for (int i = 0; i < SPEEDS.length; i++) if (SPEEDS[i] == rate) k = i;
        rate = SPEEDS[(k + 1) % SPEEDS.length]; applyRate();
        Toast.makeText(this, "Velocidad " + (rate == (int) rate ? String.valueOf((int) rate) : String.valueOf(rate)) + "x", Toast.LENGTH_SHORT).show();
    }
    private void toggleSize() { big = !big; applySize(); }
    private void applySize() {
        if (lp == null || root == null) return;
        lp.width = dp(big ? 300 : 210); lp.height = Math.round(lp.width / ASPECT);
        pill.setVisibility(big ? View.VISIBLE : View.GONE);
        try { wm.updateViewLayout(root, lp); root.invalidateOutline(); } catch (Exception ignored) {}
    }
    private void togglePlay() { if (video == null) return; if (video.isPlaying()) video.pause(); else video.start(); syncPlay(); }
    private void syncPlay() { if (btnPlay != null && video != null) btnPlay.setImageResource(video.isPlaying() ? R.drawable.ic_pip_pause : R.drawable.ic_pip_play); }
    private void send(String n) { Listener l = listener; if (l != null) l.on(n, lastPos); }

    /** Vuelve a la app (la página continúa el video desde la misma posición) y cierra la ventana. */
    private void expand() {
        send("expand");
        startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        close(); stopSelf();
    }

    private void close() {
        ui.removeCallbacks(tick); genId++;
        try { if (video != null) video.stopPlayback(); } catch (Exception ignored) {}
        try { if (root != null && wm != null) wm.removeView(root); } catch (Exception ignored) {}
        root = null; video = null; mp = null; if (cur == this) cur = null;
    }

    @Override public void onDestroy() { close(); super.onDestroy(); }
}
