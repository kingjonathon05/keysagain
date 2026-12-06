# Putting the backend online (Mac Studio + Cloudflare Tunnel)

The backend runs on the Mac Studio, listening only on `127.0.0.1:8787`. A Cloudflare Tunnel gives it a public
HTTPS address on your domain. You don't open any router ports. Everything goes through **one hostname**. This
guide uses `keys.example.com`; replace it with your own subdomain everywhere.

| Public URL | Goes to | Protected by |
| --- | --- | --- |
| `https://keys.example.com/mcp` | MCP server | The app's own OAuth (owner password) |
| `https://keys.example.com/oauth/*`, `/.well-known/*` | OAuth server for the Claude app and Hermes | Public by design |
| `https://keys.example.com/api/*` | Phone API, Claude proxy, sync, OMR | Device token from pairing |
| `https://keys.example.com/api/spotify/callback` | Spotify sign-in return | One-time state ticket |
| `https://keys.example.com/health` | Health check | Public |
| `https://keys.example.com/admin*` | Admin page (pair codes, revoke clients, usage) | Cloudflare Access **and** owner password |

All of these map to the same local service: `http://127.0.0.1:8787`.

## 1. Build and configure the backend

```bash
cd ~/Desktop/keysagain
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :backend:buildFatJar
mkdir -p ~/.keysagain/bin ~/.keysagain/logs ~/.keysagain/data
cp backend/build/libs/keysagain-backend.jar ~/.keysagain/bin/
cp backend/backend.env.example ~/.keysagain/backend.env && chmod 600 ~/.keysagain/backend.env
```

Edit `~/.keysagain/backend.env`. Every setting:

| Setting | Value |
| --- | --- |
| `HOST` | `127.0.0.1` (only the tunnel can reach it) |
| `PORT` | `8787` |
| `PUBLIC_BASE_URL` | `https://keys.example.com` (no trailing slash) |
| `KEYSAGAIN_ADMIN_PASSWORD` | A long password (12+ characters). You type it when the Claude app or Hermes connects, and on `/admin`. |
| `KEYSAGAIN_OAUTH_SIGNING_KEY` | Output of `openssl rand -base64 48`. Changing it signs every client out. |
| `KEYSAGAIN_DATA_DIR` | `~/.keysagain/data` (back this folder up) |
| `KEYSAGAIN_TIME_ZONE` | e.g. `Australia/Sydney` |
| `ANTHROPIC_API_KEY` | From console.anthropic.com → API keys. Pay-per-use, separate from your Claude subscription. |
| `ANTHROPIC_MODEL` | Leave the default (`claude-sonnet-5-5`) unless you want another model |
| `SPOTIFY_CLIENT_ID` / `SPOTIFY_CLIENT_SECRET` | From your Development Mode app (step 5) |
| `AUDIVERIS_PATH` | Optional, for sheet music scanning: `/Applications/Audiveris.app/Contents/MacOS/Audiveris` |
| `LLM_DAILY_TOKEN_CAP`, `LLM_DAILY_SPEND_CAP_USD` | Daily limits on Claude usage; set a spend cap you're comfortable with |

The other settings in the template (token lifetimes, pair-code expiry, OMR timeout, per-request token limit and prices) have sensible defaults.

The file lives outside the repo and must never be committed. Check that the server starts:

```bash
java -jar ~/.keysagain/bin/keysagain-backend.jar
```

Open `http://127.0.0.1:8787/health` in a browser on the Mac. If a required setting is missing, the server exits
with code 2 and names the setting.

## 2. Install cloudflared and log in

```bash
brew install cloudflared
```

```bash
cloudflared tunnel login
```

A browser opens. Pick the domain you'll use. This saves `~/.cloudflared/cert.pem`.

## 3. Create the tunnel and its DNS record

```bash
cloudflared tunnel create keysagain
```

