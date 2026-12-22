# SUPER MIXED MULTI MODEL — Cloudflare Smart Gateway ($0.00 Free Tier)

Zero-cost edge proxy and multi-key failover server designed for **Cloudflare Workers Free Plan** (100k req/day, 10 ms CPU budget, zero-buffering SSE pass-through).

## Features
- `POST /v1/chat/completions` — OpenAI-compatible SSE & JSON proxy (`auto`, `coding`, `fast`, `vision`, or explicit `provider/model-id`)
- `GET /v1/models` — Remote Dynamic Free-Tier Model Registry (update model IDs without rebuilding the Android APK)
- `GET /v1/health` — Public health check with boolean-only provider availability
- **Multi-key backup pool + instant failover** on HTTP `429`/`402`/`401`/`403`/`408`/`5xx`/TTFB timeout
- **Strict `$0.00` Free-Only Guard** — rejects OpenRouter slugs without `:free` and blocks paid-only providers
- **Optional Cloudflare AI Gateway** — set `CF_ACCOUNT_ID` and `CF_GATEWAY_ID` for free caching, analytics, and rate-limiting

## 3-Step Deployment

```bash
cd cloudflare-smart-gateway
npm install
npx wrangler login

# Set your client token and comma-separated provider keys (NEVER commit keys!)
npx wrangler secret put GATEWAY_CLIENT_TOKEN
npx wrangler secret put GROQ_API_KEYS
npx wrangler secret put GEMINI_API_KEYS
npx wrangler secret put OPENROUTER_API_KEYS
npx wrangler secret put CEREBRAS_API_KEYS
npx wrangler secret put MISTRAL_API_KEYS
npx wrangler secret put NVIDIA_NIM_API_KEYS

npx wrangler deploy
```

Paste the deployed `https://super-mixed-smart-gateway.<subdomain>.workers.dev` URL and your `GATEWAY_CLIENT_TOKEN` into **SUPER MIXED MULTI MODEL -> Settings -> Smart Proxy Server (Cloudflare)** and tap **Test Connection & Sync Models**.

## Local Verification
```bash
npm run typecheck
npm test
npm run deploy:dry-run
```
