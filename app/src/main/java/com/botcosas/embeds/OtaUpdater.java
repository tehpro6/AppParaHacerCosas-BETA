package com.botcosas.embeds;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.util.Base64;
import android.webkit.WebResourceResponse;

import androidx.webkit.WebViewAssetLoader;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Actualización "en caliente": en vez de descargar un APK y pasar por el instalador del sistema,
 * descarga appparahacercosas-assets.zip (la carpeta assets/ completa: index.html, bot.js, img...),
 * lo descomprime en el almacenamiento interno de la app y desde ese momento el WebView sirve esos
 * archivos en lugar de los que vienen dentro del APK.
 *
 * - Si el zip pide un shell más nuevo (minShell en su version.json) NO se aplica y se avisa
 *   (needsApk) para que la interfaz use el camino antiguo del APK.
 * - Si se instala un APK nuevo, se borran los archivos descargados (los del APK son más nuevos).
 * - Si una versión descargada no llega a arrancar (la interfaz no confirma con otaBootOk()),
 *   en el siguiente arranque se descarta y se vuelve a los archivos del APK.
 */
public class OtaUpdater {
    /** Sube este número solo cuando cambies código NATIVO (Java/manifest) del que dependa la interfaz nueva. */
    public static final int SHELL_VERSION = 1;

    public interface Listener {
        void onProgress(int pct);
        void onDone(boolean ok, boolean needsApk, String version, String error);
    }

    /** Solo se aceptan actualizaciones publicadas en ESTE repositorio (antes valía cualquier repo de github.com). */
    private static final String ALLOWED_PREFIX = "https://github.com/tehpro6/App-Para-Hacer-Cosas/releases/";

    /**
     * Clave PÚBLICA (ECDSA P-256, formato X.509 en Base64) con la que se comprueba la firma del paquete de interfaz.
     * La clave privada vive solo en el secret OTA_SIGNING_KEY de GitHub. Mira SEGURIDAD.md para generarla.
     * Si está vacía, NO se aplica ninguna actualización por dentro (falla cerrado).
     */
    private static final String OTA_PUBLIC_KEY = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAELdmr4syUesgZ80Kv9iqYDOK77eDpX8W9ueFOmsFrqkaaYXwW2qYMUOfwG/+W4jLyT1AU6ie6gmo+nqSr+lVIWg==";

    /** Extensiones permitidas dentro del paquete descargado: nada ejecutable más allá de la propia interfaz web. */
    private static final java.util.Set<String> ALLOWED_EXT = new java.util.HashSet<>(java.util.Arrays.asList(
            "html", "htm", "js", "json", "css", "png", "jpg", "jpeg", "gif", "webp", "svg", "woff", "woff2", "ttf", "txt"));

    public static boolean isAllowedUrl(String url) {
        return url != null && url.startsWith(ALLOWED_PREFIX);
    }

    private static final long MAX_ZIP = 80L << 20;
    private static final long MAX_TOTAL = 150L << 20;
    private static final int MAX_ENTRIES = 3000;

    private final Activity ctx;
    private final SharedPreferences prefs;
    private final File base;
    private volatile File active;     // carpeta con la versión descargada, o null si se usan los assets del APK
    private volatile boolean busy;

    public OtaUpdater(Activity ctx) {
        this.ctx = ctx;
        this.prefs = ctx.getSharedPreferences("ota", Activity.MODE_PRIVATE);
        this.base = new File(ctx.getFilesDir(), "ota");
    }

    /** Llamar en onCreate, antes de crear el WebView. */
    public void sanitizeOnStart() {
        File cur = new File(base, "current");
        boolean has = new File(cur, "index.html").isFile();
        if (has && (prefs.getBoolean("pending", false) || prefs.getLong("apkCode", -1L) != apkCode())) {
            wipe();
            has = false;
        }
        deleteRec(new File(base, "tmp"));
        deleteRec(new File(base, "old"));
        deleteRec(new File(base, "download.zip"));
        active = has ? cur : null;
    }

    /** Versión de la interfaz descargada ("" si se usan los assets del APK). */
    public String version() {
        return active != null ? prefs.getString("version", "") : "";
    }

    /** Llamar justo antes de cargar la página: si falla el arranque, el próximo inicio vuelve a los assets del APK. */
    public void markLoading() {
        if (active != null) prefs.edit().putBoolean("pending", true).commit();
    }

