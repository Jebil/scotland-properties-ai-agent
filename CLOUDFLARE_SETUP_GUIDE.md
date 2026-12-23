# Cloudflare Tunnel & Zero Trust Setup Guide

How **Scotland Properties** is exposed via **Cloudflare Tunnel** (`cloudflared`) today, plus step-by-step instructions for optionally enabling **Cloudflare Zero Trust Access** (Email One-Time PIN or Google OAuth 2.0) when you want per-user remote login.

---

## 1. Current Active Setup (How Cloudflare Works Today)

Right now, remote access uses a **Cloudflare Tunnel + Local Session Passcode auth** (`cf.access.enabled=false`). Cloudflare Zero Trust JWT enforcement is built into the backend and ready to switch on later, but disabled by default.

```mermaid
flowchart LR
    USER["Browser / Mobile"]
    EDGE["Cloudflare Edge (homes.jebilkuruvila.stream or *.trycloudflare.com)"]
    TUN["cloudflared Runner (start-cloudflare-tunnel.ps1 -> app-platform infra)"]
    GUARD["LocalRequestGuardFilter (ALLOWED_HOSTS + Origin check)"]
    AUTH["LocalSessionAuthService (PA_LOCAL_SESSION, cf.access.enabled=false)"]
    APP["Spring Boot App (:8080)"]

    USER -->|"HTTPS"| EDGE -->|"Outbound Tunnel"| TUN -->|"HTTP :8080"| GUARD --> AUTH --> APP
```

### Launch Flow
Double-click **`run-app-tunnel.cmd`** (or run `.\run-app.ps1 -PublicTunnel`). The launcher reads gitignored configuration in precedence order:
1. **Shared platform config:** `C:\Dev\app-platform\infra\cloudflare-tunnel.local.properties` (`tunnel.token`, optional shared `cf.access.team-domain` / `cf.access.admin-emails`)
2. **App-local config:** `cloudflare-tunnel.local.properties` (copy from [cloudflare-tunnel.local.properties.example](cloudflare-tunnel.local.properties.example): `public.hostname`, `public.url`, `local.admin.password`, `cf.access.*`)
3. **Environment variables:** `ALLOWED_HOSTS`, `LOCAL_ADMIN_PASSWORD`, `CF_ACCESS_*` (always take precedence over properties files)

### Key Current Behaviours
- **Named Tunnel vs. Quick Tunnel fallback:**
  - If `tunnel.token` is set (in either properties file), `run-app.ps1` appends `public.hostname` (e.g. `homes.jebilkuruvila.stream`) to `ALLOWED_HOSTS`.
  - If `tunnel.token` is blank, `start-cloudflare-tunnel.ps1` falls back to a temporary free **Quick Tunnel** and `run-app.ps1` appends `*.trycloudflare.com` to `ALLOWED_HOSTS`.
- **Shared tunnel runner:** [start-cloudflare-tunnel.ps1](start-cloudflare-tunnel.ps1) is a thin wrapper delegating to `C:\Dev\app-platform\infra\start-cloudflare-tunnel.ps1` with `-PropsFile cloudflare-tunnel.local.properties`.
- **Authentication:** `cf.access.enabled=false` — users sign in with the local passcode (`local.admin.password` overrides the default `2026`; the launcher prints a warning if the default `2026` is still used on a public tunnel).
- **Critical Host header rule:** In Cloudflare Tunnel Public Hostname **HTTP Settings**, always leave **HTTP Host Header** **blank**. [LocalRequestGuardFilter.java](src/main/java/com/scotland/propertyagent/config/LocalRequestGuardFilter.java) checks that browser `Origin` matches `Host`; rewriting `Host` to `localhost` causes `POST`/`PUT`/`DELETE` requests to fail with `403 Cross-origin request rejected`.
- **Keep private services loopback-only:** PostgreSQL (`5432`) and `llama.cpp` (`8081` GPU chat/vision, `8082` CPU embeddings) must remain bound to `127.0.0.1` and never be exposed as Cloudflare public hostnames.

### Tunnel Operations
```powershell
.\start-cloudflare-tunnel.ps1 -Status    # Check tunnel status
.\start-cloudflare-tunnel.ps1 -UrlOnly   # Print active public HTTPS URL
.\start-cloudflare-tunnel.ps1 -Stop      # Stop running tunnel
```

---

## 2. Creating or Updating a Named Tunnel in Cloudflare

