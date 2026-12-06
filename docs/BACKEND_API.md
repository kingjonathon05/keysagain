# Keys Again backend API

The backend (`:backend`, Kotlin + Ktor 3 on Netty) runs on the Mac Studio behind a Cloudflare Tunnel. It holds every
secret (Claude API key, Spotify client secret and refresh token, OAuth signing key) and offers:

| Area | Paths | Who calls it | Auth |
| --- | --- | --- | --- |
| Health | `GET /health` | monitoring | none |
| Pairing | `POST /api/pair` | phone (Connections screen) | one-time pair code |
| Status | `GET /api/status` | phone | device token |
| Claude proxy | `POST /api/llm/complete` | phone (`CoachLlm`) | device token |
| Sync | `POST /api/sync/push`, `GET /api/sync/pull` | phone (`SyncWorker`) | device token |
| Spotify | `POST /api/spotify/login-url`, `GET /api/spotify/status`, `POST /api/spotify/import`, `POST /api/spotify/disconnect` | phone | device token |
| Spotify browser legs | `GET /api/spotify/login`, `GET /api/spotify/callback` | browser | one-time state ticket |
| OMR | `POST /api/omr` | phone (importer) | device token |
| OAuth 2.1 | `/.well-known/*`, `/oauth/register`, `/oauth/authorize`, `/oauth/token`, `/oauth/revoke` | MCP clients | owner password at login |
| MCP | `POST /mcp` | Claude app, Hermes | OAuth access token (JWT) |
| Admin | `GET /admin` and its forms | the owner in a browser | HTTP Basic (owner password); also put it behind Cloudflare Access |

Wire DTOs are shared Kotlin classes in `core/model/src/main/kotlin/app/keysagain/model/remote/BackendApi.kt`, so the phone and
server can't drift. JSON uses kotlinx.serialization: unknown keys are ignored, `null` fields may be omitted.

## Running it

```sh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
mkdir -p ~/.keysagain && cp backend/backend.env.example ~/.keysagain/backend.env && chmod 600 ~/.keysagain/backend.env
# edit ~/.keysagain/backend.env, then either:
./gradlew :backend:run                 # development
./gradlew :backend:buildFatJar         # -> backend/build/libs/keysagain-backend.jar
java -jar backend/build/libs/keysagain-backend.jar
```

To start it at login with launchd, follow the comments in `backend/launchd/app.keysagain.backend.plist`.
The server refuses to start (exit code 2) and says why if a required setting is missing.

## Configuration

Settings come from environment variables, then from `~/.keysagain/backend.env` (override the path with
`KEYSAGAIN_ENV_FILE`). Real environment variables win. Never commit the env file; `backend/backend.env.example` is the template.