    /** La interfaz llega hasta aquí cuando arrancó bien. */
    public void bootOk() {
        prefs.edit().putBoolean("pending", false).apply();
    }

    /** PathHandler para WebViewAssetLoader: primero la versión descargada, si no existe el archivo, los assets del APK. */
    public WebViewAssetLoader.PathHandler handler(final WebViewAssetLoader.PathHandler fallback) {
        return path -> {
            File root = active;
            if (root != null && path != null && !path.isEmpty()) {
                try {
                    File f = new File(root, path);
                    if (f.getCanonicalPath().startsWith(root.getCanonicalPath() + File.separator) && f.isFile()) {
                        String mime = mime(path);
                        Map<String, String> h = new HashMap<>();
                        h.put("Cache-Control", "no-cache");
                        return new WebResourceResponse(mime, mime.startsWith("text/") || mime.contains("json") || mime.contains("javascript") ? "UTF-8" : null,
                                200, "OK", h, new FileInputStream(f));
                    }
                } catch (IOException ignored) {
                }
            }
            return fallback.handle(path);
        };
    }

    /** Descarga y aplica la actualización en un hilo aparte. url: solo https://github.com/ . */
    public void update(final String url, final String expectedVersion, final Listener l) {
        if (!isAllowedUrl(url)) {
            l.onDone(false, false, "", "Enlace de actualización no permitido");
            return;
        }
        if (busy) return;
        busy = true;
        new Thread(() -> {
            File zip = new File(base, "download.zip");
            File tmp = new File(base, "tmp");
            try {
                base.mkdirs();
                download(url, zip, l);
                // Firma: el .sig se publica junto al zip. Sin firma válida no se descomprime ni se aplica nada.
                verifySignature(zip, downloadSmall(url + ".sig", 4096));
                unzip(zip, tmp);
                if (!new File(tmp, "index.html").isFile()) throw new IOException("El paquete descargado no tiene index.html");

                String ver = expectedVersion == null ? "" : expectedVersion.trim();
                int minShell = 0;
                File vj = new File(tmp, "version.json");
                if (vj.isFile()) {
                    try {
                        JSONObject j = new JSONObject(readAll(vj));
                        minShell = j.optInt("minShell", 0);
                        if (ver.isEmpty()) ver = j.optString("version", "").trim();
                    } catch (Exception ignored) {
                    }
                }
                if (minShell > SHELL_VERSION) {
                    deleteRec(tmp);
                    deleteRec(zip);
                    finish(l, false, true, ver, "");
                    return;
                }

                // cambio atómico: current -> old, tmp -> current
                File cur = new File(base, "current"), old = new File(base, "old");
                deleteRec(old);
                if (cur.exists() && !cur.renameTo(old)) throw new IOException("No se pudo reemplazar la versión anterior");
                if (!tmp.renameTo(cur)) {
                    if (old.exists()) old.renameTo(cur);
                    throw new IOException("No se pudo guardar la nueva versión");
                }
                deleteRec(old);
                deleteRec(zip);
                prefs.edit().putString("version", ver).putLong("apkCode", apkCode()).putBoolean("pending", false).commit();
                active = cur;
                finish(l, true, false, ver, "");
            } catch (Exception e) {
                deleteRec(tmp);
                deleteRec(zip);
                finish(l, false, false, "", e.getMessage() == null ? e.toString() : e.getMessage());
            } finally {
                busy = false;
            }
        }, "ota-update").start();
    }

    private void finish(Listener l, boolean ok, boolean needsApk, String ver, String err) {
        l.onDone(ok, needsApk, ver, err);
    }

