// events.js - eventos leídos desde Discord (mensaje EVENT_MESSAGE) + análisis de su html + puntos de juegos por usuario.
// Formato esperado de cada .json (array; también acepta un objeto { "CODE": true/false }):
//   [ { "code": "HALLOWEEN", "name": "Halloween", "available": true, "visible": true, "game": false, "html": "https://...", "OnlyApp": true, "OnlyDiscord": false }, ... ]
//   html = enlace http(s) al html, O "IDdelMensaje/IDdelCanal" de un mensaje de Discord con el .html adjunto
//   available = en ejecución (false = finalizado) · visible = aparece en la lista · game = juego (guarda puntos) · html = enlace al html del evento
const { loadFromIndex, makeLoader, readHTML, isMsgRef } = require('./datamsg');

let client = null;
const byCode = new Map(); // code -> { code, name?, available, ...resto }

/** Normaliza las formas posibles de "disponible". */
const toBool = (v) => v === true || v === 1 || /^(true|si|sí|yes|1|disponible)$/i.test(String(v));

/** Fecha "dd/mm/aaaa" (o cualquier formato que entienda Date) -> milisegundos (0 si no hay). */
function parseFecha(v) {
  const m = String(v || '').match(/^(\d{1,2})[\/\-.](\d{1,2})[\/\-.](\d{4})$/);
  if (m) return Date.UTC(+m[3], +m[2] - 1, +m[1]);
  const t = Date.parse(v); return Number.isNaN(t) ? 0 : t;
}

function normalize(file) {
  if (Array.isArray(file)) return file;
  if (file && typeof file === 'object') {
    return Object.entries(file).map(([code, v]) => (typeof v === 'object' ? { code, ...v } : { code, available: v }));
  }
  return [];
}

const load = makeLoader(async () => {
  const files = await loadFromIndex(client, process.env.EVENT_MESSAGE);
  byCode.clear();
  for (const file of files) {
    for (const ev of normalize(file)) {
      if (!ev || !ev.code) continue;
      byCode.set(String(ev.code).toUpperCase(), {
        ...ev,
        code: String(ev.code).toUpperCase(),
        available: toBool(ev.available),
        visible: ev.visible === undefined ? true : toBool(ev.visible),
        game: toBool(ev.game),
        OnlyApp: toBool(ev.OnlyApp),
        OnlyDiscord: toBool(ev.OnlyDiscord),
        Last: toBool(ev.Last),
        time: parseFecha(ev.fecha),
      });
    }
  }
  console.log(`[events] ${byCode.size} eventos cargados`);
  return [...byCode.values()];
});

function init(c) {
  client = c;
  return load(true).catch((err) => console.error('[events] No se pudieron cargar los eventos:', err));
}

/** Todos los eventos (disponibles o no). */
const all = (force) => load(force);

/** Solo los disponibles. */
const available = async (force) => (await load(force)).filter((e) => e.available);

/** Un evento por código (o null). */
async function get(code) {
  await load();
  return byCode.get(String(code || '').toUpperCase()) ?? null;
}

/** ¿Está disponible este evento? */
async function isAvailable(code) {
  return !!(await get(code))?.available;
}

// ---------------------------------------------------------------- análisis del html de cada evento
const TTL = 10 * 60 * 1000, MAX_BYTES = 2 * 1024 * 1024;
const pages = new Map(); // url -> { at, data }

