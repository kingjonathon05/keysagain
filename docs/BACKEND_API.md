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
| Spotify picks | `GET /api/spotify/playlists`, `PUT /api/spotify/follows`, `GET /api/spotify/search`, `POST /api/spotify/picks`, `DELETE /api/spotify/picks/{trackId}`, `GET /api/spotify/picked` | phone (Find Notes) | device token |
| Find Notes | `GET /api/notes/search` (NDJSON), `GET /api/notes/file/{resultId}`, `GET`/`PUT /api/notes/sources`, `PUT`/`GET /api/notes/library/file/{fileHash}`, `POST`/`GET /api/notes/find-all`, `POST /api/notes/matches/{spotifyTrackId}` | phone (Find Notes) | device token |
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
| `NOTES_POLITE_DELAY_MS` | | `1500` | Find Notes: minimum gap between two requests to the same site. Never below 1500. |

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
`skillSnapshots`, `reviewItems`, `plans`, `songs`, `profile`, and `findNotes` (`FindNotesSyncPush`: `songs` =
`LibrarySong`, `files` = `SongFile`, `matches` = `SpotifyMatch` edits such as hide/confirm). → `{"accepted": n, "stale": m, "serverTimeMs": …}`.
A match edit lands on the picked song when its stamp is newer than the picked song's record; when the phone sends
no `bestResult`/`alternatives` the server keeps its own.

`GET /api/sync/pull?since=<cursor>` → `SyncPullResponse`: `plans`, `songs`, `sessions` (practice logged by chat) and
`messages` written since the cursor by anyone **other than this device**, plus the new `cursor`. Start with `since=0`.
`findNotes` (`FindNotesSyncPull`) carries library songs and files (e.g. saved by find-all or MCP), picked Spotify songs
(with their match status; un-picked songs arrive as tombstones, `deleted: true`) and the current `findAll` status.
A pull also refreshes followed Spotify playlists in the background when the last refresh is over a day old.

Record ids: session `Session.id`; skill snapshot `epochDay`; review item `ReviewItem.id`; plan `epochDay`;
song `spotifyTrackId` (songs added by chat without a Spotify id get `manual:<hash of title|artist>`); profile `me`;
library song `LibrarySong.id`; song file `SongFile.id`; picked song `spotifyTrackId`.

On the phone (`SyncEngine`): a ledger (`files/remote/sync-ledger.json`) keeps a content hash and stamp per record.
Push sends records whose hash changed (stamped now); plans are read for today −14 … +14 days. Pull applies plans and
songs that are newer than the ledger stamp, saves logged sessions that don't exist locally (`SessionRepository.save`, no
notes) and adds new coach messages. `SyncWorker` runs every 6 hours on any network, 30 s after a new session is saved,
right after pairing, and from **Sync now**. Deletions are not synced.

## Spotify

1. Phone: `POST /api/spotify/login-url` → `{"url": "<base>/api/spotify/login?state=…", "expiresAtMs": …}` (10 minutes, one use).
2. The app opens it in a Custom Tab; the backend redirects to Spotify's authorize page with PKCE (S256) and scopes
   `user-library-read playlist-read-private playlist-read-collaborative user-read-private user-top-read user-read-recently-played`.
3. Spotify redirects to `/api/spotify/callback`; the backend exchanges the code, stores the refresh token and the
   granted scopes in SQLite, shows "Spotify connected" and refreshes followed playlists.
4. The app polls `GET /api/spotify/status` (`SpotifyStatus`). `importedSongs` is the number of picked songs,
   `lastImportMs` the last playlist refresh, `importing` true while one runs. `lastError` also says
   **"Reconnect Spotify: …"** when the stored token was granted before `user-top-read` / `user-read-recently-played`
   were added, and explains when Spotify refuses the top-tracks list (see below).

**Your picks only.** Liked songs are no longer imported. Only playlists the user follows here and single songs they
pick become *picked songs* (`PickedSong`, synced as `findNotes.picked`); each is also upserted as a wishlist `Song`
(inserted only if absent, so phone edits are never overwritten) so the rest of the app keeps working.

