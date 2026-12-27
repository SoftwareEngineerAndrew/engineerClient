/**
 * Cloudflare Worker proxy for Hypixel SkyBlock v2 profiles.
 * - Keeps HYPIXEL_API_KEY (and optional HYPIXEL_API_KEY_2 / HYPIXEL_API_KEY_3) off-machine as Worker secrets.
 * - Shared edge cache (caches.default) + per-isolate memory cache + in-flight request coalescing
 *   so every EngineerClient player querying the same Party Finder player shares a single Hypixel request.
 * - Serves stale cached data (up to 15 min) if Hypixel temporarily rate-limits (429) or errors (5xx).
 */
const UUID_RE = /^[0-9a-f]{32}$/i;
const PROFILE_TTL_SEC = 300; // 5 minutes shared edge cache
const SECRETS_TTL_SEC = 120; // 2 minutes client cache header (derived from shared 5m profile cache)
const STALE_MAX_MS = 15 * 60 * 1000; // 15 minutes stale fallback on 429/5xx
const MEM_MAX_ENTRIES = 512;

const memCache = new Map(); // cleanUuid -> { body, status, expiresAt, staleUntil, fetchedAt }
const inFlight = new Map(); // cleanUuid -> Promise<{ body, status, cacheState }>
let keyCursor = 0;

function json(data, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "access-control-allow-origin": "*",
      ...extraHeaders,
    },
  });
}

function getApiKeys(env) {
  const keys = [];
  if (env.HYPIXEL_API_KEY && String(env.HYPIXEL_API_KEY).trim()) {
    keys.push(String(env.HYPIXEL_API_KEY).trim());
  }
  if (env.HYPIXEL_API_KEY_2 && String(env.HYPIXEL_API_KEY_2).trim()) {
    keys.push(String(env.HYPIXEL_API_KEY_2).trim());
  }
  if (env.HYPIXEL_API_KEY_3 && String(env.HYPIXEL_API_KEY_3).trim()) {
    keys.push(String(env.HYPIXEL_API_KEY_3).trim());
  }
  return keys;
}

function pickApiKey(env) {
  const keys = getApiKeys(env);
  if (keys.length === 0) return "";
  const key = keys[keyCursor % keys.length];
  keyCursor = (keyCursor + 1) % keys.length;
  return key;
}

function storeMem(clean, entry) {
  if (memCache.size >= MEM_MAX_ENTRIES) {
    const oldestKey = memCache.keys().next().value;
    if (oldestKey !== undefined) memCache.delete(oldestKey);
  }
  memCache.set(clean, entry);
}

async function fetchProfilesData(uuid, env, ctx, ttlSec = PROFILE_TTL_SEC) {
  const clean = uuid.replace(/-/g, "").toLowerCase();
  if (!UUID_RE.test(clean)) {
    return { status: 400, body: JSON.stringify({ cause: "Invalid UUID" }), cacheState: "BAD_REQUEST" };
  }
  const keys = getApiKeys(env);
  if (keys.length === 0) {
    return { status: 503, body: JSON.stringify({ cause: "API key not configured on worker" }), cacheState: "UNCONFIGURED" };
  }

  const now = Date.now();
  const mem = memCache.get(clean);
  if (mem && now < mem.expiresAt) {
    return { status: mem.status, body: mem.body, cacheState: "MEM" };
  }

  const cache = caches.default;
  const cacheKey = new Request(`https://cache.engineerclient.local/profiles/${clean}`);
  const cached = await cache.match(cacheKey);
  if (cached) {
    const body = await cached.text();
    storeMem(clean, {
      status: cached.status,
      body,
      expiresAt: now + Math.min(ttlSec, 60) * 1000,
      staleUntil: now + STALE_MAX_MS,
      fetchedAt: now,
    });
    return { status: cached.status, body, cacheState: "HIT" };
  }

  const pending = inFlight.get(clean);
  if (pending) {
    const res = await pending;
    return { ...res, cacheState: "COALESCED" };
  }

  const work = (async () => {
    const apiKey = pickApiKey(env);
    let upstream;
    try {
      upstream = await fetch(
        `https://api.hypixel.net/v2/skyblock/profiles?uuid=${clean}`,
        { headers: { "API-Key": apiKey, "User-Agent": "EngineerClient-Worker/1.1" } }
      );
    } catch (err) {
      if (mem && now < mem.staleUntil) {
        return { status: mem.status, body: mem.body, cacheState: "STALE" };
      }
      return { status: 502, body: JSON.stringify({ cause: "Upstream Hypixel request failed" }), cacheState: "ERROR" };
    }

    if (upstream.status === 403) {
      if (mem && now < mem.staleUntil) {
        return { status: mem.status, body: mem.body, cacheState: "STALE" };
      }
      return {
        status: 503,
        body: JSON.stringify({ cause: "Hypixel API key expired or invalid (rotate secret HYPIXEL_API_KEY)" }),
        cacheState: "KEY_EXPIRED",
      };
    }

    if ((upstream.status === 429 || upstream.status >= 500) && mem && now < mem.staleUntil) {
      return { status: mem.status, body: mem.body, cacheState: "STALE" };
    }

    const body = await upstream.text();
    const ok = upstream.ok;
    const entryTtl = ok ? ttlSec : 15;
    if (ok) {
      const doneAt = Date.now();
      storeMem(clean, {
        status: upstream.status,
        body,
        expiresAt: doneAt + entryTtl * 1000,
        staleUntil: doneAt + STALE_MAX_MS,
        fetchedAt: doneAt,
      });
      const respToCache = new Response(body, {
        status: upstream.status,
        headers: {
          "content-type": "application/json; charset=utf-8",
          "cache-control": `public, max-age=${entryTtl}`,
          "access-control-allow-origin": "*",
        },
      });
      ctx.waitUntil(cache.put(cacheKey, respToCache));
    }
    return { status: upstream.status, body, cacheState: "MISS" };
  })();

  inFlight.set(clean, work);
  try {
    return await work;
  } finally {
    inFlight.delete(clean);
  }
}