| Variable | Required | Default | Meaning |
| --- | --- | --- | --- |
| `PORT` | | `8787` | Local HTTP port cloudflared forwards to. |
| `HOST` | | `127.0.0.1` | Bind address. Keep loopback: only cloudflared needs to reach it. |
| `PUBLIC_BASE_URL` | yes | `http://localhost:8787` | Public HTTPS origin served by the tunnel, no trailing slash. Used as the OAuth issuer, the MCP resource (`<url>/mcp`) and the Spotify redirect URI. |
| `KEYSAGAIN_DATA_DIR` | | `~/.keysagain/data` | Holds `keysagain.db` (SQLite). Back this up. |
| `KEYSAGAIN_TIME_ZONE` | | system zone | IANA zone for "today" (plans, daily caps, summaries). |
| `KEYSAGAIN_ADMIN_PASSWORD` | yes | | Owner password for the OAuth login page and `/admin`. At least 12 characters. |
| `KEYSAGAIN_OAUTH_SIGNING_KEY` | yes | | HMAC-SHA256 key for access tokens, at least 32 bytes (`openssl rand -base64 48`). Changing it signs everyone out. |
| `OAUTH_ACCESS_TOKEN_TTL_SECONDS` | | `3600` | Access token lifetime. |
| `OAUTH_REFRESH_TOKEN_TTL_DAYS` | | `90` | Refresh token lifetime (rotated on every use). |
| `PAIR_CODE_TTL_MINUTES` | | `10` | How long a phone pair code is valid. |
| `ANTHROPIC_API_KEY` | for the AI coach | | Claude API key. Never leaves the server. Without it `/api/llm/complete` answers 503 and the app uses its local coach. |
| `ANTHROPIC_MODEL` | | `claude-sonnet-5-5` | Model for the coach. |
| `ANTHROPIC_BASE_URL` | | `https://api.anthropic.com` | For proxies or testing. |
| `ANTHROPIC_FALLBACKS` | | `default` | `default` sends `fallbacks: "default"` (beta `server-side-fallback-2026-07-01`) so a declined request is retried on a fallback model; `off` disables it. |
| `LLM_DAILY_TOKEN_CAP` | | `300000` | Input + output tokens per day; further calls get 429 `daily_cap_reached`. |
| `LLM_DAILY_SPEND_CAP_USD` | | `2.00` | Estimated spend per day, same effect. |
| `LLM_MAX_TOKENS_PER_REQUEST` | | `4096` | Upper clamp on `maxTokens`. |
| `LLM_INPUT_PRICE_PER_MTOK` / `LLM_OUTPUT_PRICE_PER_MTOK` | | `2.00` / `10.00` | USD per million tokens used for the spend estimate (Sonnet 5.5 list prices). |
| `SPOTIFY_CLIENT_ID` | for Spotify | | From your Development Mode app at developer.spotify.com. |
| `SPOTIFY_CLIENT_SECRET` | | | Optional with PKCE, but recommended; sent as HTTP Basic on token calls. |
| `AUDIVERIS_PATH` | for scanning | | Audiveris executable, e.g. `/Applications/Audiveris.app/Contents/MacOS/Audiveris`. |
| `OMR_TIMEOUT_SECONDS` | | `300` | Per-page recognition timeout. |

Register this redirect URI in the Spotify dashboard: `<PUBLIC_BASE_URL>/api/spotify/callback`.

## Errors

Every non-2xx `/api` response has the body `{"code": "...", "message": "..."}` (`ApiError`). Codes (`ApiErrorCodes`):
`unauthorized`, `bad_request`, `not_configured` (503), `daily_cap_reached` (429), `upstream_error` (502/503),
`refused` (422, Claude declined), `invalid_pair_code` (401), `not_found`, `omr_failed`, `too_many_attempts` (429).
A device request without a valid token gets a bare 401.

## Pairing

1. Open `<PUBLIC_BASE_URL>/admin`, press **New pair code** (or read the code the server logs at start-up while no phone is paired).
2. In the app, Connections: enter the backend address and the code.

`POST /api/pair` `{"code":"ABCD-EF23","deviceName":"Samsung SM-S948B"}` → `{"deviceId":"dev_…","deviceToken":"kad_…"}`.
Codes are single use, expire after `PAIR_CODE_TTL_MINUTES`, and five wrong codes from one address lock it out for 15 minutes.
The phone keeps the token encrypted with an Android Keystore key and sends `Authorization: Bearer kad_…` on every `/api` call.
Revoke a phone on the admin page.

## Claude proxy

`POST /api/llm/complete`

```json
{"system": "You are a piano coach…", "messages": [{"role": "user", "content": "…"}], "maxTokens": 1024}
```

→ `{"text": "…", "model": "claude-sonnet-5-5", "inputTokens": 1234, "outputTokens": 321, "stopReason": "end_turn"}`

Rules: roles are `user`/`assistant`, the first and last message must be `user` (no prefill), at most 400k characters.
The server calls `POST /v1/messages` with `anthropic-version: 2026-10-21` (so no `temperature`/`top_p`/`top_k`), joins the
`text` blocks of the reply, retries once on 429/5xx/529 or a network error, and records every call (device, model, tokens,
estimated cost, status) in `llm_usage`. Daily totals are shown on `/admin` and in `GET /api/status`.

## Sync

The phone is the source of truth for practice data; MCP clients and Spotify add plans, songs, logged practice and
messages. Every record travels as `Stamped<T>` = `{"value": T, "updatedAtMs": 1765000000000, "deleted": false}` and the
**newer `updatedAtMs` wins** on both sides (ties keep the existing copy).