| Call | Does |
| --- | --- |
| `GET /api/spotify/playlists` | The user's playlists (`/me/playlists`, up to 200) as `SpotifyPlaylist` with `followed`. |
| `PUT /api/spotify/follows` `{"playlistIds": [...]}` | Replaces the followed set, re-reads followed playlists (`/playlists/{id}/items`, falling back to `/tracks`, up to 500 songs each), picks new songs and un-picks songs whose only playlist was dropped. → playlists. |
| `GET /api/spotify/search?q=` | Spotify track search (20) as `SpotifyTrack`, to pick single songs. |
| `POST /api/spotify/picks` `{"trackIds": [...]}` | Picks 1–50 single songs (`/tracks/{id}`); picking a hidden song un-hides it. → all picked songs, ordered. |
| `DELETE /api/spotify/picks/{trackId}` | 204. Un-picks (tombstone). A song still in a followed playlist comes back on the next refresh unless its match is HIDDEN. |
| `GET /api/spotify/picked?range=SHORT|MEDIUM|LONG` | Picked songs sorted by `PickedSong.ORDER` after re-ranking (default MEDIUM). |

Ranking: `GET /me/top/tracks?time_range=short_term|medium_term|long_term` (two pages, ranks 1–100) gives `topRank`;
`GET /me/player/recently-played?limit=50` gives `lastPlayedMs` (tie-break). Both are cached for an hour. If Spotify
answers 403/404 (it has been withdrawing endpoints from development-mode apps), nothing is ranked, the order falls back to
newest first, and `SpotifyStatus.lastError` says *"Spotify no longer shares top tracks with this app, so your picks are
sorted newest first."* Rank changes are written back to the picked records so other devices see them.

Daily: the backend re-reads followed playlists once a day (also on a phone pull when the last refresh is a day old),
then searches notes for new and never-searched picks (find-all, below). `POST /api/spotify/import` refreshes now;
`POST /api/spotify/disconnect` forgets the tokens (picked songs stay). The API honours `Retry-After`.

## Find Notes

Find Notes searches free MIDI sites for a song, checks and scores every file, and keeps a synced library. Wire types are
in `core/model/.../remote/FindNotesApi.kt` and `core/model/.../FindNotes.kt`; analysis and scoring in `:core:songmatch`.

> **Sources are scraped public web pages.** None of the sites has an API; each connector reads the site's public
> search page and may break when the site changes its layout (it then fails only that source, with an error). Files
> are for the owner's personal practice only: they are cached on the Mac and sent only to the paired phone, never
> re-published. MuseScore is link-out only.

| Source | How it is read (layout checked 2026-12-07) |
| --- | --- |
| BitMidi | `bitmidi.com/search?q=title artist` → result links + the page's embedded `initStore` JSON (`downloadUrl` = `/uploads/<id>.mid`). **Its robots.txt disallows `/uploads/` for every agent, so downloads are refused and BitMidi reports `robots.txt doesn't allow downloading files from BitMidi`.** |
| FreeMidi | `freemidi.org/search?q=title` (literal title match: `Don't` finds nothing, `Dont` does) → song cards (title + artist). The file is `getter-<id>`, served only with the song page's session cookie and the page as Referer, so the connector loads the song page first. |
| MidiWorld | `www.midiworld.com/search/?q=title` → `Title (Artist) - download` list; `/download/<id>` is the file. |
| VGMusic | No search page: one listing per console (`/music/console/<maker>/<system>/`) is kept as a 30-day catalogue and searched locally (every fallback query, song name alone and game + song). A search fetches at most 4 missing pages; the background job fills the rest one page every 30 minutes. Candidates carry the song as `title` and the game as `artist`. |
| Mutopia | `www.mutopiaproject.org/cgibin/make-table.cgi?searchingfor=title` → one table per piece with the `.mid`, A4 PDF (`sheetMusicUrl`), licence and `piece-info.cgi` page. Not accent-insensitive (`Für Elise` and `Gymnopedie` find nothing, `Fur Elise` and `Gymnop` do); composers match too. |
| Midis101 | `midis101.com/search/<words>` (path segment; words matched separately, so title + artist works) → `table td a[href=/free-midi/<id>-<slug>]` with the uploader's file name (often glued: `Beatlesletitbe`); `/download/<id>-<slug>` is the file. robots.txt only disallows `/wp-admin/` and `/admin/`. |
| MuseScore | Link-out only: `Done.museScoreSearchUrl` = `https://musescore.com/sheetmusic?text=<query>`. |