function toResponse(result, maxAgeSec) {
  return new Response(result.body, {
    status: result.status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": `public, max-age=${result.status >= 200 && result.status < 300 ? maxAgeSec : 10}`,
      "access-control-allow-origin": "*",
      "x-ec-cache": result.cacheState,
    },
  });
}

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    const path = url.pathname.replace(/\/+$/, "") || "/";

    if (request.method === "OPTIONS") {
      return new Response(null, {
        status: 204,
        headers: {
          "access-control-allow-origin": "*",
          "access-control-allow-methods": "GET, OPTIONS",
          "access-control-allow-headers": "*",
        },
      });
    }

    if (path === "/health") {
      const keys = getApiKeys(env);
      return json({
        ok: true,
        configured: keys.length > 0,
        keyCount: keys.length,
        profileTtlSec: PROFILE_TTL_SEC,
        secretsTtlSec: SECRETS_TTL_SEC,
        memEntries: memCache.size,
      });
    }

    const getMatch = path.match(/^\/get\/([0-9a-f-]+)$/i);
    if (getMatch) {
      const res = await fetchProfilesData(getMatch[1], env, ctx, PROFILE_TTL_SEC);
      return toResponse(res, PROFILE_TTL_SEC);
    }

    if (path === "/v2/skyblock/profiles" || path === "/profiles") {
      const uuid = url.searchParams.get("uuid") || "";
      const res = await fetchProfilesData(uuid, env, ctx, PROFILE_TTL_SEC);
      return toResponse(res, PROFILE_TTL_SEC);
    }

    const secretsMatch = path.match(/^\/secrets\/([0-9a-f-]+)$/i);
    if (secretsMatch) {
      const clean = secretsMatch[1].replace(/-/g, "").toLowerCase();
      const res = await fetchProfilesData(clean, env, ctx, PROFILE_TTL_SEC);
      if (res.status < 200 || res.status >= 300) return toResponse(res, 10);
      let data;
      try {
        data = JSON.parse(res.body);
      } catch {
        return json({ cause: "Malformed upstream JSON" }, 502);
      }
      const profiles = Array.isArray(data.profiles) ? data.profiles : [];
      const selected = profiles.find((p) => p && p.selected) || profiles[0];
      const member = selected?.members?.[clean];
      const secrets = Number(member?.dungeons?.secrets ?? 0);
      return json(
        { uuid: clean, secrets },
        200,
        {
          "cache-control": `public, max-age=${SECRETS_TTL_SEC}`,
          "x-ec-cache": res.cacheState,
        }
      );
    }

    return json(
      {
        cause: "Not found",
        routes: ["/health", "/get/:uuid", "/secrets/:uuid", "/v2/skyblock/profiles?uuid=:uuid"],
      },
      404
    );
  },
};