`POST /api/sync/push` (`SyncPushRequest`): `sessions` (`SessionRecord` = `Session` + piece/lesson titles + note),
`skillSnapshots`, `reviewItems`, `plans`, `songs`, `profile`. → `{"accepted": n, "stale": m, "serverTimeMs": …}`.

`GET /api/sync/pull?since=<cursor>` → `SyncPullResponse`: `plans`, `songs`, `sessions` (practice logged by chat) and
`messages` written since the cursor by anyone **other than this device**, plus the new `cursor`. Start with `since=0`.
A pull also re-imports Spotify in the background when the last import is over six hours old.

Record ids: session `Session.id`; skill snapshot `epochDay`; review item `ReviewItem.id`; plan `epochDay`;
song `spotifyTrackId` (songs added by chat without a Spotify id get `manual:<hash of title|artist>`); profile `me`.

On the phone (`SyncEngine`): a ledger (`files/remote/sync-ledger.json`) keeps a content hash and stamp per record.
Push sends records whose hash changed (stamped now); plans are read for today −14 … +14 days. Pull applies plans and
songs that are newer than the ledger stamp, saves logged sessions that don't exist locally (`SessionRepository.save`, no
notes) and adds new coach messages. `SyncWorker` runs every 6 hours on any network, 30 s after a new session is saved,
right after pairing, and from **Sync now**. Deletions are not synced.

## Spotify

1. Phone: `POST /api/spotify/login-url` → `{"url": "<base>/api/spotify/login?state=…", "expiresAtMs": …}` (10 minutes, one use).
2. The app opens it in a Custom Tab; the backend redirects to Spotify's authorize page with PKCE (S256) and scopes
   `user-library-read playlist-read-private playlist-read-collaborative user-read-private`.
3. Spotify redirects to `/api/spotify/callback`; the backend exchanges the code, stores the refresh token in SQLite, shows
   "Spotify connected" and starts an import.
4. The app polls `GET /api/spotify/status` (`SpotifyStatus`) until the import finishes, then syncs; songs reach
   `SongRepository` through the normal pull.

The import reads `/me/tracks` (up to 2000) and up to 100 playlists (`/playlists/{id}/items`, falling back to
`/playlists/{id}/tracks`, up to 500 each), skips episodes and local files, honours `Retry-After`, and **only inserts
songs that aren't already known**, so wishlist status changes made on the phone are never overwritten.
`POST /api/spotify/import` re-imports now; `POST /api/spotify/disconnect` forgets the tokens (imported songs stay).

## OMR (sheet music scanning)

`POST /api/omr` with the raw page as the body and `Content-Type: image/png | image/jpeg | image/tiff | application/pdf`
(or `?ext=png`), max 25 MB. → `200` with `application/vnd.recordare.musicxml+xml` (uncompressed MusicXML; `.mxl` output
is unpacked via `META-INF/container.xml`). Runs `AUDIVERIS_PATH -batch -export -output <tmp> <file>`, one page at a time.
Without Audiveris: `503 not_configured` with a message saying to install it and set `AUDIVERIS_PATH`. Nothing recognised: `422 omr_failed`.
Audiveris (AGPL-3.0) is installed separately on the Mac and is not bundled.

## OAuth 2.1 for MCP clients

Single user: the only resource owner is whoever knows `KEYSAGAIN_ADMIN_PASSWORD`.

- `GET /.well-known/oauth-protected-resource` and `/.well-known/oauth-protected-resource/mcp` (RFC 9728):
  `resource = <base>/mcp`, `authorization_servers = [<base>]`.
- `GET /.well-known/oauth-authorization-server` (RFC 8414; also served at `/.well-known/openid-configuration`).
- `POST /oauth/register` (RFC 7591 dynamic client registration). Redirect URIs must be `https`, loopback `http`
  (RFC 8252) or a private-use scheme. `token_endpoint_auth_method` `none` (default), `client_secret_post` or `client_secret_basic`.
- `GET /oauth/authorize` shows the owner login page. Requires `response_type=code`, an exactly registered
  `redirect_uri` and PKCE `S256`. The `resource` parameter, when sent, must be this server. On success: redirect with
  `code`, `state` and `iss`. Five wrong passwords from one address lock login for 15 minutes.
