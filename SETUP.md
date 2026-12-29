# KangleiSana — Credential, Backend & Deployment Setup (`SETUP.md`)

Do **not** commit `.env`, `.env.deploy`, `.jks` keystores, Neon URLs, or S3 keys to Git.
The Android Gradle configuration explicitly lists all backend database, S3, and signing keys in `secrets.ignoreList` so they **cannot** be compiled into the APK.

---

## 1. Android Client Configuration (`.env` / AI Studio Secrets / GitHub Secrets)

These values are client-safe identifiers compiled into `BuildConfig` (never place database or S3 keys here):

| Variable | Purpose |
| --- | --- |
| `BGMCLOUD_API_BASE_URL` | Deployed HTTPS base URL of the `backend/` API (e.g. `https://<neon-function-url>`) |
| `UNITY_GAME_ID` | Official Unity Ads numeric Game ID |
| `UNITY_BANNER_AD_UNIT_ID` | Banner placement (Home & Saved Videos only) |
| `UNITY_REWARDED_AD_UNIT_ID` | Optional rewarded ad unit |
| `UNITY_TEST_MODE` | `true` (development) or `false` (production) |

Note: Root `.env.example` keeps `UNCONFIGURED` placeholders so the Android Secrets Gradle Plugin always emits valid Java `String` literals in `BuildConfig.java`.

---

## 2. Trusted BGMCloud Backend Environment (`backend/.env` or Neon Function Env)

**KEEP ALL VALUES BELOW EXCLUSIVELY ON THE SERVER.**

### Required Core Variables
| Variable | Purpose |
| --- | --- |
| `NEON_DATABASE_URL` | Existing KangleiSana Neon PostgreSQL SSL connection string (standalone deploys; Neon Functions also auto-injects branch `DATABASE_URL`) |
| `BGMCLOUD_API_SECRET` | Internal API signing / webhook secret |
| `AUTH_SESSION_SECRET` | Server session secret |
| `ADMIN_BOOTSTRAP_CODE` | One-time secret code to create the first `ADMIN` user (locks permanently once an admin exists) |

### Required Five Read-Only bgmCloud S3 Projects (`ap-southeast-1`, SigV4, path-style)

Each project uses its existing private `telegram-archive` bucket. The backend **only** imports `GetObjectCommand`, `HeadObjectCommand`, and `ListObjectsV2Command`. Upload, overwrite, copy, and delete commands are absent by design.

| Project | Variables |
| --- | --- |
| `bgmCloud-01` | `BGMCLOUD_01_ENDPOINT`, `BGMCLOUD_01_ACCESS_KEY_ID`, `BGMCLOUD_01_SECRET_ACCESS_KEY`, `BGMCLOUD_01_BUCKET` |
| `bgmCloud-02` | `BGMCLOUD_02_ENDPOINT`, `BGMCLOUD_02_ACCESS_KEY_ID`, `BGMCLOUD_02_SECRET_ACCESS_KEY`, `BGMCLOUD_02_BUCKET` |
| `bgmCloud-03` | `BGMCLOUD_03_ENDPOINT`, `BGMCLOUD_03_ACCESS_KEY_ID`, `BGMCLOUD_03_SECRET_ACCESS_KEY`, `BGMCLOUD_03_BUCKET` |
| `bgmCloud-04` | `BGMCLOUD_04_ENDPOINT`, `BGMCLOUD_04_ACCESS_KEY_ID`, `BGMCLOUD_04_SECRET_ACCESS_KEY`, `BGMCLOUD_04_BUCKET` |
| `bgmCloud-05` | `BGMCLOUD_05_ENDPOINT`, `BGMCLOUD_05_ACCESS_KEY_ID`, `BGMCLOUD_05_SECRET_ACCESS_KEY`, `BGMCLOUD_05_BUCKET` |

### Optional Runtime Variables
| Variable | Default | Purpose |
| --- | --- | --- |
| `PORT` | `8080` | Standalone HTTP listen port |
| `SESSION_TTL_HOURS` | `168` | Session expiration (clamped `1..720`) |
| `STREAM_URL_TTL_SECONDS` | `900` | Presigned GET TTL for streaming (`60..3600`) |
| `DOWNLOAD_URL_TTL_SECONDS` | `300` | Presigned GET TTL for explicit offline Save (`60..3600`) |
| `CORS_ALLOWED_ORIGIN` | *(disabled)* | Comma-separated exact HTTPS origins (wildcard `*` rejected) |

---

## 3. API Endpoint Reference

### Public & Authentication
- `GET /health` — Service readiness booleans, region (`ap-southeast-1`), and 5 storage project statuses (never prints secret values).
- `POST /v1/auth/bootstrap-admin` — One-time admin creation using `ADMIN_BOOTSTRAP_CODE`; permanently returns `409` after first admin exists.
- `POST /v1/auth/login` — `{ identifier, password }` → issues session tokens (`scrypt` + constant-time verify).
- `POST /v1/auth/secret-code` — `{ code }` → issues session tokens for active non-expired access code.
- `POST /v1/auth/refresh` — `{ refreshToken }` → rotates token only when session is active, unrevoked, and unexpired.
- `POST /v1/auth/logout` — Revokes active session token.

