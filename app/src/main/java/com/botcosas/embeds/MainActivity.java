package com.botcosas.embeds;

import android.Manifest;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.webkit.WebViewAssetLoader;

import org.json.JSONObject;

public class MainActivity extends Activity {
    private WebView web;
    private static final String START_URL = "https://appassets.androidplatform.net/assets/index.html";
    private OtaUpdater ota;           // camino normal: actualiza la interfaz por dentro, sin APK
    private String pendingUrl, pendingName;
    private ValueCallback<Uri[]> filePathCb; // selector de imágenes (<input type=file>) para comentarios

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ota = new OtaUpdater(this);
        ota.sanitizeOnStart();
        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", ota.handler(new WebViewAssetLoader.AssetsPathHandler(this)))   // 1º la versión descargada, 2º los assets del APK
                .build();
        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false); // el video arranca solo al abrirlo
        // Endurecimiento del WebView: la interfaz solo necesita su origen appassets, no archivos locales.
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setGeolocationEnabled(false);
        web.setBackgroundColor(0xFF050412);
        web.addJavascriptInterface(new Bridge(), "Native"); // copiar / abrir en Discord / descargar
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (filePathCb != null) filePathCb.onReceiveValue(null);
                filePathCb = cb;
                try {
                    startActivityForResult(p.createIntent(), 9);
                } catch (Exception e) {
                    filePathCb = null;
                    return false;
                }
                return true;
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                return loader.shouldInterceptRequest(r.getUrl()); // null = carga normal (API, Google Fonts...)
            }
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if ("appassets.androidplatform.net".equals(u.getHost())) return false;
                openExternal(u.toString());
                return true;
            }
        });
        ota.markLoading();
        web.loadUrl(START_URL);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == 9) {
            if (filePathCb != null) {
                filePathCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
                filePathCb = null;
            }
            return;
        }
        super.onActivityResult(req, res, data);
    }

    /** Atrás: primero lo gestiona la interfaz (reproductor -> detalle -> lista -> menú); en el menú cierra la app. */
    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.appBack ? window.appBack() : false", value -> {
            if (!"true".equals(value)) MainActivity.super.onBackPressed();
        });
    }

    private void openExternal(String url) {
        try {
            Uri u = Uri.parse(url);
            String sc = u.getScheme();
            if (!"http".equals(sc) && !"https".equals(sc) && !"discord".equals(sc)) return;
            startActivity(new Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            Toast.makeText(this, "No se pudo abrir el enlace", Toast.LENGTH_SHORT).show();
        }
    }

    private void startDownload(String url, String name) {
        try {
            if (url == null || !url.startsWith("https://")) {
                Toast.makeText(this, "Solo se permiten descargas https", Toast.LENGTH_SHORT).show();
                return;
            }
            String safe = name == null || name.isEmpty() ? "embed" : name.replaceAll("[\\\\/:*?\"<>|]", "_");
            safe = safe.replaceAll("^\\.+", "");
            if (safe.length() > 100) safe = safe.substring(0, 100);
            if (safe.isEmpty()) safe = "embed";
            if (safe.toLowerCase(java.util.Locale.ROOT).matches(".*\\.(apk|apks|xapk|dex|jar|exe|bat|sh)$")) {
                Toast.makeText(this, "Tipo de archivo no permitido", Toast.LENGTH_SHORT).show();
                return;
            }
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
            r.setTitle(safe);
            r.addRequestHeader("User-Agent", "Mozilla/5.0");
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safe);
            ((DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE)).enqueue(r);
            Toast.makeText(this, "Descargando " + safe, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "No se pudo descargar", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == 7 && res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED && pendingUrl != null) {
            startDownload(pendingUrl, pendingName);
        }
        pendingUrl = pendingName = null;
    }

    /** Funciones que la interfaz llama como window.Native.xxx(...) */
    private class Bridge {
        /** Versión real instalada (versionName del APK). La interfaz la usa para saber si hay algo más nuevo en GitHub. */
        @JavascriptInterface
        public String getVersion() {
            String o = ota.version();   // si ya se actualizó por dentro, esa es la versión que tienes
            if (!o.isEmpty()) return o;
            try {
                return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            } catch (Exception e) {
                return "";
            }
        }

        /** Actualiza la app por dentro (sin APK): baja el paquete de la interfaz, lo aplica y recarga. Responde a window.__otaProgress / window.__otaResult. */
        @JavascriptInterface
        public void updateContent(final String url, final String version) {
            ota.update(url, version, new OtaUpdater.Listener() {
                @Override
                public void onProgress(final int pct) {
                    runOnUiThread(() -> web.evaluateJavascript("window.__otaProgress&&window.__otaProgress(" + pct + ")", null));
                }

                @Override
                public void onDone(final boolean ok, final boolean needsApk, final String ver, final String error) {
                    runOnUiThread(() -> {
                        try {
                            JSONObject j = new JSONObject();
                            j.put("ok", ok);
                            j.put("needsApk", needsApk);
                            j.put("version", ver);
                            j.put("error", error);
                            web.evaluateJavascript("window.__otaResult&&window.__otaResult(" + j + ")", null);
                        } catch (Exception ignored) {
                        }
                        if (ok) {
                            web.postDelayed(() -> {
                                ota.markLoading();
                                web.loadUrl(START_URL);   // vuelve a cargar con los archivos nuevos
                            }, 1200);
                        }
                    });
                }
            });
        }

        /** La interfaz llama a esto cuando terminó de arrancar bien (si no, el próximo inicio descarta la versión descargada). */
        @JavascriptInterface
        public void otaBootOk() {
            ota.bootOk();
        }

        /**
         * Ya no instala nada por su cuenta (la app no tiene permiso de instalar paquetes).
         * Abre el release de ESTE repositorio en el navegador y es el navegador/sistema quien instala el APK.
         */
        @JavascriptInterface
        public void installApk(final String url) {
            if (!OtaUpdater.isAllowedUrl(url)) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Enlace de actualización no permitido", Toast.LENGTH_LONG).show());
                return;
            }
            runOnUiThread(() -> openExternal(url));
        }

        @JavascriptInterface
        public void copy(final String text) {
            runOnUiThread(() -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("mensaje", text == null ? "" : text));
            });
        }

        @JavascriptInterface
        public void open(final String url) {
            runOnUiThread(() -> openExternal(url));
        }

        @JavascriptInterface
        public void download(final String url, final String name) {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT < 29
                        && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                    pendingUrl = url; pendingName = name;
                    requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 7);
                    return;
                }
                startDownload(url, name);
            });
        }
    }
}
