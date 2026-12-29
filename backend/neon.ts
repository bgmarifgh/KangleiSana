/**
 * Neon Functions configuration template for KangleiSana BGMCloud API.
 * Target region: AWS Asia Pacific (Singapore) — aws-ap-southeast-1.
 *
 * NOTE: Requires the official Neon CLI (`npm install -g neon@latest`) and
 * `@neon/config` package linked to the existing KangleiSana Neon project.
 * No secret values are ever stored in this file; all credentials must be
 * injected via `neon deploy --env <file>` or the Neon Console environment settings.
 */
export const neonFunctionConfig = {
  region: "aws-ap-southeast-1",
  functions: {
    "bgmcloud-api": {
      name: "KangleiSana BGMCloud API",
      source: "./src/neon-function.ts",
      // Branch DATABASE_URL is automatically injected by Neon Functions.
      // Declare required custom secret variable names only (values stay in Neon env / --env):
      requiredSecrets: [
        "BGMCLOUD_API_SECRET",
        "AUTH_SESSION_SECRET",
        "ADMIN_BOOTSTRAP_CODE",
        "BGMCLOUD_01_ENDPOINT",
        "BGMCLOUD_01_ACCESS_KEY_ID",
        "BGMCLOUD_01_SECRET_ACCESS_KEY",
        "BGMCLOUD_01_BUCKET",
        "BGMCLOUD_02_ENDPOINT",
        "BGMCLOUD_02_ACCESS_KEY_ID",
        "BGMCLOUD_02_SECRET_ACCESS_KEY",
        "BGMCLOUD_02_BUCKET",
        "BGMCLOUD_03_ENDPOINT",
        "BGMCLOUD_03_ACCESS_KEY_ID",
        "BGMCLOUD_03_SECRET_ACCESS_KEY",
        "BGMCLOUD_03_BUCKET",
        "BGMCLOUD_04_ENDPOINT",
        "BGMCLOUD_04_ACCESS_KEY_ID",
        "BGMCLOUD_04_SECRET_ACCESS_KEY",
        "BGMCLOUD_04_BUCKET",
        "BGMCLOUD_05_ENDPOINT",
        "BGMCLOUD_05_ACCESS_KEY_ID",
        "BGMCLOUD_05_SECRET_ACCESS_KEY",
        "BGMCLOUD_05_BUCKET",
      ],
      optionalConfig: [
        "NEON_DATABASE_URL",
        "PORT",
        "SESSION_TTL_HOURS",
        "STREAM_URL_TTL_SECONDS",
        "DOWNLOAD_URL_TTL_SECONDS",
        "CORS_ALLOWED_ORIGIN",
      ],
    },
  },
} as const;

export default neonFunctionConfig;