1. Open **Cloudflare Zero Trust Dashboard** (`https://one.dash.cloudflare.com/`) → **Networks** → **Tunnels** → **Create a tunnel**.
2. Choose **Cloudflared**, name it (e.g. `scotland-homes-pc`), and click **Save tunnel**.
3. Copy the tunnel token and store it in your **gitignored** `cloudflare-tunnel.local.properties` (or the shared `C:\Dev\app-platform\infra\cloudflare-tunnel.local.properties`):
   ```properties
   tunnel.token=<your-tunnel-token>
   public.hostname=homes.yourdomain.com
   public.url=https://homes.yourdomain.com
   local.admin.password=<strong-passcode>
   ```
   *(Never commit `cloudflare-tunnel.local.properties` or tokens to git.)*
4. Under the tunnel's **Public Hostname** tab → **Add a public hostname**:
   - **Subdomain:** `homes` (and select your domain)
   - **Path:** *(leave blank)*
   - **Service Type:** `HTTP`
   - **URL:** `127.0.0.1:8080`
   - **Additional application settings → HTTP Settings → HTTP Host Header:** **leave blank**
5. Save the hostname (Cloudflare automatically creates the proxied CNAME record).

*(Alternatively, for an always-on host, install `cloudflared` as a service via `cloudflared.exe service install <TOKEN>` on Windows or `sudo cloudflared service install <TOKEN>` on Ubuntu/Linux.)*

---

## 3. Optional Upgrade — Enabling Cloudflare Zero Trust Access

Switch from shared passcode login to per-user Cloudflare Zero Trust authentication (Free tier: up to 50 users). First note your **Team Domain** in **Zero Trust** → **Settings** → **Custom Pages** (e.g. `myteam.cloudflareaccess.com`).

### Choose a Login Method

#### Option A — Email One-Time PIN (Cloudflare Alone, Simplest)
No external OAuth provider needed:
1. Go to **Zero Trust** → **Settings** → **Authentication** → **Login methods**.
2. Enable **One-time PIN**.
3. Invited users enter their email at login and receive a short-lived sign-in code from Cloudflare.

