import { defineConfig } from "@neon/config/v1";

/**
 * Neon Functions configuration for KangleiSana BGMCloud API.
 * Preserves the existing Neon project and its region without overriding it.
 *
 * No secret values are ever stored in this file; all credentials must be
 * provided via environment variables when running `neon deploy`.
 */
export default defineConfig({
  functions: {
    bgmcloudapi: {
      name: "KangleiSana BGMCloud API",
      source: "./src/neon-function.ts",
      runtime: "nodejs24",
      env: {
        // Core backend & authentication secrets (REQUIRED)
        BGMCLOUD_API_SECRET: { value: process.env.BGMCLOUD_API_SECRET, required: true },
        AUTH_SESSION_SECRET: { value: process.env.AUTH_SESSION_SECRET, required: true },
        ADMIN_BOOTSTRAP_CODE: { value: process.env.ADMIN_BOOTSTRAP_CODE, required: true },

        // Five existing read-only bgmCloud S3 storage projects (REQUIRED)
        BGMCLOUD_01_ENDPOINT: { value: process.env.BGMCLOUD_01_ENDPOINT, required: true },
        BGMCLOUD_01_ACCESS_KEY_ID: { value: process.env.BGMCLOUD_01_ACCESS_KEY_ID, required: true },
        BGMCLOUD_01_SECRET_ACCESS_KEY: { value: process.env.BGMCLOUD_01_SECRET_ACCESS_KEY, required: true },
        BGMCLOUD_01_BUCKET: { value: process.env.BGMCLOUD_01_BUCKET, required: true },

        BGMCLOUD_02_ENDPOINT: { value: process.env.BGMCLOUD_02_ENDPOINT, required: true },
        BGMCLOUD_02_ACCESS_KEY_ID: { value: process.env.BGMCLOUD_02_ACCESS_KEY_ID, required: true },
        BGMCLOUD_02_SECRET_ACCESS_KEY: { value: process.env.BGMCLOUD_02_SECRET_ACCESS_KEY, required: true },
        BGMCLOUD_02_BUCKET: { value: process.env.BGMCLOUD_02_BUCKET, required: true },

        BGMCLOUD_03_ENDPOINT: { value: process.env.BGMCLOUD_03_ENDPOINT, required: true },
        BGMCLOUD_03_ACCESS_KEY_ID: { value: process.env.BGMCLOUD_03_ACCESS_KEY_ID, required: true },
        BGMCLOUD_03_SECRET_ACCESS_KEY: { value: process.env.BGMCLOUD_03_SECRET_ACCESS_KEY, required: true },
        BGMCLOUD_03_BUCKET: { value: process.env.BGMCLOUD_03_BUCKET, required: true },

        BGMCLOUD_04_ENDPOINT: { value: process.env.BGMCLOUD_04_ENDPOINT, required: true },
        BGMCLOUD_04_ACCESS_KEY_ID: { value: process.env.BGMCLOUD_04_ACCESS_KEY_ID, required: true },
        BGMCLOUD_04_SECRET_ACCESS_KEY: { value: process.env.BGMCLOUD_04_SECRET_ACCESS_KEY, required: true },
        BGMCLOUD_04_BUCKET: { value: process.env.BGMCLOUD_04_BUCKET, required: true },

        BGMCLOUD_05_ENDPOINT: { value: process.env.BGMCLOUD_05_ENDPOINT, required: true },
        BGMCLOUD_05_ACCESS_KEY_ID: { value: process.env.BGMCLOUD_05_ACCESS_KEY_ID, required: true },
        BGMCLOUD_05_SECRET_ACCESS_KEY: { value: process.env.BGMCLOUD_05_SECRET_ACCESS_KEY, required: true },
        BGMCLOUD_05_BUCKET: { value: process.env.BGMCLOUD_05_BUCKET, required: true },

        // Optional configuration (Neon Functions auto-injects branch DATABASE_URL)
        NEON_DATABASE_URL: { value: process.env.NEON_DATABASE_URL, required: false },
        BGMCLOUD_01_REGION: { value: process.env.BGMCLOUD_01_REGION, required: false },
        BGMCLOUD_02_REGION: { value: process.env.BGMCLOUD_02_REGION, required: false },
        BGMCLOUD_03_REGION: { value: process.env.BGMCLOUD_03_REGION, required: false },
        BGMCLOUD_04_REGION: { value: process.env.BGMCLOUD_04_REGION, required: false },
        BGMCLOUD_05_REGION: { value: process.env.BGMCLOUD_05_REGION, required: false },
        BGMCLOUD_01_FORCE_PATH_STYLE: { value: process.env.BGMCLOUD_01_FORCE_PATH_STYLE, required: false },
        BGMCLOUD_02_FORCE_PATH_STYLE: { value: process.env.BGMCLOUD_02_FORCE_PATH_STYLE, required: false },
        BGMCLOUD_03_FORCE_PATH_STYLE: { value: process.env.BGMCLOUD_03_FORCE_PATH_STYLE, required: false },
        BGMCLOUD_04_FORCE_PATH_STYLE: { value: process.env.BGMCLOUD_04_FORCE_PATH_STYLE, required: false },
        BGMCLOUD_05_FORCE_PATH_STYLE: { value: process.env.BGMCLOUD_05_FORCE_PATH_STYLE, required: false },
        BGMCLOUD_01_SESSION_TOKEN: { value: process.env.BGMCLOUD_01_SESSION_TOKEN, required: false },
        BGMCLOUD_02_SESSION_TOKEN: { value: process.env.BGMCLOUD_02_SESSION_TOKEN, required: false },
        BGMCLOUD_03_SESSION_TOKEN: { value: process.env.BGMCLOUD_03_SESSION_TOKEN, required: false },
        BGMCLOUD_04_SESSION_TOKEN: { value: process.env.BGMCLOUD_04_SESSION_TOKEN, required: false },
        BGMCLOUD_05_SESSION_TOKEN: { value: process.env.BGMCLOUD_05_SESSION_TOKEN, required: false },
        BGMCLOUD_05_PUBLIC_READ: { value: process.env.BGMCLOUD_05_PUBLIC_READ, required: false },
        BGMCLOUD_05_PUBLIC_BASE_URL: { value: process.env.BGMCLOUD_05_PUBLIC_BASE_URL, required: false },
        STREAM_URL_TTL_SECONDS: { value: process.env.STREAM_URL_TTL_SECONDS, required: false },
        DOWNLOAD_URL_TTL_SECONDS: { value: process.env.DOWNLOAD_URL_TTL_SECONDS, required: false },
        CORS_ALLOWED_ORIGIN: { value: process.env.CORS_ALLOWED_ORIGIN, required: false },
        OWNER_CONTACT_URL: { value: process.env.OWNER_CONTACT_URL, required: false },
        UNITY_S2S_SECRET: { value: process.env.UNITY_S2S_SECRET, required: false },
      },
    },
  },
});