- `POST /oauth/token`: `authorization_code` (5-minute single-use codes; a replayed code revokes the client's refresh
  tokens) and `refresh_token` (rotated; reusing an old refresh token revokes the client's tokens).
  Access tokens are HS256 JWTs: `iss` = base, `aud` = `<base>/mcp`, `sub` = `owner`, claims `client_id`, `client_name`, `scope` = `mcp`.
- `POST /oauth/revoke` (RFC 7009) for refresh tokens.

A request to `/mcp` without a valid token gets `401` with
`WWW-Authenticate: Bearer realm="keysagain-mcp", resource_metadata="<base>/.well-known/oauth-protected-resource/mcp"`,
which is how the Claude app and Hermes discover the login. Revoking a client on `/admin` stops its tokens immediately.

## MCP server

`POST /mcp`: MCP over **stateless** streamable HTTP (official Kotlin SDK `io.modelcontextprotocol:kotlin-sdk-server:0.16.0`,
JSON responses, protocol `2025-11-25`). `GET`/`DELETE` answer 405 because the server has no sessions or
server-initiated messages. Server name `keys-again`. Every tool returns its result as JSON text plus `structuredContent`;
bad input comes back as a tool error (`isError: true`) with a message the model can act on.

| Tool | Arguments | Does |
| --- | --- | --- |
| `get_practice_summary` | `days` (1–365, default 7) | Sessions, minutes per day, active days, streak, average score, minutes by mode, pieces with weak bars, recent sessions. |
| `get_session_details` | `session_id` | Full summary of one session incl. accuracy, wrong/missed/extra notes, timing tendency, tempo, weak bars, note. |
| `get_skill_radar` | — | Eight axis scores, change over ~a month, weakest/strongest axis, stage and daily-minutes goal. |
| `get_daily_plan` | `date` (`YYYY-MM-DD`, `today`, `tomorrow`; default today) | The plan's blocks, total minutes, note and source. |
| `set_daily_plan` | `date`, `blocks` [{`kind`, `minutes`, `title`, `ref`?}], `note`? | Replaces that day's plan. `source` is `HERMES` when the OAuth client name contains "hermes", otherwise `CLAUDE_APP`. |
| `add_song_to_wishlist` | `title`, `artist`, `spotify_track_id`? | Adds a WANT song unless it is already there. |
| `list_repertoire_due` | — | Review items due today or overdue, oldest first. |
| `log_practice` | `minutes` (1–600), `note`? | Records a FREE_PLAY session and a coach message; both reach the phone on its next pull. |

### Adding it to the Claude app

Settings › Connectors › Add custom connector → name "Keys Again", URL `<PUBLIC_BASE_URL>/mcp`, no client id/secret →
Connect → sign in with the owner password → Allow. Then enable the connector in a chat.

### Adding it to Hermes

Add an HTTP MCP server pointing at `<PUBLIC_BASE_URL>/mcp` in Hermes's config (`~/.hermes/config.yaml`, `mcp_servers`);
Hermes performs the OAuth sign-in in a browser on first use. Plans it sets are labelled as from Hermes when the
`client_name` it registers contains "Hermes" (check the client list on `/admin`). The exact config keys are in the
Hermes MCP docs (https://hermes-agent.nousresearch.com/docs/user-guide/features/mcp); this setup has not been
tested against a live Hermes install.

## Cloudflare notes

Keep `/mcp`, `/oauth/*`, `/.well-known/*`, `/api/*` and `/health` public (they have their own auth); put `/admin*`
behind Cloudflare Access. The server trusts `CF-Connecting-IP` for login rate limiting, so only expose it through
the tunnel (`HOST=127.0.0.1`). Query strings are never logged.

## Storage

One SQLite file (`<data dir>/keysagain.db`, WAL mode): `oauth_clients`, `auth_codes`, `refresh_tokens`, `devices`,
`pair_codes` (secrets stored only as SHA-256 hashes), `records` (sync documents with LWW stamp, origin and pull `seq`),
`llm_usage`, `login_states` (Spotify PKCE), `kv` (Spotify tokens and import status).