**Politeness.** Every request carries `User-Agent: KeysAgainPersonal/0.1 (+personal practice app)`, goes through a
per-host queue (one request at a time, at least `NOTES_POLITE_DELAY_MS` = 1.5 s between requests), times out after 25 s,
and is checked against the site's robots.txt (fetched at most daily per site and kept in SQLite; rules for
`KeysAgainPersonal` apply, else `*`; 4xx = no rules, 5xx/no answer = treat as disallowed for an hour). Downloads are capped at 4 MB.

### Search

`GET /api/notes/search?q=&artist=&durationMs=&sources=BITMIDI,MUTOPIA&low=36&high=96&pianoOnly=false&difficulty=EASY`
→ `200 application/x-ndjson`: one `NotesSearchEvent` per line (`{"type":"result"|"source_done"|"merged"|"done", …}`),
flushed as each source answers. `q` is required (≤200 chars); `sources` defaults to every source; `low`/`high` are the
keyboard range (MIDI notes); `difficulty` filters on the estimate.

Per source, in parallel: listing (cached 30 days per normalised `q|artist` and search-strategy version) → the 8 best
candidates by listing text (title/artist score; entries under 16 of the 40 title points are never downloaded) → download
(cached 30 days, content-addressed) → quality checks → score → filters → merge.

**Listing and fallback queries.** The sites match the search text literally, so the text sent is the title with
brackets, "feat." and " - Remastered…" removed, accents folded and apostrophes/quotes dropped (`Don't Stop Believin'` →
`Dont Stop Believin`, `Für Elise` → `Fur Elise`). When that listing holds no entry worth 30+ title points, the source is
asked again with fallback queries (`NotesQuery.variants()`, at most 5 requests per source, each through the polite
queue), and the listings are merged: for free text without `artist` ("let it be beatles", "ed sheeran shape of you"),
the two sides of an explicit `Title - Artist` / `Title by Artist`, then the text with one or two words dropped from the
end or the start; for title + artist, the artist alone (Mutopia composers, MidiWorld artists); an accented word also
gives its stem before the accent (`Gymnopédie` → `Gymnop`). Fallbacks made only of filler words ("of me") are skipped.

- `result`: a `NotesSearchResult` that passed the checks: valid MIDI; at least 30 s of sounding non-drum notes; the
  chosen piano part fits `low..high` as is or moved by whole octaves (`transposeOctaves`; up to 2 % of notes may stay out).
- `merged` `{removedId, intoId, source}`: the same file (sha-256) came from two sources. The better score stays.
  If the newcomer wins, its `result` is sent first and then `merged` removes the earlier one; if the earlier one wins,
  only `merged` is sent (its `removedId` was never sent) and the client adds `source` to the kept result's `alsoOn`.
- `source_done` `{source, count, error}`: `error` when the source was switched off ("Switched off in settings"),
  robots.txt disallows it, its page layout changed, it timed out, or no file could be downloaded.
- `done` `{total, fromCache, museScoreSearchUrl}`: last line. `fromCache` = every source that answered did so from the cache.

Match score (`MatchBreakdown`, 0–100): title 40 (normalised: lower case, accents, brackets, "feat.", " - Remastered…",
"(Live)", punctuation and "the" removed; token coverage² + precision + Jaro-Winkler/Levenshtein), artist 20 (listing's
artist field, or the artist's words in the title / file name; glued file-name words such as `beatlesletitbe` are split
into the query's words), length 15 (full within 10 % of the Spotify length, 0 at
60 % off), piano-friendly 15 (piano part for both hands 15, one hand 12, melody + chords 10, melody 6), source weight
0–10. **Unknown parts are imputed, not punished:** with no length the length part scores the same share of 15 as the
other parts score of 85; with no artist the artist part scores the title's share of 20. **Free text naming the
artist** ("let it be beatles"): when a listing's artist makes up the start or end of `q`, the rest is scored as the title
and those words as the artist, if that scores higher. Difficulty (EASY/MEDIUM/HARD)
comes from the chosen piano part: onsets per second, notes per chord, each hand's span and the overall range.

