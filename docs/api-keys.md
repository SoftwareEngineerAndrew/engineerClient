# Multiple API keys

The mod used to make every keyed request through one key, so a `429` stopped profile lookups,
secrets pulls and party stats until the window reset. This adds a key pool with automatic
failover.

Nothing changes when no keys are configured: requests go out unkeyed, exactly as before.

## Where the keys live

```
<game dir>/config/engineerclient/api-keys.json
```

`docs/api-keys.example.json` is a copy-paste starting point. The file is git-ignored; never commit
real keys.

For development you can skip the file:

- `EC_API_KEYS_JSON` — the whole JSON document as one environment variable.
- `EC_API_KEYS_FILE` — path to a JSON file, if you keep it outside the game directory.

## Schema

```json
{
  "placement": "header",
  "header": "X-API-Key",
  "queryParam": "key",
  "keys": [
    {
      "id": "andrew",
      "owner": "engineerandrew",
      "key": "the-secret",
      "priority": 100,
      "capacityPerMinute": 120
    }
  ]
}
```

| Field | Meaning |
|---|---|
| `placement` | `header` (default), `bearer` or `query`. Where the key is attached. |
| `header` | Header name for `header` placement. Default `X-API-Key`. |
| `queryParam` | Parameter name for `query` placement. Default `key`. |
| `id` | Stable, unique name for the key. Used in logs and `/adm apikeys`. |
| `owner` | Human-readable owner (shown in status output). Defaults to `id`. |
| `key` | The secret. Entries starting with `REPLACE` are skipped. |
| `priority` | Integer tier. Higher tiers are tried first. |
| `capacityPerMinute` | Estimated calls/minute this key can take before the provider rate-limits it. Default `120`. |

`placement` and the names depend on what the provider expects. If you are unsure, start with
`header` / `X-API-Key`, make one request, and check the provider's documentation or a proxy log.

## How a key is chosen

1. Only keys that are not cooling down or disabled are considered.
2. Keys are grouped by `priority`, highest first.
3. Inside the highest tier that still has headroom, the key with the lowest projected load wins:
   `(calls this minute + in-flight requests + this request) / capacityPerMinute`.
4. When every key in a tier is projected at or over its capacity, the next tier is used. If every
   key is saturated, the least-loaded key is still returned rather than dropping the request.

Equal priorities (the example file) spread traffic evenly, which is usually what you want to stay
under per-key limits. Give one key a higher priority when it is a "burn first" key with a larger
budget.

## What happens on a failure

| Failure | Key handling | Retried on the next key? |
|---|---|---|
| `429` | Cooldown, honouring `Retry-After` when present; otherwise 30 s doubling to 1 h | Yes |
| `401` | Disabled for the session | Yes |
| `403` | 5 min doubling to 1 h | Yes |
| `5xx` | 2 s doubling to 60 s | Yes |
| Timeout / connection error | 2 s doubling to 60 s | Yes |
| Other `4xx` (e.g. `404`) | No penalty: the key is fine, the request is not | No |
| Malformed body / other | 5 s doubling to 5 min | Yes |

A success resets that key's failure streak and records the call against its minute budget.

The retry loop is bounded by the number of configured keys, so one request never retries the same
key twice.

## Checking state in game

```
/adm apikeys
```

prints one line per key: owner, `ok` / `cooling Ns` / `disabled`, calls this minute, and in-flight
requests. Secrets are never printed.

## Adding a key

1. Generate the key under the account that will own it (the project account, or a developer's own
   account if the provider allows that).
2. Add an entry to `api-keys.json` with a unique `id`, the `owner`, the secret, a `priority` and a
   realistic `capacityPerMinute`.
3. Restart the game (the file is read once at startup).

## Before you add a key

- Do not reuse a key found in another mod or jar, even an open-source or abandoned one. A key is a
  credential: it belongs to the account that generated it, and using it is unauthorised access that
  can get that account's key revoked or banned.
- Check the provider's terms on sharing keys and on running several keys for one application. Many
  providers treat pooling keys across accounts as circumventing the rate limit. If the per-key limit
  is the problem, ask the provider for a higher limit or a project key first.
- Keys are stored as plain text in the game config directory. Treat that file like a password, and
  revoke a key immediately if it leaks.
