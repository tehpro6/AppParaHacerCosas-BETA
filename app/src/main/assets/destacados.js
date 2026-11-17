// destacados.js - Top de embeds por cuántas veces se usó el MISMO enlace.
//
// Instalación (2 líneas en tu servidor, donde ya montas las rutas /api):
//   const destacados = require('./destacados');
//   destacados.register(app);        // ANTES de la ruta  app.get('/api/embeds/:id', ...)  si no, "top" se toma como un id
//
// Si tu servidor ya valida x-api-key / sesión con un middleware, pásalo:  destacados.register(app, miMiddleware)
// Responde  GET /api/embeds/top?limit=15  ->  { items: [ { id, title, username, user_id, created_at, tags, uses } ] }
// "uses" = cuántos embeds apuntan al mismo enlace; de cada enlace se muestra el embed más antiguo (el original).
// Solo lee la base de datos (readonly): no modifica nada.
const path = require('path');
const Database = require('better-sqlite3');

const DB_FILE = process.env.DB_PATH || path.join(__dirname, 'links.db');
let _db = null, _table = null;

function open() {
  if (_db && _table) return;
  _db = new Database(DB_FILE, { readonly: true, fileMustExist: true });
  // Detecta la tabla de embeds: la que tenga columnas url + title (+ id)
  const tables = _db.prepare("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'").all();
  for (const { name } of tables) {
    const cols = _db.prepare(`PRAGMA table_info("${name.replace(/"/g, '""')}")`).all().map((c) => c.name);
    if (cols.includes('url') && cols.includes('title') && cols.includes('id')) {
      _table = { name, cols };
      return;
    }
  }
  throw new Error('destacados: no encontré la tabla de embeds (con columnas id, title, url) en ' + DB_FILE);
}

/** Mismo enlace aunque cambie el rastreo: sin #hash, sin utm_*, sin www, sin "/" final; los enlaces de Discord CDN pierden su firma (ex/is/hm). */
function normUrl(u) {
  try {
    const p = new URL(String(u || '').trim());
    p.hash = '';
    p.hostname = p.hostname.toLowerCase().replace(/^www\./, '');
    const cdn = /(^|\.)(discordapp\.(com|net)|discordapp\.com)$/.test(p.hostname);
    if (cdn) p.search = '';
    else for (const k of [...p.searchParams.keys()]) if (/^(utm_|fbclid|gclid|igshid|si$|feature$)/i.test(k)) p.searchParams.delete(k);
    return (p.protocol + '//' + p.host + p.pathname.replace(/\/+$/, '') + p.search).toLowerCase();
  } catch { return String(u || '').trim().toLowerCase(); }
}

function getTop(limit = 15) {
  open();
  const t = `"${_table.name.replace(/"/g, '""')}"`;
  const pick = ['id', 'title', 'url', 'username', 'user_id', 'created_at'].filter((c) => _table.cols.includes(c));
  const rows = _db.prepare(`SELECT ${pick.join(', ')} FROM ${t} WHERE url IS NOT NULL AND url != '' ORDER BY id ASC`).all();
  const groups = new Map();
  for (const r of rows) {
    const k = normUrl(r.url);
    const g = groups.get(k);
    if (!g) groups.set(k, { first: r, uses: 1 }); else g.uses++;       // rows va de más viejo a más nuevo: "first" = el original
  }
  const top = [...groups.values()]
    .sort((a, b) => b.uses - a.uses || b.first.id - a.first.id)          // empate: el más reciente primero
    .slice(0, Math.max(1, Math.min(50, limit | 0 || 15)));
  let tagsOf = () => [];
  try { const db = require('./db'); tagsOf = (id) => db.getTags(id) || []; } catch {}
  return top.map(({ first: r, uses }) => ({
    id: r.id, title: r.title, username: r.username, user_id: r.user_id, created_at: r.created_at,
    tags: (() => { try { return tagsOf(r.id); } catch { return []; } })(), uses,
  }));
}

function register(app, guard) {
  const mw = typeof guard === 'function' ? [guard] : [];
  app.get('/api/embeds/top', ...mw, (req, res) => {
    try { res.json({ items: getTop(parseInt(req.query.limit, 10) || 15) }); }
    catch (e) { console.error('[destacados]', e); res.status(500).json({ error: 'No pude calcular el top' }); }
  });
}

module.exports = { register, getTop, normUrl };