This prints a tunnel ID and writes `~/.cloudflared/<TUNNEL_ID>.json` (the tunnel's credentials; keep them private).

```bash
cloudflared tunnel route dns keysagain keys.example.com
```

This adds a proxied CNAME `keys` → `<TUNNEL_ID>.cfargotunnel.com` in Cloudflare DNS. That is the only DNS record you need.

Create `~/.cloudflared/config.yml`:

```yaml
tunnel: keysagain
credentials-file: /Users/YOUR_USER/.cloudflared/<TUNNEL_ID>.json

ingress:
  - hostname: keys.example.com
    service: http://127.0.0.1:8787
    originRequest:
      connectTimeout: 10s
  - service: http_status:404
```

Test it in the foreground:

```bash
cloudflared tunnel run keysagain
```

Open `https://keys.example.com/health` from your phone on mobile data.

## 4. Lock down `/admin` with Cloudflare Access

In the Cloudflare dashboard, go to **Zero Trust → Access → Applications → Add an application → Self-hosted**:

- Application domain: `keys.example.com`, path `admin` (add a second entry with path `admin/*`).
- Policy: **Allow**, include **Emails** → your own email address. Use one-time PIN or Google login.

Do **not** put Access in front of `/mcp`, `/oauth`, `/.well-known`, `/api` or `/health`. The Claude app, Hermes and the
phone can't get through an Access login, and those paths already have their own sign-in.

## 5. Spotify app and redirect URL

1. Go to developer.spotify.com → Dashboard → **Create app** (Development Mode; your account must be Premium).
2. Redirect URI: `https://keys.example.com/api/spotify/callback`. It must match exactly.
3. APIs used: Web API.
4. Under **User Management**, add your own Spotify account's email.
5. Copy the Client ID and Client Secret into `~/.keysagain/backend.env`, then restart the backend (step 7).

## 6. Run both at boot

**Backend:** follow the comments in `backend/launchd/app.keysagain.backend.plist`. Replace `YOUR_USER`, then:

```bash
cp backend/launchd/app.keysagain.backend.plist ~/Library/LaunchAgents/
```

```bash
launchctl bootstrap gui/$(id -u) ~/Library/LaunchAgents/app.keysagain.backend.plist
```

This is a LaunchAgent, so it starts when you log in. Turn on automatic login for your account
(System Settings → Users & Groups → Automatically log in as) so it also starts after a power cut. You can't use
automatic login with FileVault on. In that case, log in once after each restart.

**Tunnel:** install cloudflared as a system service, which starts at boot even before login:

```bash
sudo mkdir -p /etc/cloudflared && sudo cp ~/.cloudflared/config.yml ~/.cloudflared/*.json /etc/cloudflared/
```

Edit `/etc/cloudflared/config.yml` so `credentials-file` points to `/etc/cloudflared/<TUNNEL_ID>.json`. Then:

```bash
sudo cloudflared service install
```

Check it with `sudo launchctl list | grep cloudflared`. Logs are in `/Library/Logs/com.cloudflare.cloudflared.*.log`.

## 7. Keep the Mac Studio awake

```bash
sudo pmset -a sleep 0 disksleep 0 autorestart 1 womp 1
```

This turns off system sleep, restarts after a power failure, and wakes on network. The display can still sleep. Check with `pmset -g`.

To restart the backend after an update (rebuild the jar and copy it to `~/.keysagain/bin/` first):

```bash
launchctl kickstart -k gui/$(id -u)/app.keysagain.backend
```

## 8. Pair the phone

1. Open `https://keys.example.com/admin` (Access login, then the owner password) → **New pair code**.
2. In the app: Settings → **Spotify, Claude and Hermes** → enter `https://keys.example.com` and the code.
3. On the same screen, tap **Connect Spotify**. Spotify's login opens, then returns to the app. Your liked songs and
   playlists appear in Songs after the next sync.

## 9. Add the MCP server to the Claude app

Claude app → Settings → Connectors → **Add custom connector**:

- Name: `Keys Again`
- URL: `https://keys.example.com/mcp`
- Leave the client ID and secret empty, then press Connect, sign in with the owner password, and press Allow.

Enable the connector in a chat and try "how did practice go this week?"

## 10. Add the MCP server to Hermes

In `~/.hermes/config.yaml`, under `mcp_servers`, add an HTTP server with the URL `https://keys.example.com/mcp`.
The exact keys are in the [Hermes MCP docs](https://hermes-agent.nousresearch.com/docs/user-guide/features/mcp).
On first use Hermes opens a browser for the OAuth sign-in (owner password). Plans that Hermes sets show as
"from Hermes" in the app. The client list on `/admin` shows each connected agent and lets you revoke it.

## Checklist

- [ ] `https://keys.example.com/health` works from mobile data
- [ ] `/admin` asks for the Cloudflare Access login first
- [ ] `curl -i https://keys.example.com/mcp -X POST` returns `401` with a `WWW-Authenticate` header
- [ ] The phone is paired, and the coach gives an AI plan (not "local coach")
- [ ] Spotify songs show up in the app
- [ ] The Claude app connector lists the Keys Again tools
- [ ] After a reboot, the backend and the tunnel both come back on their own
