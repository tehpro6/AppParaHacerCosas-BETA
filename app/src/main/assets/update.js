/* update.js — se carga DESPUÉS del script principal de index.html:
   <script src="update.js"></script>
   - Al abrir la app solo avisa si version.json (GitHub) tiene una versión MÁS NUEVA. Si no hay nada, no muestra nada.
   - Cada versión nueva se avisa una sola vez automáticamente (desde Ajustes -> "Actualizar la app" siempre responde).
   - Bloque nuevo "apk-downloaded": pantalla que aparece al descargar el APK y muestra el enlace de esa versión.
   Reemplaza updCheck / updInstall / goBack del script principal (son funciones globales). */
(function () {
  "use strict";
  var $ = function (id) { return document.getElementById(id); };
  var NOTIFIED_KEY = "upd_notified";
  var AUTO_INSTALL = true;   // true: al detectar una versión nueva se descarga e instala sola. false: pregunta primero

  /* ---------- bloque apk-downloaded (pantalla) ---------- */
  var sec = document.createElement("section");
  sec.id = "apkdl"; sec.className = "screen bg-main";
  sec.innerHTML =
    '<div class="back flat" data-back></div>' +
    '<div class="upT">Descarga lista</div>' +
    '<div class="upN" id="adName">App Para Hacer Cosas</div>' +
    '<div class="upV" id="adVer">Versión: -</div>' +
    '<img class="upL" src="img/logo.png" alt="">' +
    '<div class="upD" style="text-align:center;top:calc(392*var(--u));height:auto">' +
      'Si la instalación no empezó sola, abre el archivo descargado o usa este enlace:<br><br>' +
      '<a id="adLink" style="color:var(--link);word-break:break-all;cursor:pointer;text-decoration:underline"></a>' +
    '</div>' +
    '<div class="upB" id="adCopy" style="top:calc(100% - 180*var(--u));color:#43e3ff">Copiar enlace</div>' +
    '<div class="upB" id="adOk" style="top:calc(100% - 134*var(--u))">Aceptar</div>';
  $("app").insertBefore(sec, $("toast"));
  var bk = sec.querySelector(".back"); bk.innerHTML = BACK_SVG; bk.onclick = function () { goBack(); };

  var adUrl = "";
  function apkDownloaded(info) {
    adUrl = info.url || APK_URL;
    $("adName").textContent = info.name || "App Para Hacer Cosas";
    $("adVer").textContent = "Versión: " + (info.version || "-");
    $("adLink").textContent = adUrl;
    show("apkdl");
  }
  $("adLink").onclick = function () { openExternal(adUrl); };
  $("adCopy").onclick = function () { copyText(adUrl); toast("Enlace copiado"); };
  $("adOk").onclick = function () { goBack(); };
  window.apkDownloaded = apkDownloaded;

  /* ---------- volver atrás desde apk-downloaded ---------- */
  var origBack = goBack;
  goBack = function () {
    if (current === "apkdl") { show(stack.pop() || "menu", false); return true; }
    return origBack();
  };
  window.appBack = goBack;

  /* ---------- lee version.json de GitHub ---------- */
  function readVersion() {
    return verJson().catch(function () { return null; });   // verJson ya prueba main y master
  }

  /* ---------- updCheck: solo avisa si hay una versión nueva ---------- */
  updCheck = async function (manual) {
    if (updBusy) return; updBusy = true;
    var row = $("rwUpd"), label = row.textContent;
    if (manual) row.textContent = "Buscando actualizaciones...";
    try {
      var info = await readVersion();
      if (!info || !info.version) throw new Error("sin versión");
      var IV = instVersion(), newer = verCmp(info.version, IV) > 0, seen = "";
      try { seen = localStorage.getItem(NOTIFIED_KEY) || ""; } catch (e) {}
      if (newer) {
        if (manual) updOpen(info);
        else if (current !== "update" && updSkip !== info.version && seen !== info.version) {
          try { localStorage.setItem(NOTIFIED_KEY, info.version); } catch (e) {}
          if (AUTO_INSTALL) {   // se descarga e instala sola, sin tocar "Actualizar"
            toast("Nueva versión " + info.version + ": actualizando...");
            try { localStorage.setItem("upd_installed", info.version); } catch (e) {}
            updInfo = info;
            updInstall(info, function (t) { toast(t); });
          } else updOpen(info);
        }
        /* si ya se avisó de esta versión, no se vuelve a molestar */
      } else if (manual) {
        $("nuVer").textContent = "Versión: " + IV;
        if (info.name) $("nuName").textContent = info.name;
        show("noupdate");
      }
      /* sin versión nueva y no manual: no se muestra nada */
    } catch (e) {
      if (manual) toast("No se pudo buscar actualizaciones");
    }
    updLast = Date.now(); row.textContent = label; updBusy = false;
  };

  /* ---------- updInstall: descarga y luego muestra apk-downloaded ---------- */
  updInstall = async function (info, setTxt) {
    var url = /^https?:\/\//i.test(info.url || "") ? info.url : APK_URL;
    var done = function () { apkDownloaded({ name: info.name, version: info.version, url: url }); };
    var NI = window.NativeInstaller;   // ApkInstaller.kt: permiso de fuentes externas + descarga + "¿Quieres actualizar esta aplicación?"
    if (NI && typeof NI.installApk === "function") {
      if (typeof NI.canInstallApks === "function" && !NI.canInstallApks()) toast("Permite instalar desde esta fuente y vuelve a la app");
      NI.installApk(url); done(); return;
    }
    if (window.Native && typeof Native.installApk === "function") { Native.installApk(url); done(); return; }
    if (window.Native && typeof Native.download === "function") { Native.download(url, APK_NAME); toast("Descargando la actualización..."); done(); return; }
    try {
      var r = await fetch(url); if (!r.ok || !r.body) throw new Error("HTTP " + r.status);
      var total = +r.headers.get("content-length") || 0, rd = r.body.getReader(), parts = [], got = 0;
      for (;;) {
        var x = await rd.read(); if (x.done) break;
        parts.push(x.value); got += x.value.length;
        setTxt(total ? "Descargando " + Math.round(got / total * 100) + "%" : "Descargando...");
      }
      var a = document.createElement("a");
      a.href = URL.createObjectURL(new Blob(parts, { type: "application/vnd.android.package-archive" }));
      a.download = APK_NAME; document.body.appendChild(a); a.click(); a.remove();
      done();
    } catch (e) {
      var b = document.createElement("a"); b.href = url; b.download = APK_NAME; document.body.appendChild(b); b.click(); b.remove();
      done();
    }
  };
})();