    private void download(String url, File dest, Listener l) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "AppParaHacerCosas");
        try {
            int code = c.getResponseCode();   // sigue las redirecciones de GitHub (release -> CDN)
            if (code != 200) throw new IOException("HTTP " + code + " (¿el release tiene appparahacercosas-assets.zip?)");
            long len = c.getContentLengthLong();
            if (len > MAX_ZIP) throw new IOException("El paquete es demasiado grande");
            long got = 0;
            int lastPct = -1;
            byte[] buf = new byte[32 * 1024];
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(dest)) {
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    got += n;
                    if (got > MAX_ZIP) throw new IOException("El paquete es demasiado grande");
                    if (len > 0) {
                        int pct = (int) (got * 100 / len);
                        if (pct != lastPct && pct % 5 == 0) {
                            lastPct = pct;
                            l.onProgress(pct);
                        }
                    }
                }
            }
            if (got < 1000) throw new IOException("Descarga incompleta");
        } finally {
            c.disconnect();
        }
    }

    private byte[] downloadSmall(String url, int max) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        try {
            if (c.getResponseCode() != 200) throw new IOException("No se encontró la firma del paquete (.sig) en el release");
            try (InputStream in = c.getInputStream()) {
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                byte[] b = new byte[1024];
                int n;
                while ((n = in.read(b)) > 0) {
                    bo.write(b, 0, n);
                    if (bo.size() > max) throw new IOException("Firma demasiado grande");
                }
                return bo.toByteArray();
            }
        } finally {
            c.disconnect();
        }
    }

    private void verifySignature(File zip, byte[] sig) throws IOException {
        if (OTA_PUBLIC_KEY.isEmpty()) throw new IOException("Falta la clave pública de actualizaciones en la app");
        try {
            PublicKey pk = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(Base64.decode(OTA_PUBLIC_KEY, Base64.DEFAULT)));
            java.security.Signature v = java.security.Signature.getInstance("SHA256withECDSA");
            v.initVerify(pk);
            byte[] buf = new byte[32 * 1024];
            try (InputStream in = new FileInputStream(zip)) {
                int n;
                while ((n = in.read(buf)) > 0) v.update(buf, 0, n);
            }
            if (!v.verify(sig)) throw new IOException("La firma del paquete no es válida: actualización rechazada");
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("No se pudo verificar la firma del paquete");
        }
    }

    private void unzip(File zip, File dest) throws IOException {
        deleteRec(dest);
        dest.mkdirs();
        String root = dest.getCanonicalPath() + File.separator;
        long total = 0;
        int count = 0;
        byte[] buf = new byte[32 * 1024];
        try (ZipInputStream zin = new ZipInputStream(new BufferedInputStream(new FileInputStream(zip)))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                if (++count > MAX_ENTRIES) throw new IOException("El paquete tiene demasiados archivos");
                File out = new File(dest, e.getName().replace('\\', '/'));
                String cp = out.getCanonicalPath() + (e.isDirectory() ? File.separator : "");
                if (!cp.startsWith(root)) throw new IOException("El paquete tiene una ruta no permitida");
                if (e.isDirectory()) {
                    out.mkdirs();
                    continue;
                }
                String nm = e.getName().toLowerCase(Locale.ROOT);
                int dot = nm.lastIndexOf('.');
                if (dot < 0 || !ALLOWED_EXT.contains(nm.substring(dot + 1))) throw new IOException("El paquete contiene un tipo de archivo no permitido");
                File parent = out.getParentFile();
                if (parent != null) parent.mkdirs();
                try (OutputStream os = new FileOutputStream(out)) {
                    int n;
                    while ((n = zin.read(buf)) > 0) {
                        total += n;
                        if (total > MAX_TOTAL) throw new IOException("El paquete descomprimido es demasiado grande");
                        os.write(buf, 0, n);
                    }
                }
            }
        }
    }

    private void wipe() {
        deleteRec(new File(base, "current"));
        prefs.edit().remove("version").remove("apkCode").putBoolean("pending", false).commit();
        active = null;
    }

    @SuppressWarnings("deprecation")
    private long apkCode() {
        try {
            PackageInfo p = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? p.getLongVersionCode() : p.versionCode;
        } catch (Exception e) {
            return -2L;
        }
    }

    private static String readAll(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return bo.toString("UTF-8");
        }
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.isDirectory() ? f.listFiles() : null;
        if (kids != null) for (File k : kids) deleteRec(k);
        f.delete();
    }

    private static String mime(String p) {
        String l = p.toLowerCase(Locale.ROOT);
        int i = l.lastIndexOf('.');
        String ext = i < 0 ? "" : l.substring(i + 1);
        switch (ext) {
            case "html": case "htm": return "text/html";
            case "js": return "application/javascript";
            case "json": return "application/json";
            case "css": return "text/css";
            case "png": return "image/png";
            case "jpg": case "jpeg": return "image/jpeg";
            case "gif": return "image/gif";
            case "webp": return "image/webp";
            case "svg": return "image/svg+xml";
            case "woff": return "font/woff";
            case "woff2": return "font/woff2";
            case "ttf": return "font/ttf";
            case "txt": return "text/plain";
            default: return "application/octet-stream";
        }
    }
}
