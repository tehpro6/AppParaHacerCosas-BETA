package com.botcosas.embeds;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

/** Notificaciones del teléfono: dos canales ("embeds" y "activity"). El permiso lo da el usuario (Android 13+). */
class Notifier {
    static final String CH_EMBEDS = "embeds", CH_ACTIVITY = "activity";
    static final String EXTRA_GO = "go";
    static final int REQ_PERM = 78;
    private final Activity act;

    Notifier(Activity a) {
        act = a;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) a.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(CH_EMBEDS, "Embeds nuevos", NotificationManager.IMPORTANCE_DEFAULT));
            nm.createNotificationChannel(new NotificationChannel(CH_ACTIVITY, "Actividad", NotificationManager.IMPORTANCE_DEFAULT));
        }
    }

    /** true si Android deja a la app mostrar notificaciones. */
    boolean allowed() {
        if (Build.VERSION.SDK_INT >= 33 && act.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false;
        return NotificationManagerCompat.from(act).areNotificationsEnabled();
    }

    /** Android 13+: muestra el aviso del sistema "¿Permitir notificaciones?". En versiones anteriores no hace falta. */
    void requestPermission() {
        if (Build.VERSION.SDK_INT >= 33 && act.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            act.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_PERM);
    }

    /** Abre los ajustes de notificaciones de la app (por si el usuario las bloqueó). */
    void openSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, act.getPackageName());
            act.startActivity(i);
        } catch (Exception e) {
            try { act.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + act.getPackageName()))); } catch (Exception ignored) {}
        }
    }

    /** channel = "embeds" o "activity". Al tocarla se abre la app en esa sección. */
    void show(String channel, String title, String text, int id) {
        if (!allowed()) return;
        String ch = CH_EMBEDS.equals(channel) ? CH_EMBEDS : CH_ACTIVITY;
        Intent i = new Intent(act, MainActivity.class).putExtra(EXTRA_GO, ch).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(act, ch.hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        NotificationCompat.Builder b = new NotificationCompat.Builder(act, ch)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title == null || title.isEmpty() ? "App para hacer cosas" : title)
                .setContentText(text == null ? "" : text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text == null ? "" : text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT);
        try { NotificationManagerCompat.from(act).notify(id, b.build()); } catch (SecurityException ignored) {}
    }
}
