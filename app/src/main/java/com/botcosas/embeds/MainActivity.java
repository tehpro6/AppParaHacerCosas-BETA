package com.botcosas.embeds;

import android.app.DownloadManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Environment;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.webkit.WebViewAssetLoader;

public class MainActivity extends AppCompatActivity {
    private static final String START_URL = "https://appassets.androidplatform.net/assets/index.html";
    private WebView web;
    private ApkInstaller apkInstaller;   // actualiza todo el APK desde dentro
    private OtaUpdater ota;   // actualización de la interfaz sin instalar APK
    private Notifier notifier;   // notificaciones del teléfono
    private ValueCallback<Uri[]> filePicker;
    /** PanelActivity lo pone en true: misma página, pero en una ventana transparente que solo muestra el panel flotante. */
    protected boolean panelMode() { return false; }
    private boolean openingApp;   // el panel se cierra para abrir la app: la burbuja no debe aparecer
    private static final int REQ_FILE = 77;
    private static final int REQ_MEDIA = 79;   // (78 es Notifier.REQ_PERM: antes la cámara lo compartía)
    private android.webkit.PermissionRequest mediaRequest;   // cámara / micrófono pedidos por la página, esperando el permiso de Android

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);   // edge-to-edge
        apkInstaller = new ApkInstaller(this);
        ota = new OtaUpdater(this);
        notifier = new Notifier(this);
        ota.sanitizeOnStart();   // si la interfaz descargada no arrancó o hay APK nuevo, vuelve a los assets del APK
        web = new WebView(this);
        if (panelMode()) web.setBackgroundColor(Color.TRANSPARENT);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);

        // Sirve la carpeta assets/ como https://appassets.androidplatform.net/assets/...
        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", ota.handler(new WebViewAssetLoader.AssetsPathHandler(this))).build();
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                return loader.shouldInterceptRequest(r.getUrl());
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                if ("appassets.androidplatform.net".equals(r.getUrl().getHost())) return false;
                openExternal(r.getUrl().toString()); return true;
            }
        });
        // <input type="file"> (subir imágenes / videos)
        web.setWebChromeClient(new WebChromeClient() {
            // Cámara / micrófono: la página los pide (getUserMedia) -> se piden los permisos de Android y se conceden
            @Override public void onPermissionRequest(final android.webkit.PermissionRequest req) {
                runOnUiThread(() -> {
                    if (!"appassets.androidplatform.net".equals(req.getOrigin().getHost())) { req.deny(); return; }
                    boolean cam = false, mic = false;
                    for (String r : req.getResources()) {
                        if (android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) cam = true;
                        if (android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)) mic = true;
                    }
                    if (!cam && !mic) { req.deny(); return; }
                    List<String> need = new ArrayList<>();
                    if (cam && !has(Manifest.permission.CAMERA)) need.add(Manifest.permission.CAMERA);
                    if (mic && !has(Manifest.permission.RECORD_AUDIO)) need.add(Manifest.permission.RECORD_AUDIO);
                    // con el micrófono también se pide el permiso de notificaciones (Android 13+)
                    if (mic && Build.VERSION.SDK_INT >= 33 && !has(Manifest.permission.POST_NOTIFICATIONS)) need.add(Manifest.permission.POST_NOTIFICATIONS);
                    if (need.isEmpty()) { grantMedia(req); return; }
                    if (mediaRequest != null) mediaRequest.deny();
                    mediaRequest = req;
                    requestPermissions(need.toArray(new String[0]), REQ_MEDIA);
                });
            }
            @Override public void onPermissionRequestCanceled(android.webkit.PermissionRequest req) { if (mediaRequest == req) mediaRequest = null; }
            @Override public boolean onShowFileChooser(WebView w, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (filePicker != null) filePicker.onReceiveValue(null);
                filePicker = cb;
                try { startActivityForResult(p.createIntent(), REQ_FILE); }
                catch (Exception e) { filePicker = null; return false; }
                return true;
            }
        });

        web.addJavascriptInterface(new NativeBridge(), "Native");
        web.addJavascriptInterface(new PipBridge(this), "NativePip");   // picture-in-picture
        web.addJavascriptInterface(new OverlayBridge(this), "OverlayBridge");   // burbuja flotante (antes no estaba registrado: la página no podía usarla)

        // Botón atrás: la página decide (window.appBack devuelve true si lo manejó)
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                web.evaluateJavascript("(function(){try{return !!(window.appBack&&window.appBack())}catch(e){return false}})()", v -> {
                    if (!"true".equals(v)) { setEnabled(false); getOnBackPressedDispatcher().onBackPressed(); }
                });
            }
        });

        // botones de la ventana flotante (anterior / siguiente / terminó / volver / cerrar) -> la página
        if (!panelMode()) PipService.listener = (n, p) -> runOnUiThread(() -> { if (web != null) web.evaluateJavascript("window.__pipEvent&&window.__pipEvent('" + n + "'," + p + ")", null); });
        if (panelMode()) { web.loadUrl(START_URL + "?panel=1"); return; }
        ota.markLoading();
        web.loadUrl(START_URL);
        handleGo(getIntent());
    }

    private String pendingGo;   // sección a abrir cuando se toca una notificación ("embeds" / "activity")

    @Override protected void onDestroy() { if (!panelMode()) PipService.listener = null; super.onDestroy(); }

    /** App a la vista: la burbuja se esconde (y si estaba activada pero faltaba el permiso, arranca ahora). */
    @Override protected void onStart() {
        super.onStart();
        OverlayService.setAway(false);
        OverlayBridge.restoreIfEnabled(this);
    }

    /** Saliste de la app: la burbuja aparece fuera, encima de las demás apps. */
    @Override protected void onStop() {
        if (!openingApp) OverlayService.setAway(true);
        super.onStop();
        if (panelMode() && !isFinishing()) finish();   // saliste del panel (inicio / otra app): se cierra y vuelve la burbuja
    }

    private boolean has(String p) { return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }

    /** Concede a la página solo lo que Android ya permitió (cámara / micrófono). */
    private void grantMedia(android.webkit.PermissionRequest req) {
        List<String> ok = new ArrayList<>();
        for (String r : req.getResources()) {
            if (android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r) && has(Manifest.permission.CAMERA)) ok.add(r);
            if (android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r) && has(Manifest.permission.RECORD_AUDIO)) ok.add(r);
        }
        if (ok.isEmpty()) req.deny(); else req.grant(ok.toArray(new String[0]));
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); handleGo(i); }

    private void handleGo(Intent i) {
        String g = i == null ? null : i.getStringExtra(Notifier.EXTRA_GO);
        if (g == null) return;
        i.removeExtra(Notifier.EXTRA_GO);
        pendingGo = g; goPending(0);
    }

    /** La página puede tardar en arrancar: se reintenta unas veces hasta que window.appGo exista. */
    private void goPending(int n) {
        if (pendingGo == null || web == null) return;
        final String g = pendingGo;
        web.evaluateJavascript("(function(){try{return !!(window.appGo&&window.appGo('" + g.replace("'", "") + "'))}catch(e){return false}})()", v -> {
            if ("true".equals(v)) { if (g.equals(pendingGo)) pendingGo = null; }
            else if (n < 20) web.postDelayed(() -> goPending(n + 1), 700);
        });
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        boolean asked = req == Notifier.REQ_PERM;
        for (String p : perms) if (Manifest.permission.POST_NOTIFICATIONS.equals(p)) asked = true;
        if (asked && web != null) web.evaluateJavascript("window.__ntfPerm&&window.__ntfPerm()", null);
        if (req == REQ_MEDIA && mediaRequest != null) { grantMedia(mediaRequest); mediaRequest = null; }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_FILE && filePicker != null) {
            filePicker.onReceiveValue(android.webkit.WebChromeClient.FileChooserParams.parseResult(res, data));
            filePicker = null;
        } else super.onActivityResult(req, res, data);
    }

    private void openExternal(String u) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (Exception e) { Toast.makeText(this, "No se pudo abrir el enlace", Toast.LENGTH_SHORT).show(); }
    }

    /** window.Native: lo que usa la página (open, copy, share, download). */
    private class NativeBridge {
        /** Solo en la ventana-panel: la cierra y vuelve la burbuja. */
        @JavascriptInterface public void closePanel() { if (panelMode()) runOnUiThread(() -> finish()); }

        /** Solo en la ventana-panel: abre la app completa y cierra el panel. */
        @JavascriptInterface public void openApp() {
            if (!panelMode()) return;
            runOnUiThread(() -> {
                openingApp = true;
                startActivity(new Intent(MainActivity.this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                finish();
            });
        }

        @JavascriptInterface public void open(String u) { runOnUiThread(() -> openExternal(u)); }

        /** Versión instalada: la de la interfaz descargada (si hay) o, si no, la del APK (versionName). */
        @JavascriptInterface public String getVersion() {
            String o = ota.version();
            if (o != null && !o.isEmpty()) return o;
            try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
            catch (Exception e) { return ""; }
        }

        /** Actualiza el APK completo: descarga, comprueba la firma e instala sin salir de la app. */
        @JavascriptInterface public void installApk(String url) { apkInstaller.install(url); }

        /** La página llama a esto al terminar de arrancar bien: confirma la interfaz descargada. */
        @JavascriptInterface public void otaBootOk() { ota.bootOk(); }

        /** Descarga y aplica el paquete de interfaz; avisa a la página con window.__otaProgress / window.__otaResult. */
        @JavascriptInterface public void updateContent(String url, String version) {
            ota.update(url, version, new OtaUpdater.Listener() {
                @Override public void onProgress(int pct) {
                    runOnUiThread(() -> web.evaluateJavascript("window.__otaProgress&&window.__otaProgress(" + pct + ")", null));
                }
                @Override public void onDone(boolean ok, boolean needsApk, String ver, String error) {
                    runOnUiThread(() -> {
                        try {
                            JSONObject r = new JSONObject();
                            r.put("ok", ok); r.put("needsApk", needsApk);
                            r.put("version", ver == null ? "" : ver); r.put("error", error == null ? "" : error);
                            web.evaluateJavascript("window.__otaResult&&window.__otaResult(" + r + ")", null);
                        } catch (Exception ignored) {}
                        if (ok) web.postDelayed(() -> { ota.markLoading(); web.loadUrl(START_URL); }, 1200);   // recarga con la interfaz nueva
                    });
                }
            });
        }

        /** Notificaciones del teléfono. channel: "embeds" | "activity". */
        @JavascriptInterface public boolean notifAllowed() { return notifier.allowed(); }
        @JavascriptInterface public void requestNotifPermission() { runOnUiThread(() -> notifier.requestPermission()); }
        @JavascriptInterface public void openNotifSettings() { runOnUiThread(() -> notifier.openSettings()); }
        @JavascriptInterface public void showNotif(String channel, String title, String text, int id) { runOnUiThread(() -> notifier.show(channel, title, text, id)); }

        @JavascriptInterface public void copy(String t) {
            runOnUiThread(() -> ((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE))
                    .setPrimaryClip(ClipData.newPlainText("texto", t)));
        }

        @JavascriptInterface public void share(String u) {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, u);
                startActivity(Intent.createChooser(i, "Compartir"));
            });
        }

        @JavascriptInterface public void download(String u, String name) {
            runOnUiThread(() -> {
                try {
                    String fn = (name == null || name.isEmpty()) ? "embed" : name;
                    if (!fn.contains(".")) fn += ".mp4";
                    DownloadManager.Request r = new DownloadManager.Request(Uri.parse(u))
                            .setTitle(fn)
                            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fn);
                    ((DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE)).enqueue(r);
                    Toast.makeText(MainActivity.this, "Descargando…", Toast.LENGTH_SHORT).show();
                } catch (Exception e) { openExternal(u); }
            });
        }
    }
}
