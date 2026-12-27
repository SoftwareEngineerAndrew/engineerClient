# EngineerClient SkyBlock API Proxy Worker

Keeps your Hypixel API key **off-machine** and **out of the mod jar** so every EngineerClient player shares **our** API key with automatic temporary caching — preventing Hypixel rate limits when multiple players inspect the same Party Finder listings.

## Features
- **5-minute shared edge cache** (`caches.default`) + **in-memory isolate cache** for profiles (`/get/:uuid`, `/v2/skyblock/profiles`).
- **2-minute secrets cache** (`/secrets/:uuid`), derived from the same shared 5-minute profile entry so `/pv`, PF tooltips, and Clear Breakdown never double-fetch.
- **In-flight request coalescing** so simultaneous lookups for the same UUID from multiple users send only **1** Hypixel API request.
- **Stale-on-limit fallback** (up to 15 min) if Hypixel temporarily responds with `429` or `5xx`.
- **Optional multi-key rotation**: set `HYPIXEL_API_KEY`, and optionally `HYPIXEL_API_KEY_2` / `HYPIXEL_API_KEY_3`.

## 1. Deploy once
```bash
cd worker
npx wrangler deploy
```
Note your deployed URL (for example `https://engineerclient-skyblock-proxy.<your-subdomain>.workers.dev`).

## 2. Set / rotate our Hypixel API key (every 3 days)
Generate a new key at `https://developer.hypixel.net/` and update the secret:
```bash
npx wrangler secret put HYPIXEL_API_KEY
```
(Or update `HYPIXEL_API_KEY` under **Workers & Pages -> Settings -> Variables and Secrets** in the Cloudflare dashboard.)

## 3. Publish the shared URL for all users
Add `"apiProxyUrl"` to the GitHub Release `release-26.3` `update.json`:
```json
{
  "apiProxyUrl": "https://engineerclient-skyblock-proxy.<your-subdomain>.workers.dev"
}
```
Every EngineerClient client automatically discovers `"apiProxyUrl"` from `update.json` at startup (no rebuild or user setup needed). Individual users can still check status with `/adm api status`.

## Routes
- `GET /health` — reports `{ ok, configured, keyCount, profileTtlSec, secretsTtlSec, memEntries }`
- `GET /get/:uuid` — full `/v2/skyblock/profiles?uuid=:uuid` response (5m shared cache, `X-EC-Cache` header)
- `GET /secrets/:uuid` — `{ uuid, secrets }` for `/pv`, Party Finder, and Clear Breakdown (derived from shared cache)
- `GET /v2/skyblock/profiles?uuid=:uuid` — Hypixel-compatible alias
