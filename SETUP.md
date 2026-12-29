# KangleiSana — Credential & Deployment Setup (`SETUP.md`)

Do **not** commit `.env`, `.jks` keystores, Neon URLs, or S3 keys to Git.
The Android Gradle configuration explicitly adds all backend database, S3, and signing keys to `secrets.ignoreList` so they **cannot** be compiled into the APK.

---

## 1. Android Client Configuration (`.env` / AI Studio Secrets / GitHub Secrets)

These values are client-safe identifiers read via `BuildConfig`:

| Variable | Where to Obtain | Purpose |
| --- | --- | --- |
| `BGMCLOUD_API_BASE_URL` | Deployed `backend/` HTTPS URL | Root URL for BGMCloud API (`https://...`) |
| `UNITY_GAME_ID` | Unity Cloud Dashboard → Monetization | Official Unity Ads Game ID (numeric) |
| `UNITY_BANNER_AD_UNIT_ID` | Unity Cloud Dashboard → Ad Units | Banner placement for Home & Saved screens only |
| `UNITY_REWARDED_AD_UNIT_ID` | Unity Cloud Dashboard → Ad Units | Optional rewarded ad unit |
| `UNITY_TEST_MODE` | `true` (dev) / `false` (prod) | Controls Unity Ads test mode |

---

## 2. Trusted Backend Environment (`backend/.env` or Server Secret Manager)

**KEEP ALL VALUES BELOW EXCLUSIVELY ON THE BGMCLOUD BACKEND SERVER.**

### Neon PostgreSQL & Auth
| Variable | Purpose |
| --- | --- |
| `NEON_DATABASE_URL` | Neon PostgreSQL SSL connection string |
| `BGMCLOUD_API_SECRET` | Internal API signing / webhook verification secret |
| `AUTH_SESSION_SECRET` | Server session secret |
| `ADMIN_BOOTSTRAP_CODE` | Optional one-time admin bootstrap credential |

Apply schema first:
```bash
psql "$NEON_DATABASE_URL" -f backend/sql/schema.sql
```

### Five Existing Neon / S3 Storage Projects (READ-ONLY)

All five projects use their existing private `telegram-archive` buckets.
The backend only calls `GetObjectCommand` for short-lived presigned `GET` URLs — it **never** modifies, deletes, moves, or duplicates archive objects.

| Project | Endpoint | Access Key ID | Secret Access Key | Bucket |
| --- | --- | --- | --- | --- |
| `bgmCloud-01` | `BGMCLOUD_01_ENDPOINT` | `BGMCLOUD_01_ACCESS_KEY_ID` | `BGMCLOUD_01_SECRET_ACCESS_KEY` | `BGMCLOUD_01_BUCKET` (`telegram-archive`) |
| `bgmCloud-02` | `BGMCLOUD_02_ENDPOINT` | `BGMCLOUD_02_ACCESS_KEY_ID` | `BGMCLOUD_02_SECRET_ACCESS_KEY` | `BGMCLOUD_02_BUCKET` (`telegram-archive`) |
| `bgmCloud-03` | `BGMCLOUD_03_ENDPOINT` | `BGMCLOUD_03_ACCESS_KEY_ID` | `BGMCLOUD_03_SECRET_ACCESS_KEY` | `BGMCLOUD_03_BUCKET` (`telegram-archive`) |
| `bgmCloud-04` | `BGMCLOUD_04_ENDPOINT` | `BGMCLOUD_04_ACCESS_KEY_ID` | `BGMCLOUD_04_SECRET_ACCESS_KEY` | `BGMCLOUD_04_BUCKET` (`telegram-archive`) |
| `bgmCloud-05` | `BGMCLOUD_05_ENDPOINT` | `BGMCLOUD_05_ACCESS_KEY_ID` | `BGMCLOUD_05_SECRET_ACCESS_KEY` | `BGMCLOUD_05_BUCKET` (`telegram-archive`) |

Start backend:
```bash
cd backend
npm install
npm run build
npm start
```

Verify health without exposing secrets:
```bash
curl https://your-backend-domain/health
```

---

## 3. GitHub Actions APK Build Secrets (`.github/workflows/android-build.yml`)

Add these under **GitHub Repository → Settings → Secrets and variables → Actions**:

### Repository Secrets
- `BGMCLOUD_API_BASE_URL`
- `UNITY_GAME_ID`
- `UNITY_BANNER_AD_UNIT_ID`
- `UNITY_REWARDED_AD_UNIT_ID`
- `KEYSTORE_BASE64` — output of `base64 -w 0 my-upload-key.jks`
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`

### Repository Variables
- `UNITY_TEST_MODE` (`true` for development, `false` for production)

Debug APK always builds and uploads as artifact `KangleiSana-debug-apk` at:
`app/build/outputs/apk/debug/app-debug.apk`.

Signed release APK builds automatically once all four signing secrets are configured.

---

## 4. What Is Currently Missing / Needs Your Credentials

1. `BGMCLOUD_API_BASE_URL` (deploy `backend/` and provide HTTPS URL)
2. `NEON_DATABASE_URL` and server auth secrets
3. Read-only S3 credentials for `bgmCloud-01` .. `bgmCloud-05`
4. Unity Ads numeric `UNITY_GAME_ID`, Banner ad unit ID, and Rewarded ad unit ID
5. Release signing keystore secrets for GitHub Actions release APK builds

Until these values are supplied, KangleiSana reports configuration as missing and does **not** pretend any backend or ad connection succeeded.
