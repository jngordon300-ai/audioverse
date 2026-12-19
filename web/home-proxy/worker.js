// AudioVerse on your own domain (e.g. audioverse.jaygordonai.com).
// Serves the same static browser edition, plus /emby/* forwarded to the Mac Mini through the
// existing Cloudflare Tunnel (media.jaygordonai.com). The tunnel's Access service token lives
// here as a Worker secret, never in the browser.
//
// Fails closed: /emby/* answers only requests carrying a valid Cloudflare Access login for THIS
// hostname (signed JWT, checked against your team's public keys and the app's AUD tag). If any
// setting is missing, /emby/* returns 503 and nothing is forwarded.
//
// Settings (wrangler.jsonc "vars" + `wrangler secret put`):
//   EMBY_ORIGIN            https://media.jaygordonai.com          (var)
//   ACCESS_TEAM_DOMAIN     <your-team>.cloudflareaccess.com        (var)
//   ACCESS_AUD             AUD tag of the Access app for this hostname (secret)
//   CF_ACCESS_CLIENT_ID    service token ID for media.jaygordonai.com  (secret)
//   CF_ACCESS_CLIENT_SECRET service token secret                       (secret)

const PREFIX = "/emby";
// Request headers passed through to Emby; everything else (cookies, Access JWT, CF headers) is dropped.
const PASS_REQ = ["accept", "accept-language", "content-type", "range", "if-none-match", "if-modified-since",
  "x-emby-token", "x-emby-authorization", "authorization", "x-mediabrowser-token"];
const DROP_RES = ["set-cookie", "access-control-allow-origin", "access-control-allow-credentials",
  "access-control-allow-private-network", "private-network-access-name", "private-network-access-id"];

let certs = { at: 0, keys: [] };

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    if (url.pathname !== PREFIX && !url.pathname.startsWith(PREFIX + "/")) return env.ASSETS.fetch(req);

    const missing = ["EMBY_ORIGIN", "ACCESS_TEAM_DOMAIN", "ACCESS_AUD", "CF_ACCESS_CLIENT_ID", "CF_ACCESS_CLIENT_SECRET"].filter(k => !env[k]);
    if (missing.length) return text(503, "Home proxy not configured: " + missing.join(", "));
    if (!(await accessOk(req, env))) return text(401, "Sign in through Cloudflare Access first.");
    if (req.method === "OPTIONS") return new Response(null, { status: 204 }); // same-origin: no CORS needed

    const target = new URL(env.EMBY_ORIGIN.replace(/\/+$/, "") + (url.pathname.slice(PREFIX.length) || "/") + url.search);
    const headers = new Headers();
    for (const h of PASS_REQ) { const v = req.headers.get(h); if (v) headers.set(h, v); }
    headers.set("CF-Access-Client-Id", env.CF_ACCESS_CLIENT_ID);
    headers.set("CF-Access-Client-Secret", env.CF_ACCESS_CLIENT_SECRET);

    let res;
    try {
      res = await fetch(target, { method: req.method, headers, body: ["GET", "HEAD"].includes(req.method) ? undefined : req.body, redirect: "manual" });
    } catch { return text(502, "Couldn't reach the home server through the tunnel."); }
    const out = new Headers(res.headers);
    for (const h of DROP_RES) out.delete(h);
    out.set("Cache-Control", "no-store");
    // Never hand a redirect to the tunnel host back to the browser.
    if (res.status >= 300 && res.status < 400) return text(502, "The home server tried to redirect.");
    return new Response(res.body, { status: res.status, statusText: res.statusText, headers: out });
  }
};

const text = (status, msg) => new Response(msg, { status, headers: { "content-type": "text/plain; charset=utf-8", "cache-control": "no-store" } });

async function accessOk(req, env) {
  const jwt = req.headers.get("Cf-Access-Jwt-Assertion");
  if (!jwt) return false;
  const parts = jwt.split("."); if (parts.length !== 3) return false;
  let header, payload;
  try { header = JSON.parse(b64text(parts[0])); payload = JSON.parse(b64text(parts[1])); } catch { return false; }
  if (header.alg !== "RS256" || !header.kid) return false;
  const now = Math.floor(Date.now() / 1000);
  if (typeof payload.exp !== "number" || payload.exp < now) return false;
  if (typeof payload.nbf === "number" && payload.nbf > now + 60) return false;
  if (payload.iss !== "https://" + env.ACCESS_TEAM_DOMAIN) return false;
  const aud = Array.isArray(payload.aud) ? payload.aud : [payload.aud];
  if (!aud.includes(env.ACCESS_AUD)) return false;
  const jwk = (await keys(env, header.kid)).find(k => k.kid === header.kid);
  if (!jwk) return false;
  try {
    const key = await crypto.subtle.importKey("jwk", jwk, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["verify"]);
    return await crypto.subtle.verify("RSASSA-PKCS1-v1_5", key, b64bytes(parts[2]), new TextEncoder().encode(parts[0] + "." + parts[1]));
  } catch { return false; }
}
async function keys(env, kid) {
  const fresh = Date.now() - certs.at < 3600000;
  if (fresh && certs.keys.some(k => k.kid === kid)) return certs.keys;
  try {
    const r = await fetch(`https://${env.ACCESS_TEAM_DOMAIN}/cdn-cgi/access/certs`);
    if (r.ok) certs = { at: Date.now(), keys: (await r.json()).keys || [] };
  } catch {}
  return certs.keys;
}
function b64bytes(s) { s = s.replace(/-/g, "+").replace(/_/g, "/"); s += "=".repeat((4 - s.length % 4) % 4); return Uint8Array.from(atob(s), c => c.charCodeAt(0)); }
function b64text(s) { return new TextDecoder().decode(b64bytes(s)); }
