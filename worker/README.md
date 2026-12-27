# EngineerClient SkyBlock API Proxy Worker

Keeps your Hypixel API key **off-machine** and **out of the mod jar** so you can rotate it every 3 days without rebuilding or redistributing EngineerClient.

## 1. Deploy once
```bash
cd worker
npx wrangler deploy
```
Note your deployed URL (for example `https://engineerclient-skyblock-proxy.<your-subdomain>.workers.dev`).

## 2. Set / rotate your Hypixel API key (every 3 days)
Generate a new key at `https://developer.hypixel.net/` and update the secret:
```bash
npx wrangler secret put HYPIXEL_API_KEY
```
(Or update `HYPIXEL_API_KEY` under **Workers & Pages -> Settings -> Variables and Secrets** in the Cloudflare dashboard.)

## 3. Point EngineerClient at your worker
In-game, run:
```text
/adm api url https://engineerclient-skyblock-proxy.<your-subdomain>.workers.dev
```
Check status anytime with:
```text
/adm api status
```

## Routes
- `GET /health` — reports `{ ok: true, configured: true|false }`
- `GET /get/:uuid` — full `/v2/skyblock/profiles?uuid=:uuid` response (60s edge cache)
- `GET /secrets/:uuid` — `{ uuid, secrets }` for `/pv`, Party Finder, and Clear Breakdown (30s edge cache)
- `GET /v2/skyblock/profiles?uuid=:uuid` — Hypixel-compatible alias