### Authenticated User Endpoints (`Authorization: Bearer <token>`)
- `GET /v1/session/me` — Session validity, user role, expiry, and current global controls.
- `GET /v1/config/controls` — Global controls snapshot.
- `GET /v1/catalog/videos?query=&bucket=&page=&pageSize=` — Paginated catalogue with search & `bgmCloud-01`..`bgmCloud-05` filter (hides `visible=false` items from non-admins).
- `GET /v1/videos/:videoId` — Individual video metadata, visibility, and availability.
- `POST /v1/videos/:videoId/stream-url` — Short-lived read-only presigned GET URL for streaming (returns `423` if streaming disabled). Never initiates download/offline save.
- `POST /v1/videos/:videoId/watched` — `{ progressMs, completed }` → records Watched history only (never generates download URLs).
- `GET /v1/history/watched` — User's watched history.
- `POST /v1/videos/:videoId/offline-authorize` — `{ rewardVerificationToken? }` → explicit Save action only; returns short-lived presigned GET URL and backend expiry timestamp (enforces `offlineSaveEnabled` and optional reward token).
- `POST /v1/ads/reward-verify` — `{ adUnitId, completionToken }` → mints single-use reward verification token.

### Admin-Only Endpoints (`role === 'ADMIN'` enforced server-side)
- `GET /v1/admin/overview` — Archive verified/unavailable counts, per-project counts, active users/sessions, controls.
- `GET /v1/admin/storage/:project/objects?prefix=&continuationToken=&maxKeys=` — Read-only `ListObjectsV2` against `bgmCloud-01`..`bgmCloud-05`.
- `PUT /v1/admin/controls` — Updates `appAccessEnabled`, `streamingEnabled`, `offlineSaveEnabled`, `offlineSaveExpiryHours` (`1..720`), `bannerAdsEnabled`, `rewardedAdsEnabled`, `requireRewardForOfflineSave`.
- `PATCH /v1/admin/videos/:videoId/visibility` — `{ visible }` per-video visibility toggle.
- `GET /v1/admin/users` — Lists users and active unexpired sessions.
- `GET /v1/admin/users/:userId/sessions` — Lists sessions for a user.
- `PATCH /v1/admin/users/:userId/status` — `{ isActive }` (deactivation immediately revokes all user sessions).
- `POST /v1/admin/sessions/:sessionId/revoke` — Immediately revokes a specific session.

---

## 4. Database Schema Initialization

Apply the schema to your existing KangleiSana Neon PostgreSQL database:

```bash
psql "$NEON_DATABASE_URL" -f backend/sql/schema.sql
```

---

## 5. Neon Functions Deployment (`aws-ap-southeast-1`)

Neon Functions supports Node.js handlers deployed directly onto your Neon branch in Singapore (`aws-ap-southeast-1`).

- `backend/src/neon-function.ts` exposes a standard Web `fetch` handler bridging cleanly into the existing Express app without opening a TCP port.
- `backend/neon.ts` documents the target region (`aws-ap-southeast-1`), entry point (`./src/neon-function.ts`), and required secret variable names.
- **Important Compatibility Note:** GitHub Repository Secrets do **not** automatically populate Neon Function runtime environment variables. Either set them in the Neon Console environment settings or pass an ephemeral env file via `neon deploy --env <file>` (automated in `.github/workflows/backend-deploy.yml` under manual `workflow_dispatch`). Also verify your installed `neon` CLI version matches `@neon/config/v1` export shape before running `neon deploy`.

Manual deployment steps:
```bash
npm install -g neon@latest
cd backend
cp .env.example .env   # populate server-side values locally; never commit
npm install
npm run build
npm test
neon deploy --project-id "<YOUR_NEON_PROJECT_ID>" --env .env
```

After deployment succeeds, copy the returned HTTPS URL into `BGMCLOUD_API_BASE_URL` for the Android app.

---

## 6. Local Backend Testing

```bash
cd backend
npm install
npm run build
npm test
```

Local HTTP server:
```bash
cp .env.example .env
# Fill NEON_DATABASE_URL and bgmCloud-01..05 credentials
npm run dev
curl http://localhost:8080/health
```

---

## 7. GitHub Actions Workflows

1. **`.github/workflows/android-build.yml`** (preserved unchanged): builds debug APK (`app/build/outputs/apk/debug/app-debug.apk`) and signed release APK when `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` are configured.
2. **`.github/workflows/backend-deploy.yml`**: type-checks and runs backend tests automatically on changes under `backend/**`. Manual `workflow_dispatch` with `deploy_to_neon=true` checks all required secrets by name only, writes an ephemeral `0600` `.env.deploy` file, runs `neon deploy`, and deletes `.env.deploy` unconditionally.

Additional GitHub Secrets needed for manual Neon Function deployment:
- `NEON_API_KEY`
- `NEON_PROJECT_ID`
- All backend variables listed in Section 2
