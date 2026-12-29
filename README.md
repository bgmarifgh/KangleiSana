# KangleiSana

Native Android application built with Kotlin, Jetpack Compose, Android Media3 ExoPlayer, Android Keystore, Room, Retrofit, and the official Unity Ads SDK (no LevelPlay).

- **Package / Application ID**: `com.kanglei.sana`
- **Minimum OS**: Android 10 (API 29)
- **Design**: Strict two-color palette — deep crimson red (`#8B0000`) and pure black (`#000000`) only.

## Architecture

- `app/` — Native Android Jetpack Compose client
  - `core/security/` — `FLAG_SECURE`, Android Keystore AES-256-GCM envelope encryption, seekable chunked offline `DataSource`, Keystore-encrypted session storage
  - `core/config/` — Strict `BuildConfig` configuration validation (`BackendConfig`)
  - `data/remote/` — Retrofit + Moshi API contract for BGMCloud
  - `data/local/` — Room database separating `catalog_cache`, `watched_history`, `saved_videos`, and `backend_controls`
  - `player/` — Media3 ExoPlayer factory with limited preloading and dual HTTPS / `ksvault://` encrypted routing
  - `ads/` — Official Unity Ads Android SDK wrapper (banner only on Home & Saved Videos, optional rewarded ad with backend verification, zero ads over full-screen video)
  - `ui/` — Auth, Home, vertical full-screen Feed (pinch-to-zoom, pan, portrait/landscape FIT without cropping, shuffle/sequential), Watched History, Encrypted Saved Vault, Admin Controls, and System Diagnostics
- `backend/` — Trusted Node.js/TypeScript BGMCloud API reference connecting to Neon PostgreSQL and read-only presigned GET routing across `bgmCloud-01` .. `bgmCloud-05` (`telegram-archive` buckets)
- `.github/workflows/android-build.yml` — Automated debug & conditional signed release APK workflow

## Security Boundaries

- **Never** embed Neon database URLs or S3 access/secret keys inside the Android APK. All five storage credentials belong exclusively in the backend environment.
- Streaming a video records **Watched** history only and never writes video bytes to disk.
- Offline saving runs **only** on an explicit **Save** action, encrypts chunks with per-file AES-256-GCM DEKs wrapped by the Android Keystore master key, and enforces backend expiry timestamps.
- `FLAG_SECURE` blocks ordinary screenshots and screen recording where OS-supported. It does not protect against rooted devices or external cameras.
- Existing `telegram-archive` objects across `bgmCloud-01` .. `bgmCloud-05` (1,879 verified + 1 unavailable source) are accessed strictly read-only via short-lived presigned `GET` URLs.

## Local Build

```bash
cp .env.example .env
# Fill client-only values in .env (BGMCLOUD_API_BASE_URL, UNITY_GAME_ID, ad unit IDs)
./gradlew assembleDebug
```

Debug APK output:

```
app/build/outputs/apk/debug/app-debug.apk
```

See [SETUP.md](SETUP.md) for every required credential and deployment step.
