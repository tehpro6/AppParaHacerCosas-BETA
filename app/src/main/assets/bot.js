// bot.js - capa LÓGICA de la app (sin interfaz): habla con el bot de Render.
// La interfaz (pantallas del .fig) llama a window.Bot.xxx(...). Todo devuelve Promesas.
window.Bot = (function () {
  "use strict";
  const C = window.APP_CONFIG || {};
  const API = C.API || "", KEY = C.API_KEY || "";
  const sleep = ms => new Promise(r => setTimeout(r, ms));
  // sesión de Discord (se guarda en el teléfono)
  const store = {
    get(k) { try { return localStorage.getItem(k); } catch (e) { return null; } },
    set(k, v) { try { v == null ? localStorage.removeItem(k) : localStorage.setItem(k, v); } catch (e) {} },
  };
  const sess = () => store.get("session");
  const setSession = (token, user) => { store.set("session", token); store.set("user", user ? JSON.stringify(user) : null); };

  async function call(method, path, body, opts) {
    opts = opts || {};
    const tries = opts.tries || (method === "GET" ? 4 : 2); // Render puede tardar ~30 s en despertar
    let last;
    for (let i = 0; i < tries; i++) {
      try {
        const init = { method, headers: { "x-api-key": KEY } };
        if (sess()) init.headers["x-session"] = sess();
        if (opts.raw) { init.body = opts.raw; init.headers["content-type"] = opts.type; }
        else if (body !== undefined) { init.body = JSON.stringify(body); init.headers["content-type"] = "application/json"; }
        const r = await fetch(API + path, init);
        const data = await r.json().catch(() => ({}));
        if (r.ok) return data;
        const err = new Error(data.error || ("HTTP " + r.status)); err.status = r.status;
        if (r.status === 401 && /sesi[oó]n/i.test(data.error || "")) window.dispatchEvent(new Event("needlogin"));
        if (r.status >= 400 && r.status < 500) throw err;  // error del usuario: no se reintenta
        last = err;
      } catch (e) { if (e.status) throw e; last = e; }
      if (i < tries - 1) await sleep(3500);
    }
    throw last || new Error("sin conexión");
  }
  const get = (p, o) => call("GET", p, undefined, o);
  const post = (p, b, o) => call("POST", p, b === undefined ? {} : b, o);
  const url = p => API + p + (p.includes("?") ? "&" : "?") + "k=" + encodeURIComponent(KEY); // para <img src>

  // ---- emojis del servidor (el bot los lee con EMOJI_GUILD_ID) ----
  let emojiList = null, emojiMap = null;
  async function emojis() {
    if (emojiList) return emojiList;
    emojiList = (await get("/api/emojis")).items;
    emojiMap = new Map(emojiList.map(e => [e.id, e]));
    return emojiList;
  }
  /** Convierte <:nombre:id> / <a:nombre:id> en <img> (el texto se escapa). Sirve para títulos y comentarios. */
  function renderText(text) {
    const esc = s => String(s).replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" }[c]));
    return String(text || "").split(/(<a?:\w+:\d+>)/g).map(part => {
      const m = part.match(/^<(a?):(\w+):(\d+)>$/);
      if (!m) return esc(part);
      return '<img class="emoji" alt=":' + m[2] + ':" src="https://cdn.discordapp.com/emojis/' + m[3] + "." + (m[1] ? "gif" : "png") + '?size=64">';
    }).join("");
  }

  return {
    me: () => get("/api/me"),
    store, session: sess, setSession,
    user: () => { try { return JSON.parse(store.get("user") || "null"); } catch (e) { return null; } },
    authStart: () => post("/api/auth/start", {}, { tries: 1 }),
    authPoll: state => get("/api/auth/poll?state=" + encodeURIComponent(state), { tries: 1 }),
    logout: async () => { try { await post("/api/auth/logout", {}, { tries: 1 }); } catch (e) {} setSession(null, null); },
    profile: id => get("/api/users/" + id + "/profile"),
    emojis,
    renderText,
    /** Sube un embed: ejecuta lo mismo que /agregar del bot. publish=false => solo se guarda. */
    addEmbed: ({ title, url: link, publish = true }) => post("/api/embeds", { title, url: link, publish }, { tries: 1 }),
    embedSocial: id => get("/api/embeds/" + id + "/social"),
    heart: (id, on) => post("/api/embeds/" + id + "/heart", typeof on === "boolean" ? { on } : {}),
    comments: (id, before) => get("/api/embeds/" + id + "/comments" + (before ? "?before=" + before : "")),
    addComment: (id, { text, imageId }) => post("/api/embeds/" + id + "/comments", { text, image_id: imageId || null }, { tries: 1 }),
    deleteComment: id => post("/api/comments/" + id + "/delete"),
    follow: (userId, on = true) => post("/api/users/" + userId + "/follow", { follow: on }),
    userSocial: userId => get("/api/users/" + userId + "/social"),
    /** file = File de <input type="file"> (máx. 8 MB). Devuelve { id, url }. */
    uploadImage: file => call("POST", "/api/images?name=" + encodeURIComponent(file.name || "imagen"), undefined, { raw: file, type: file.type, tries: 1 }),
    imageSrc: p => url(p),
  };
})();