`GET /api/notes/file/{resultId}` → the MIDI bytes (`audio/midi`) from the cache (re-downloaded politely if the
cached copy expired; `502 upstream_error` if the site fails). Unknown id → 404.

### Sources

`GET /api/notes/sources` → `List<NotesSourceStatus>` for the six automatic sources (re-reads robots.txt when a day
old). `robotsAllowed` = robots.txt allows the search page *and* the file downloads. Default weights: Mutopia 10,
BitMidi 9, FreeMidi 8, MidiWorld 8, VGMusic 7, Midis101 7.
`PUT /api/notes/sources` `[{"source":"BITMIDI","enabled":false,"weight":5}]` → the new list. MuseScore can't be enabled (400).

### Library files

`PUT /api/notes/library/file/{fileHash}` with the raw MIDI bytes (≤ 8 MB) backs up a phone file: `fileHash` must be
the sha-256 of the body (else 400). → 204. `GET` the same path → the bytes (404 if unknown). Library files are pinned:
the 30-day purge never removes them. Files saved by find-all or MCP are fetched by the phone the same way.

### Find all

`POST /api/notes/find-all` `FindAllRequest` → `FindAllStatus`. Empty `spotifyTrackIds` = every picked song that isn't
hidden, already saved, or searched in the last 7 days (`force` ignores the 7 days). Runs in the background, three songs
at a time (each site still sees one request at a time), searching `title` + `artist` + Spotify length with the given
keyboard range. Best score ≥ `autoSaveThreshold` (default 85) → **FOUND_SAVED**: a `LibrarySong` (with
`spotifyTrackId`) + `SongFile` (`pianoTracks` = the analyser's pick, `matchScore`, `difficulty`) are written to the
sync store and the file is pinned; the wishlist song moves from WANT to HAVE_NOTES. Lower → **REVIEW** with up to 5
`alternatives`. Nothing → **NOT_FOUND**. If every source failed (offline), the song stays NOT_SEARCHED. Calling it while
a run is going adds the new songs to it. `GET /api/notes/find-all` → the status (also in every sync pull).

`POST /api/notes/matches/{spotifyTrackId}` `MatchAction` → the new `SpotifyMatch`:
`CONFIRM` (save `resultId`, default the best), `REJECT` (drop `resultId`, default the best; the next alternative becomes
best, none left = NOT_FOUND), `HIDE`, `UNHIDE` (back to saved / review / not found / not searched), `SEARCH_AGAIN`
(queues it now; returns SEARCHING). Unknown song → 404.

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
| `search_notes` | `query`, `artist`? | Runs a Find Notes search (can take up to a minute) and returns the top 10 results with `result_id`, score, difficulty, source, and any source errors. |
| `save_notes` | `result_id` | Saves that result to the library (LibrarySong + SongFile); the phone downloads it on its next sync. |
| `list_library` | — | Library songs with their file versions. |
| `list_spotify_picks` | `status`? | Picked Spotify songs, most listened first, with find-notes status and best match. |
| `find_notes_for_playlist` | `playlist_name` | Follows the playlist (exact name, or a unique part) if needed and starts find-all for its songs. |
| `find_all_status` | — | Find-all progress. |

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
`llm_usage`, `login_states` (Spotify PKCE), `kv` (Spotify tokens, granted scopes, followed playlists, single picks,
find-all status), and for Find Notes `notes_sources` (switches, weights, last ok/error), `notes_robots`,
`notes_listings`, `notes_files`, `notes_results` and `notes_pages` (30-day caches), `notes_blobs` (index of the file store).
MIDI files live in `<data dir>/notes/blobs/<sha-256>.mid`; cached files are purged after 30 days, library backups are kept.

The admin page has a **Find Notes** card: each source's on/off switch, robots status, last success or error, and the
find-all progress with a button to start it.