/** Solo http(s) y nunca hacia la red interna del bot (evita SSRF). */
function safeUrl(u) {
  try {
    const x = new URL(String(u));
    if (!/^https?:$/.test(x.protocol)) return null;
    if (/^(localhost|0\.|10\.|127\.|169\.254\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.|\[?::1\]?$)/i.test(x.hostname)) return null;
    return x.href;
  } catch { return null; }
}
const meta = (h, re) => (h.match(re) || [])[1] || '';
function absolute(src, base) { try { const u = new URL(src, base).href; return /^https?:/i.test(u) ? u : ''; } catch { return /^data:image\//i.test(src || '') ? src : ''; } }

/** Descarga el html del evento y saca título, descripción, imagen (banner) y el contenido. */
async function analyze(link) {
  const byMsg = isMsgRef(link);   // "IDdelMensaje/IDdelCanal": el html es un adjunto de Discord
  const url = byMsg ? null : safeUrl(link);
  if (!byMsg && !url) throw new Error('enlace de evento no válido');
  const key = byMsg ? 'msg:' + String(link).replace(/\s+/g, '') : url;
  const hit = pages.get(key); if (hit && Date.now() - hit.at < TTL) return hit.data;
  let html;
  if (byMsg) {
    try { html = await readHTML(client, link); }
    catch (err) { if (hit) { console.error('[events] fallo al leer el html, uso la copia anterior:', err.message); return hit.data; } console.error('[events] html', link, '->', err.message); throw err; }
    if (Buffer.byteLength(html) > MAX_BYTES) throw new Error('html demasiado grande');
  } else {
    const ctl = new AbortController(), t = setTimeout(() => ctl.abort(), 8000);
    try {
      const r = await fetch(url, { signal: ctl.signal, redirect: 'follow' });
      if (!r.ok) throw new Error('HTTP ' + r.status);
      const buf = Buffer.from(await r.arrayBuffer());
      if (buf.length > MAX_BYTES) throw new Error('html demasiado grande');
      html = buf.toString('utf8');
    } finally { clearTimeout(t); }
  }
  const title = meta(html, /<title[^>]*>([\s\S]*?)<\/title>/i).trim();
  const og = meta(html, /<meta[^>]+(?:property|name)=["'](?:og:image|banner)["'][^>]+content=["']([^"']+)["']/i) || meta(html, /<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["'](?:og:image|banner)["']/i) || meta(html, /<img[^>]+src=["'](?!data:)([^"']+)["']/i);   // la primera imagen que NO sea data: (ej. no el avatar incrustado)
  const data = { title, description: meta(html, /<meta[^>]+name=["']description["'][^>]+content=["']([^"']*)["']/i), image: og ? absolute(og, url || undefined) : '', html };
  pages.set(key, { at: Date.now(), data });
  return data;
}

const imgOk = (u) => (u && /^(https?:|data:image\/)/i.test(u) ? u : '');

/** Último evento en ejecución: el que tenga Last (si hay varios, el de fecha más reciente); si ninguno, el de fecha más reciente. */
function pickFeatured(items) {
  const running = items.filter((e) => e.available && !e.soon);
  const byDate = (arr) => arr.slice().sort((x, y) => y.time - x.time)[0];
  const last = running.filter((e) => e.Last);
  return (last.length ? byDate(last) : byDate(running)) || null;
}

/** Lista para la app. `points` = puntos del usuario (mapa CODE -> { best, total, plays }).
 *  Cada item trae `header` (imagen grande, "Último evento en ejecución") y `banner` (tarjetas de las listas).
 *  `featured` = código del último evento en ejecución. */
async function list(points) {
  const items = await all();
  const out = await Promise.all(items.map(async (e) => {
    let image = imgOk(e.image), summary = '';
    if (e.html) { try { const a = await Promise.race([analyze(e.html), new Promise((_, rj) => setTimeout(() => rj(new Error('lento')), 4000))]); image = image || a.image; summary = a.description; } catch {} }
    const banner = imgOk(e.Banner) || image;
    const header = imgOk(e.Header) || banner;
    const soon = e.time > Date.now(); // fecha a futuro -> "Pronto..."
    return { code: e.code, name: e.name || e.code, available: e.available, visible: e.visible, game: e.game, OnlyApp: e.OnlyApp, OnlyDiscord: e.OnlyDiscord, Last: e.Last, fecha: e.fecha || '', time: e.time, soon, soonText: soon ? 'Pronto...' : '', image: banner, banner, header, summary };
  }));
  const f = pickFeatured(out);
  return { items: out, featured: f ? f.code : null, points: points || {} };
}

/** Página de un evento (el html ya analizado, para ponerlo dentro de la app). */
async function page(code) {
  const e = await get(code); if (!e || !e.html) return null;
  const a = await analyze(e.html);
  return { code: e.code, name: e.name || e.code, game: e.game, title: a.title, image: a.image, html: a.html };
}

// ---------------------------------------------------------------- puntos (se guardan en la información de cuenta del usuario)
const MAX_POINTS = Number(process.env.EVENT_MAX_POINTS) || 1e6;
/**
 * deps.store.get(userId) -> objeto de cuenta (o null) · deps.store.set(userId, obj)
 * Los puntos viven en cuenta.event_points = { CODE: { best, total, plays, updated } }.
 */
async function addScore(deps, userId, code, points, final) {
  const e = await get(code);
  if (!e || !e.available) throw Object.assign(new Error('Evento no disponible'), { status: 404 });
  if (!e.game) throw Object.assign(new Error('Este evento no es un juego'), { status: 400 });
  const p = Math.floor(Number(points));
  if (!Number.isFinite(p) || p < 0 || p > MAX_POINTS) throw Object.assign(new Error('Puntos no válidos'), { status: 400 });
  const acc = (await deps.store.get(userId)) || {};
  const ep = (acc.event_points = acc.event_points || {});
  const cur = (ep[e.code] = ep[e.code] || { best: 0, total: 0, plays: 0 });
  cur.best = Math.max(cur.best, p);
  if (final) { cur.total += p; cur.plays += 1; }
  cur.updated = Date.now();
  await deps.store.set(userId, acc);
  return cur;
}
const pointsOf = async (deps, userId) => ((await deps.store.get(userId)) || {}).event_points || {};

/**
 * Rutas para el servidor (Express). deps = { sessionUser(req) -> { id } | null, store: { get(id), set(id, obj) } }
 *   GET  /api/events              lista (con los puntos del usuario si hay sesión)
 *   GET  /api/events/:code/page   html analizado del evento
 *   POST /api/events/:code/score  { points, final }  -> { best, total, plays }
 */
function registerRoutes(app, deps) {
  const fail = (res, e) => res.status(e.status || 500).json({ error: e.message || 'Error' });
  app.get('/api/events', async (req, res) => {
    try { const u = deps.sessionUser(req); res.json(await list(u ? await pointsOf(deps, u.id) : {})); } catch (e) { fail(res, e); }
  });
  app.get('/api/events/:code/page', async (req, res) => {
    try { const p = await page(req.params.code); if (!p) return res.status(404).json({ error: 'Evento no encontrado' }); res.json(p); } catch (e) { fail(res, e); }
  });
  app.post('/api/events/:code/score', async (req, res) => {
    try {
      const u = deps.sessionUser(req); if (!u) return res.status(401).json({ error: 'Inicia sesión para guardar tus puntos' });
      res.json(await addScore(deps, u.id, req.params.code, req.body && req.body.points, !!(req.body && req.body.final)));
    } catch (e) { fail(res, e); }
  });
}

module.exports = { init, all, available, get, isAvailable, analyze, list, page, addScore, pointsOf, registerRoutes };