#### Option B — Google OAuth 2.0
1. Open [Google Cloud Console](https://console.cloud.google.com/) → **APIs & Services → OAuth consent screen**:
   - Choose **External** (works with personal `@gmail.com`), add **Authorized domain** `cloudflareaccess.com`, and add allowed emails under **Test users** (or publish the app).
2. Go to **Credentials → Create Credentials → OAuth client ID** (`Web application`):
   - **Authorized JavaScript origins:** `https://<your-team>.cloudflareaccess.com`
   - **Authorized redirect URIs:** `https://<your-team>.cloudflareaccess.com/cdn-cgi/access/callback`
   - *(Use your Cloudflare team domain — **not** `homes.yourdomain.com`.)*
3. In **Zero Trust** → **Settings** → **Authentication** → **Login methods** → **Add new** → **Google**, paste the **Client ID** and **Client Secret**, save, and click **Test**.

### Create the Self-Hosted Access Application
1. Go to **Access** → **Applications** → **Add an application** → **Self-hosted**.
2. Set **Application domain** to `homes` + your domain, leaving **Path** empty (so `/`, `/api/**`, and `/property-media/**` are all protected).
3. Select your identity provider(s) (**One-time PIN** and/or **Google**).
4. Add an **Allow** policy restricting access to explicit email addresses (do **not** add "Everyone").
5. Keep **HTTP Only** enabled, **SameSite Cookie Attribute** = `Lax` (required for `fetch` and SSE streams), and leave **Enable Binding Cookie** off for mobile Wi-Fi/cellular switching.
6. After saving, re-open the application → **Overview** and copy the **64-character Application Audience (`AUD`) Tag**.

### Enable in Your Local Config
Update your gitignored `cloudflare-tunnel.local.properties`:

```properties
cf.access.enabled=true
cf.access.allow-local-bypass=true
cf.access.team-domain=<your-team>.cloudflareaccess.com
cf.access.aud=<64-char-aud-tag>
cf.access.admin-emails=you@gmail.com
```

Then run **`run-app-tunnel.cmd`**. `run-app.ps1` validates `cf.access.team-domain` and `cf.access.aud` before starting Spring Boot and warns if `cf.access.admin-emails` is empty (all logins then get standard `USER` role).

### Environment Variable Reference ([application.yml](src/main/resources/application.yml))

| Variable | Default | Purpose |
| :--- | :--- | :--- |
| `SERVER_ADDRESS` | `0.0.0.0` | Set `127.0.0.1` to block direct LAN access bypassing Cloudflare |
| `ALLOW_LAN_ACCESS` | `true` | Set `false` to restrict `LocalRequestGuardFilter` to loopback + `ALLOWED_HOSTS` |
| `ALLOWED_HOSTS` | *(empty)* | Allowed public hostnames (comma-separated; auto-populated by `run-app.ps1 -PublicTunnel`) |
| `LOCAL_AUTH_ENABLED` | `true` | Local passcode session auth when `CF_ACCESS_ENABLED=false` |
| `LOCAL_ADMIN_USERNAME` / `LOCAL_ADMIN_PASSWORD` | `admin` / `2026` | Local login credentials (override outside dev) |
| `CF_ACCESS_ENABLED` | `false` | Enforce RS256/RS384/RS512 JWKS JWT checks in [CloudflareAccessAuthFilter.java](src/main/java/com/scotland/propertyagent/config/CloudflareAccessAuthFilter.java) |
| `CF_ACCESS_TEAM_DOMAIN` | *(empty)* | JWKS endpoint host (`https://<team>/cdn-cgi/access/certs`) & JWT `iss` check |
| `CF_ACCESS_AUD` | *(empty)* | Expected JWT `aud` claim (64-char Access App AUD tag) |
| `ADMIN_EMAILS` | *(empty)* | Comma-separated emails granted `ADMIN` role (others get `USER`) |
| `CF_ACCESS_ALLOW_LOCAL_BYPASS` | `true` | Allows `http://localhost:8080` local-admin access only when `CF-Connecting-IP` / `X-Forwarded-For` are absent |

---

## 4. SSL/TLS, Caching & WAF Rate Limiting

In the **Cloudflare Dashboard** (`dash.cloudflare.com`):
1. **SSL/TLS → Edge Certificates:** Enable **Always Use HTTPS** and set **Minimum TLS Version** to `TLS 1.2` (or `TLS 1.3`).
2. **Caching:** Default settings work safely — `/property-media/**` serves private cache headers (`platform.web.media-cache-private: true` in [application.yml](src/main/resources/application.yml)), and SSE endpoints send `Cache-Control: no-cache, no-transform` + `X-Accel-Buffering: no`.
3. **Security → WAF → Rate limiting rules** *(1 rule included on Free tier)*: match `Hostname` = your app hostname AND paths starting with `/api/chat` or `/api/properties/scrape` (or containing `/home-report` or `/commute-research`), e.g. `20 requests / 10s` per IP.

---

## 5. Verification Checklist

1. **Tunnel reachable:** Open your public HTTPS URL in Incognito → loads the login screen (local passcode today, or Cloudflare Access challenge when enabled).
2. **Zero Trust enabled (when switched on):** Confirm `GET /api/me` returns `"authMode": "CLOUDFLARE_ACCESS"` and `"role": "ADMIN"` for emails in `ADMIN_EMAILS`, and `"role": "USER"` for other allowed emails (with `403 Forbidden` on admin-only endpoints).
3. **Per-user isolation:** Shortlists, notes, saved stations, and scrape schedules are isolated per authenticated user.
4. **SSE streams:** Confirm AI Chat (`/api/chat/stream`) and live scrape progress (`/api/properties/scrape-events`) stream cleanly over HTTPS.

---

## 6. Troubleshooting

| Symptom | Likely Cause | Fix |
| :--- | :--- | :--- |
| `403 Unexpected Host header` | Public hostname missing from `ALLOWED_HOSTS` | Run via `run-app-tunnel.cmd` or add the hostname to `ALLOWED_HOSTS` |
| `403 Cross-origin request rejected` | Tunnel `HTTP Host Header` rewritten to `localhost` | Leave **HTTP Host Header** blank in Cloudflare Public Hostname HTTP Settings |
| `401 Missing or invalid Cloudflare Access JWT` | Wrong `cf.access.aud` / `cf.access.team-domain` or narrow Access App Path | Verify the 64-char **AUD Tag** and leave **Path** empty |
| `502 Bad Gateway` | Spring Boot not listening on port `8080` | Confirm the app is running and healthy on `http://127.0.0.1:8080` |
| Signed in as `USER` instead of `ADMIN` | Email mismatch in `ADMIN_EMAILS` | Check `"email"` returned by `/api/me` and add that exact address |
