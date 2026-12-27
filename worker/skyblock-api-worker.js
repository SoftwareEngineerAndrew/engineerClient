/**
 * Cloudflare Worker proxy for Hypixel SkyBlock v2 profiles.
 * Keeps HYPIXEL_API_KEY off-machine as a Worker secret so you can rotate it
 * every 3 days without rebuilding or redistributing the mod jar.
 */
const UUID_RE = /^[0-9a-f]{32}$/i;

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

async function fetchProfiles(uuid, env, ctx, ttlSec = 60) {
  const clean = uuid.replace(/-/g, "").toLowerCase();
  if (!UUID_RE.test(clean)) {
    return json({ cause: "Invalid UUID" }, 400);
  }
  if (!env.HYPIXEL_API_KEY) {
    return json({ cause: "API key not configured on worker" }, 503);
  }

  const cache = caches.default;
  const cacheKey = new Request(`https://cache.engineerclient.local/profiles/${clean}`);
  const cached = await cache.match(cacheKey);
  if (cached) return cached;

  const upstream = await fetch(
    `https://api.hypixel.net/v2/skyblock/profiles?uuid=${clean}`,
    { headers: { "API-Key": env.HYPIXEL_API_KEY, "User-Agent": "EngineerClient-Worker/1.0" } }
  );

  if (upstream.status === 403) {
    return json({ cause: "Hypixel API key expired or invalid (rotate secret HYPIXEL_API_KEY)" }, 503);
  }

  const body = await upstream.text();
  const resp = new Response(body, {
    status: upstream.status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": `public, max-age=${upstream.ok ? ttlSec : 10}`,
      "access-control-allow-origin": "*",
    },
  });

  if (upstream.ok) {
    ctx.waitUntil(cache.put(cacheKey, resp.clone()));
  }
  return resp;
}

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    const path = url.pathname.replace(/\/+$/, "") || "/";

    if (path === "/health") {
      return json({ ok: true, configured: Boolean(env.HYPIXEL_API_KEY) });
    }

    const getMatch = path.match(/^\/get\/([0-9a-f-]+)$/i);
    if (getMatch) {
      return fetchProfiles(getMatch[1], env, ctx, 60);
    }

    if (path === "/v2/skyblock/profiles" || path === "/profiles") {
      const uuid = url.searchParams.get("uuid") || "";
      return fetchProfiles(uuid, env, ctx, 60);
    }

    const secretsMatch = path.match(/^\/secrets\/([0-9a-f-]+)$/i);
    if (secretsMatch) {
      const clean = secretsMatch[1].replace(/-/g, "").toLowerCase();
      const resp = await fetchProfiles(clean, env, ctx, 30);
      if (!resp.ok) return resp;
      const data = await resp.json();
      const profiles = Array.isArray(data.profiles) ? data.profiles : [];
      const selected = profiles.find((p) => p && p.selected) || profiles[0];
      const member = selected?.members?.[clean];
      const secrets = Number(member?.dungeons?.secrets ?? 0);
      return json({ uuid: clean, secrets }, 200, { "cache-control": "public, max-age=30" });
    }

    return json({ cause: "Not found", routes: ["/health", "/get/:uuid", "/secrets/:uuid", "/v2/skyblock/profiles?uuid=:uuid"] }, 404);
  },
};
