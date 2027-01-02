import {
  GetObjectCommand,
  HeadObjectCommand,
  ListObjectsV2Command,
  S3Client,
} from "@aws-sdk/client-s3";
import { getSignedUrl } from "@aws-sdk/s3-request-presigner";

export const STORAGE_REGION = "ap-southeast-1";
export const DEFAULT_ARCHIVE_BUCKET = "telegram-archive";

export type StorageProjectId =
  | "bgmCloud-01"
  | "bgmCloud-02"
  | "bgmCloud-03"
  | "bgmCloud-04"
  | "bgmCloud-05";

export const STORAGE_PROJECT_IDS: readonly StorageProjectId[] = [
  "bgmCloud-01",
  "bgmCloud-02",
  "bgmCloud-03",
  "bgmCloud-04",
  "bgmCloud-05",
] as const;

export interface BucketConfig {
  id: StorageProjectId;
  envPrefix: string;
  bucket: string;
  region: string;
  explicitRegion: boolean;
  endpoint: string;
  forcePathStyle: boolean;
  explicitForcePathStyle: boolean;
  accessKeyId: string;
  secretAccessKey: string;
  sessionToken?: string;
}

export interface StorageProjectStatus {
  project: StorageProjectId;
  configured: boolean;
  bucket: string;
  region: string;
  forcePathStyle: boolean;
  accessMode: "READ_ONLY";
  publicReadEnabled?: boolean;
}

export interface ArchiveObjectSummary {
  key: string;
  sizeBytes: number;
  lastModifiedEpochMs: number | null;
  etag: string | null;
}

export interface ArchiveListResult {
  project: StorageProjectId;
  bucket: string;
  objects: ArchiveObjectSummary[];
  nextContinuationToken: string | null;
  isTruncated: boolean;
}

export interface ArchiveObjectHead {
  project: StorageProjectId;
  bucket: string;
  key: string;
  sizeBytes: number;
  contentType: string | null;
  lastModifiedEpochMs: number | null;
  etag: string | null;
  probeStage?: "head_object" | "range_get_probe";
  clockSkewMs?: number | null;
  bucketFallbackUsed?: boolean;
}

export type StorageDiagnosticStage =
  | "config"
  | "head_object"
  | "range_get_probe"
  | "presign"
  | "list_objects";

export interface StorageDiagnosticContext {
  stage: StorageDiagnosticStage;
  project: StorageProjectId;
  httpStatus: number | null;
  storageErrorCode: string | null;
  clockSkewMs: number | null;
  bucketMismatch: boolean;
}

export class StorageAccessError extends Error {
  readonly diagnostic: StorageDiagnosticContext;
  readonly clientStatus: number;
  readonly errorCode: string;

  constructor(
    message: string,
    clientStatus: number,
    errorCode: string,
    diagnostic: StorageDiagnosticContext
  ) {
    super(message);
    this.name = "StorageAccessError";
    this.clientStatus = clientStatus;
    this.errorCode = errorCode;
    this.diagnostic = diagnostic;
  }
}

export interface StorageService {
  getStorageStatus(): StorageProjectStatus[];
  createReadOnlySignedGetUrl(
    project: StorageProjectId,
    bucketName: string,
    objectKey: string,
    expiresInSeconds: number
  ): Promise<string>;
  listArchiveObjects(
    project: StorageProjectId,
    options?: { prefix?: string; continuationToken?: string; maxKeys?: number }
  ): Promise<ArchiveListResult>;
  headArchiveObject(
    project: StorageProjectId,
    bucketName: string,
    objectKey: string
  ): Promise<ArchiveObjectHead>;
  probeArchiveObject?(
    project: StorageProjectId,
    bucketName: string,
    objectKey: string
  ): Promise<ArchiveObjectHead>;
  getPublicReadObjectUrl?(
    project: StorageProjectId,
    bucketName: string,
    objectKey: string
  ): string | null;
}

const PROJECTS: ReadonlyArray<{ id: StorageProjectId; envPrefix: string }> = [
  { id: "bgmCloud-01", envPrefix: "BGMCLOUD_01" },
  { id: "bgmCloud-02", envPrefix: "BGMCLOUD_02" },
  { id: "bgmCloud-03", envPrefix: "BGMCLOUD_03" },
  { id: "bgmCloud-04", envPrefix: "BGMCLOUD_04" },
  { id: "bgmCloud-05", envPrefix: "BGMCLOUD_05" },
];

const PUBLIC_READ_PROJECTS: ReadonlySet<StorageProjectId> = new Set<StorageProjectId>([
  "bgmCloud-05",
]);

export function isValidStorageProjectId(value: string): value is StorageProjectId {
  return (STORAGE_PROJECT_IDS as readonly string[]).includes(value);
}

/**
 * Validates S3 object keys to prevent empty keys, null bytes, leading slashes, or traversal.
 */
export function validateObjectKey(key: string): string {
  const trimmed = key.trim();
  if (!trimmed || trimmed.length > 1024) {
    throw new Error("Invalid archive object key");
  }
  if (trimmed.includes("\u0000") || trimmed.startsWith("/")) {
    throw new Error("Invalid archive object key");
  }
  const segments = trimmed.split("/");
  if (segments.some((s) => s === "..")) {
    throw new Error("Invalid archive object key");
  }
  return trimmed;
}

/**
 * RFC-3986 path-segment encoder so spaces, parentheses, and special characters
 * produce stable public URLs accepted by browsers, ExoPlayer, Google Colab, and Telegram.
 */
export function encodeObjectKeyPath(objectKey: string): string {
  const safeKey = validateObjectKey(objectKey);
  return safeKey
    .split("/")
    .map((segment) =>
      encodeURIComponent(segment).replace(
        /[!'()*]/g,
        (ch) => `%${ch.charCodeAt(0).toString(16).toUpperCase()}`
      )
    )
    .join("/");
}

/**
 * Returns true strictly for explicitly authorized public-read storage projects (bgmCloud-05).
 * Never enables public read for bgmCloud-01 through bgmCloud-04.
 */
export function isPublicReadEnabledForProject(
  project: StorageProjectId,
  env: NodeJS.ProcessEnv = process.env
): boolean {
  if (!PUBLIC_READ_PROJECTS.has(project)) {
    return false;
  }
  const meta = PROJECTS.find((p) => p.id === project);
  if (!meta) return false;
  const override = parseOptionalBooleanEnv(env[`${meta.envPrefix}_PUBLIC_READ`]);
  // Default true for explicitly authorized bgmCloud-05; allow explicit false opt-out.
  return override !== false;
}

/**
 * Builds a stable, unsigned public HTTPS GET URL for an authorized public-read project
 * (bgmCloud-05 only). Prefers BGMCLOUD_05_PUBLIC_BASE_URL (e.g. R2 r2.dev/custom domain or
 * Supabase public URL) and falls back to the normalized S3 endpoint + bucket + key.
 * Returns null for private projects (bgmCloud-01..04) or when public read cannot be built safely.
 */
export function buildPublicReadObjectUrl(
  project: StorageProjectId,
  bucketName: string,
  objectKey: string,
  env: NodeJS.ProcessEnv = process.env
): string | null {
  if (!isPublicReadEnabledForProject(project, env)) {
    return null;
  }
  const meta = PROJECTS.find((p) => p.id === project);
  if (!meta) return null;

  const encodedKey = encodeObjectKeyPath(objectKey);
  const explicitBaseRaw = sanitizeEnvSecret(env[`${meta.envPrefix}_PUBLIC_BASE_URL`]);
  if (explicitBaseRaw) {
    const cleanBase = validateStorageEndpoint(explicitBaseRaw);
    return `${cleanBase}/${encodedKey}`;
  }

  const endpointRaw = sanitizeEnvSecret(env[`${meta.envPrefix}_ENDPOINT`]);
  if (!endpointRaw) return null;

  const bucket =
    bucketName.trim() ||
    sanitizeEnvSecret(env[`${meta.envPrefix}_BUCKET`]) ||
    DEFAULT_ARCHIVE_BUCKET;
  const cleanBucket = bucket.replace(/^\/+|\/+$/g, "");
  if (!cleanBucket) return null;

  const normalizedEndpoint = validateStorageEndpoint(endpointRaw, cleanBucket);
  const { forcePathStyle } = resolveForcePathStyle(meta.envPrefix, endpointRaw, cleanBucket, env);
  const encodedBucket = encodeURIComponent(cleanBucket);

  if (forcePathStyle) {
    return `${normalizedEndpoint}/${encodedBucket}/${encodedKey}`;
  }

  const parsed = new URL(normalizedEndpoint);
  const lowerHost = parsed.hostname.toLowerCase();
  const lowerBucket = cleanBucket.toLowerCase();
  if (!lowerHost.startsWith(`${lowerBucket}.`)) {
    parsed.hostname = `${cleanBucket}.${parsed.hostname}`;
  }
  const pathSuffix = parsed.pathname.replace(/\/+$/, "");
  parsed.pathname = `${pathSuffix}/${encodedKey}`;
  parsed.search = "";
  parsed.hash = "";
  return parsed.toString();
}

function sanitizeEnvSecret(raw: string | undefined): string {
  let current = (raw ?? "").replace(/[\uFEFF\u200B-\u200D\r\n]+/g, "").trim();
  while (
    current.length >= 2 &&
    ((current.startsWith('"') && current.endsWith('"')) ||
      (current.startsWith("'") && current.endsWith("'")))
  ) {
    current = current.slice(1, -1).trim();
  }
  return current;
}

function parseOptionalBooleanEnv(raw: string | undefined): boolean | null {
  const clean = sanitizeEnvSecret(raw).toLowerCase();
  if (!clean) return null;
  if (clean === "true" || clean === "1" || clean === "yes") return true;
  if (clean === "false" || clean === "0" || clean === "no") return false;
  return null;
}

/**
 * Validates configured S3 endpoint URLs: requires HTTPS and rejects local/private/metadata IPs.
 * When `bucketHint` is supplied and the endpoint pathname ends with `/<bucketHint>`, strips the
 * redundant bucket suffix so path-style S3 signing never doubles `/<bucket>/<bucket>/<key>`.
 */
export function validateStorageEndpoint(rawEndpoint: string, bucketHint?: string): string {
  const clean = sanitizeEnvSecret(rawEndpoint);
  let parsed: URL;
  try {
    parsed = new URL(clean);
  } catch {
    throw new Error("Configured S3 endpoint is not a valid URL");
  }
  if (parsed.protocol !== "https:") {
    throw new Error("Configured S3 endpoint must use HTTPS");
  }
  const host = parsed.hostname.toLowerCase();
  if (
    host === "localhost" ||
    host === "127.0.0.1" ||
    host === "::1" ||
    host === "169.254.169.254" ||
    /^10\./.test(host) ||
    /^192\.168\./.test(host) ||
    /^172\.(1[6-9]|2\d|3[01])\./.test(host)
  ) {
    throw new Error("Configured S3 endpoint host is not permitted");
  }
  parsed.search = "";
  parsed.hash = "";
  const normalizedPath = parsed.pathname.replace(/\/+$/, "");
  if (bucketHint) {
    const cleanBucket = bucketHint.trim().replace(/^\/+|\/+$/g, "");
    const lowerBucket = cleanBucket.toLowerCase();
    // Strip accidental redundant trailing /<bucket> suffix (e.g. https://host/telegram-archive or https://host/s3/telegram-archive)
    if (cleanBucket && (normalizedPath.toLowerCase() === `/${lowerBucket}` || normalizedPath.toLowerCase().endsWith(`/${lowerBucket}`))) {
      const stripped = normalizedPath.slice(0, normalizedPath.length - lowerBucket.length - 1);
      parsed.pathname = stripped || "/";
      return parsed.toString().replace(/\/+$/, "");
    }
    // Strip accidental leading <bucket>. subdomain (e.g. https://telegram-archive.s3.eu-central-1.amazonaws.com)
    // so AWS SDK v3 never double-prepends the bucket into <bucket>.<bucket>.s3...
    if (cleanBucket && host.startsWith(`${lowerBucket}.`)) {
      const remainingHost = parsed.hostname.slice(cleanBucket.length + 1);
      if (remainingHost.includes(".")) {
        parsed.hostname = remainingHost;
      }
    }
  }
  parsed.pathname = normalizedPath || "/";
  return parsed.toString().replace(/\/+$/, "");
}

export function clampPresignTtl(seconds: number): number {
  if (!Number.isFinite(seconds)) return 300;
  return Math.min(3600, Math.max(60, Math.floor(seconds)));
}

const VIDEO_EXTENSION_MIME_MAP: Record<string, string> = {
  mp4: "video/mp4",
  m4v: "video/mp4",
  mov: "video/quicktime",
  mkv: "video/x-matroska",
  webm: "video/webm",
  avi: "video/x-msvideo",
  ts: "video/mp2t",
  m3u8: "application/x-mpegURL",
  "3gp": "video/3gpp",
  mpg: "video/mpeg",
  mpeg: "video/mpeg",
};

const IMAGE_EXTENSION_MIME_MAP: Record<string, string> = {
  jpg: "image/jpeg",
  jpeg: "image/jpeg",
  png: "image/png",
  webp: "image/webp",
  gif: "image/gif",
  bmp: "image/bmp",
  heic: "image/heic",
  heif: "image/heif",
  avif: "image/avif",
};

export type MediaKind = "VIDEO" | "IMAGE";

/**
 * Infers a reliable media MIME type (video or image) from S3 Content-Type metadata or object key extension.
 * Returns null for extensionless / application/octet-stream objects so clients probe or sniff bytes.
 */
export function inferMediaMimeType(objectKey: string, headerContentType?: string | null): string | null {
  const cleanHeader = headerContentType?.split(";")[0]?.trim().toLowerCase() ?? "";
  if (
    (cleanHeader.startsWith("video/") && cleanHeader !== "video/octet-stream") ||
    (cleanHeader.startsWith("image/") && cleanHeader !== "image/octet-stream")
  ) {
    return cleanHeader;
  }
  const cleanKey = objectKey.split("?")[0].trim().toLowerCase();
  const fileName = cleanKey.slice(cleanKey.lastIndexOf("/") + 1);
  const dot = fileName.lastIndexOf(".");
  if (dot >= 0 && dot < fileName.length - 1) {
    const ext = fileName.slice(dot + 1);
    return VIDEO_EXTENSION_MIME_MAP[ext] ?? IMAGE_EXTENSION_MIME_MAP[ext] ?? null;
  }
  return null;
}

export function classifyMediaKind(objectKey: string, headerContentType?: string | null): MediaKind {
  const mime = inferMediaMimeType(objectKey, headerContentType);
  if (mime && mime.startsWith("image/")) {
    return "IMAGE";
  }
  return "VIDEO";
}

/**
 * Infers a reliable video MIME type from S3 Content-Type metadata or object key extension.
 * Returns null for extensionless / application/octet-stream objects so clients use byte sniffing.
 */
export function inferVideoMimeType(objectKey: string, headerContentType?: string | null): string | null {
  const mime = inferMediaMimeType(objectKey, headerContentType);
  if (mime && (mime.startsWith("video/") || mime === "application/x-mpegURL")) {
    return mime;
  }
  return null;
}

function resolveProjectRegion(
  prefix: string,
  endpoint: string,
  env: NodeJS.ProcessEnv
): { region: string; explicitRegion: boolean } {
  const explicit = sanitizeEnvSecret(env[`${prefix}_REGION`]);
  if (explicit) {
    return { region: explicit, explicitRegion: true };
  }
  if (endpoint) {
    let host = "";
    try {
      host = new URL(endpoint).hostname.toLowerCase();
    } catch {
      host = endpoint.toLowerCase();
    }
    // Cloudflare R2, Google Cloud Storage S3-interop, and Tigris require 'auto' unless overridden
    if (
      host.endsWith(".r2.cloudflarestorage.com") ||
      host === "storage.googleapis.com" ||
      host === "fly.storage.tigris.dev" ||
      host.endsWith(".storage.tigris.dev")
    ) {
      return { region: "auto", explicitRegion: false };
    }
    // AWS S3 global / accelerate endpoints and Storj use us-east-1
    if (
      host === "s3.amazonaws.com" ||
      host === "s3-accelerate.amazonaws.com" ||
      host === "s3.wasabisys.com" ||
      host === "gateway.storjshare.io"
    ) {
      return { region: "us-east-1", explicitRegion: false };
    }
    // AWS regional / dualstack / FIPS / China / GovCloud endpoints
    const awsMatch = host.match(
      /(?:^|\.)s3(?:[-.](?:dualstack|fips|accelerate))?[.-]([a-z]{2}(?:-[a-z]+)+-\d+)\.amazonaws\.com(?:\.cn)?$/i
    );
    if (awsMatch?.[1]) {
      return { region: awsMatch[1].toLowerCase(), explicitRegion: false };
    }
    // Backblaze B2 (s3.us-west-004.backblazeb2.com), Wasabi (s3.ap-northeast-1.wasabisys.com)
    const b2OrWasabiMatch = host.match(/(?:^|\.)s3\.(?:[a-z]+\.)?([a-z0-9-]+)\.(?:backblazeb2|wasabisys)\.com$/i);
    if (b2OrWasabiMatch?.[1]) {
      return { region: b2OrWasabiMatch[1].toLowerCase(), explicitRegion: false };
    }
    // DigitalOcean Spaces, Vultr, Linode, Contabo, Scaleway, Aliyun OSS, Supabase Storage, IDrive e2, Oracle Cloud
    const providerMatch =
      host.match(/(?:^|\.)([a-z]{2,4}-[a-z0-9-]+)\.(?:digitaloceanspaces|linodeobjects|vultrobjects)\.com$/i) ??
      host.match(/^([a-z]{2,3}[0-9]?)\.contabostorage\.com$/i) ??
      host.match(/(?:^|\.)s3\.([a-z-]+)\.scw\.cloud$/i) ??
      host.match(/(?:^|\.)oss-([a-z0-9-]+)\.aliyuncs\.com$/i) ??
      host.match(/(?:^|\.)([a-z]{2}(?:-[a-z]+)+-\d+)\.storage\.supabase\.co$/i) ??
      host.match(/(?:^|\.)s3\.([a-z0-9-]+)\.idrivee2(?:-\d+)?\.com$/i) ??
      host.match(/\.compat\.objectstorage\.([a-z0-9-]+)\.oraclecloud\.com$/i);
    if (providerMatch?.[1]) {
      return { region: providerMatch[1].toLowerCase(), explicitRegion: false };
    }
  }
  return { region: STORAGE_REGION, explicitRegion: false };
}

function resolveForcePathStyle(
  prefix: string,
  rawEndpoint: string,
  bucket: string,
  env: NodeJS.ProcessEnv
): { forcePathStyle: boolean; explicitForcePathStyle: boolean } {
  const explicit = parseOptionalBooleanEnv(env[`${prefix}_FORCE_PATH_STYLE`]);
  if (explicit !== null) {
    return { forcePathStyle: explicit, explicitForcePathStyle: true };
  }
  try {
    const host = new URL(sanitizeEnvSecret(rawEndpoint)).hostname.toLowerCase();
    // Cloudflare R2 requires path-style on account endpoints
    if (host.endsWith(".r2.cloudflarestorage.com")) {
      return { forcePathStyle: true, explicitForcePathStyle: false };
    }
    const bucketPrefix = `${bucket.trim().toLowerCase()}.`;
    if (bucketPrefix.length > 1 && host.startsWith(bucketPrefix)) {
      return { forcePathStyle: false, explicitForcePathStyle: false };
    }
  } catch {
    // fallback to path style
  }
  return { forcePathStyle: true, explicitForcePathStyle: false };
}

function loadConfig(id: StorageProjectId, prefix: string, env: NodeJS.ProcessEnv): BucketConfig | null {
  const endpointRaw = sanitizeEnvSecret(env[`${prefix}_ENDPOINT`]);
  const accessKeyId = sanitizeEnvSecret(env[`${prefix}_ACCESS_KEY_ID`]);
  const secretAccessKey = sanitizeEnvSecret(env[`${prefix}_SECRET_ACCESS_KEY`]);
  const sessionToken = sanitizeEnvSecret(env[`${prefix}_SESSION_TOKEN`]);
  const bucket = sanitizeEnvSecret(env[`${prefix}_BUCKET`]) || DEFAULT_ARCHIVE_BUCKET;
  if (!endpointRaw || !accessKeyId || !secretAccessKey) return null;
  const endpoint = validateStorageEndpoint(endpointRaw, bucket);
  const { region, explicitRegion } = resolveProjectRegion(prefix, endpoint, env);
  const { forcePathStyle, explicitForcePathStyle } = resolveForcePathStyle(prefix, endpointRaw, bucket, env);
  return {
    id,
    envPrefix: prefix,
    bucket,
    region,
    explicitRegion,
    endpoint,
    forcePathStyle,
    explicitForcePathStyle,
    accessKeyId,
    secretAccessKey,
    ...(sessionToken ? { sessionToken } : {}),
  };
}

interface ParsedS3Error {
  httpStatus: number | null;
  storageErrorCode: string | null;
  serverDateMs: number | null;
  hintRegion: string | null;
  message: string;
}

function getHeaderCaseInsensitive(headers: Record<string, string>, name: string): string | undefined {
  const target = name.toLowerCase();
  for (const [k, v] of Object.entries(headers)) {
    if (k.toLowerCase() === target && typeof v === "string") {
      return v;
    }
  }
  return undefined;
}

function parseS3Error(err: unknown): ParsedS3Error {
  if (!err || typeof err !== "object") {
    return {
      httpStatus: null,
      storageErrorCode: null,
      serverDateMs: null,
      hintRegion: null,
      message: "Unknown storage error",
    };
  }
  const obj = err as {
    name?: unknown;
    Code?: unknown;
    code?: unknown;
    Region?: unknown;
    message?: unknown;
    ServerTime?: unknown;
    $metadata?: { httpStatusCode?: number; httpHeaders?: Record<string, string> };
    $response?: { headers?: Record<string, string> };
  };
  const httpStatus =
    typeof obj.$metadata?.httpStatusCode === "number" ? obj.$metadata.httpStatusCode : null;
  const rawCode =
    typeof obj.Code === "string" && obj.Code.trim()
      ? obj.Code.trim()
      : typeof obj.code === "string" && obj.code.trim()
        ? obj.code.trim()
        : typeof obj.name === "string" && obj.name.trim() && obj.name !== "Error"
          ? obj.name.trim()
          : null;

  const headers = obj.$metadata?.httpHeaders ?? obj.$response?.headers ?? {};
  let serverDateMs: number | null = null;
  const headerDate = getHeaderCaseInsensitive(headers, "date");
  if (headerDate && headerDate.trim()) {
    const parsed = Date.parse(headerDate);
    if (Number.isFinite(parsed)) serverDateMs = parsed;
  } else if (typeof obj.ServerTime === "string" && obj.ServerTime.trim()) {
    const parsed = Date.parse(obj.ServerTime);
    if (Number.isFinite(parsed)) serverDateMs = parsed;
  }

  const message =
    typeof obj.message === "string" && obj.message.trim() ? obj.message.trim() : "Storage error";
  const headerRegion = getHeaderCaseInsensitive(headers, "x-amz-bucket-region")?.trim() || null;
  const bodyRegion = typeof obj.Region === "string" && obj.Region.trim() ? obj.Region.trim() : null;
  const expectingMatch = message.match(/expecting ['"]([a-z0-9-]+)['"]/i);
  const hintRegion = headerRegion || bodyRegion || expectingMatch?.[1]?.trim() || null;

  return {
    httpStatus,
    storageErrorCode: rawCode,
    serverDateMs,
    hintRegion,
    message,
  };
}

function parseTotalBytesFromContentRange(contentRange: string | undefined, contentLength: number | undefined): number {
  if (contentRange) {
    const slash = contentRange.lastIndexOf("/");
    if (slash >= 0) {
      const total = Number(contentRange.slice(slash + 1).trim());
      if (Number.isFinite(total) && total > 0) return total;
    }
  }
  return Number(contentLength ?? 0);
}

async function closeBodyStream(body: unknown): Promise<void> {
  if (!body || typeof body !== "object") return;
  const streamLike = body as { destroy?: () => void; cancel?: () => Promise<void> };
  try {
    if (typeof streamLike.destroy === "function") {
      streamLike.destroy();
    } else if (typeof streamLike.cancel === "function") {
      await streamLike.cancel();
    }
  } catch {
    // Ignore stream close errors after reading headers
  }
}

function toStorageAccessError(
  stage: StorageDiagnosticStage,
  project: StorageProjectId,
  parsed: ParsedS3Error,
  bucketMismatch: boolean,
  clockSkewMs: number | null
): StorageAccessError {
  const codeLower = (parsed.storageErrorCode ?? "").toLowerCase();
  const status = parsed.httpStatus;

  if (status === 404 || codeLower === "nosuchkey" || codeLower === "notfound") {
    return new StorageAccessError(
      `Archive object was not found in ${project}.`,
      404,
      "ARCHIVE_OBJECT_NOT_FOUND",
      {
        stage,
        project,
        httpStatus: status ?? 404,
        storageErrorCode: parsed.storageErrorCode ?? "NoSuchKey",
        clockSkewMs,
        bucketMismatch,
      }
    );
  }
  if (codeLower === "nosuchbucket") {
    return new StorageAccessError(
      `Storage bucket for ${project} was not found.`,
      502,
      "STORAGE_BUCKET_NOT_FOUND",
      {
        stage,
        project,
        httpStatus: status ?? 404,
        storageErrorCode: parsed.storageErrorCode ?? "NoSuchBucket",
        clockSkewMs,
        bucketMismatch,
      }
    );
  }
  if (codeLower === "requesttimetooskewed") {
    return new StorageAccessError(
      `Storage clock skew rejected playback signing for ${project}.`,
      502,
      "STORAGE_CLOCK_SKEW",
      {
        stage,
        project,
        httpStatus: status ?? 403,
        storageErrorCode: parsed.storageErrorCode ?? "RequestTimeTooSkewed",
        clockSkewMs,
        bucketMismatch,
      }
    );
  }
  if (
    codeLower === "signaturedoesnotmatch" ||
    codeLower === "authorizationheadermalformed" ||
    codeLower === "invalidrequest" && parsed.message.toLowerCase().includes("signature")
  ) {
    return new StorageAccessError(
      `Storage request signature rejected for ${project}. Verify secret key, region, and endpoint.`,
      502,
      "STORAGE_SIGNATURE_MISMATCH",
      {
        stage,
        project,
        httpStatus: status ?? 403,
        storageErrorCode: parsed.storageErrorCode ?? "SignatureDoesNotMatch",
        clockSkewMs,
        bucketMismatch,
      }
    );
  }
  if (codeLower === "invalidaccesskeyid" || codeLower === "expiredtoken" || status === 401) {
    return new StorageAccessError(
      `Storage access credentials rejected for ${project}.`,
      502,
      "STORAGE_CREDENTIALS_INVALID",
      {
        stage,
        project,
        httpStatus: status ?? 401,
        storageErrorCode: parsed.storageErrorCode ?? "InvalidAccessKeyId",
        clockSkewMs,
        bucketMismatch,
      }
    );
  }
  if (status === 403 || codeLower === "accessdenied" || codeLower === "forbidden") {
    return new StorageAccessError(
      `Storage access denied for ${project} (HTTP 403).`,
      502,
      "STORAGE_ACCESS_DENIED",
      {
        stage,
        project,
        httpStatus: 403,
        storageErrorCode: parsed.storageErrorCode ?? "AccessDenied",
        clockSkewMs,
        bucketMismatch,
      }
    );
  }
  return new StorageAccessError(
    `Storage backend unavailable for ${project}.`,
    502,
    "STORAGE_UPSTREAM_ERROR",
    {
      stage,
      project,
      httpStatus: status,
      storageErrorCode: parsed.storageErrorCode,
      clockSkewMs,
      bucketMismatch,
    }
  );
}

/**
 * Strictly READ-ONLY S3 storage router for bgmCloud-01 through bgmCloud-05.
 * Uses AWS Signature V4, path-style addressing, and WHEN_REQUIRED checksum policy
 * so S3-compatible providers never reject presigned GET URLs with x-amz-checksum-mode=ENABLED.
 * Only imports GetObjectCommand, HeadObjectCommand, and ListObjectsV2Command.
 */
export function createS3StorageService(
  env: NodeJS.ProcessEnv = process.env,
  clientFactory?: (cfg: BucketConfig) => S3Client
): StorageService {
  const clients = new Map<
    StorageProjectId,
    { client: S3Client; cfg: BucketConfig; bucket: string; clockOffsetMs: number }
  >();

  function buildClient(cfg: BucketConfig, systemClockOffset: number): S3Client {
    if (clientFactory) return clientFactory(cfg);
    return new S3Client({
      region: cfg.region,
      endpoint: cfg.endpoint,
      forcePathStyle: cfg.forcePathStyle,
      requestChecksumCalculation: "WHEN_REQUIRED",
      responseChecksumValidation: "WHEN_REQUIRED",
      systemClockOffset,
      credentials: {
        accessKeyId: cfg.accessKeyId,
        secretAccessKey: cfg.secretAccessKey,
        ...(cfg.sessionToken ? { sessionToken: cfg.sessionToken } : {}),
      },
    });
  }

  function getClient(project: StorageProjectId) {
    const existing = clients.get(project);
    if (existing) return existing;

    const meta = PROJECTS.find((p) => p.id === project);
    if (!meta) {
      throw new StorageAccessError(`Unknown storage project: ${project}`, 500, "INVALID_STORAGE_PROJECT", {
        stage: "config",
        project,
        httpStatus: null,
        storageErrorCode: "UnknownProject",
        clockSkewMs: null,
        bucketMismatch: false,
      });
    }
    let cfg: BucketConfig | null = null;
    try {
      cfg = loadConfig(meta.id, meta.envPrefix, env);
    } catch (err) {
      throw new StorageAccessError(
        err instanceof Error ? err.message : `Invalid storage endpoint configuration for ${project}.`,
        503,
        "STORAGE_CONFIG_INVALID",
        {
          stage: "config",
          project,
          httpStatus: null,
          storageErrorCode: "InvalidEndpoint",
          clockSkewMs: null,
          bucketMismatch: false,
        }
      );
    }
    if (!cfg) {
      throw new StorageAccessError(
        `Storage project ${project} is missing S3 credentials in server environment.`,
        503,
        "STORAGE_CONFIG_MISSING",
        {
          stage: "config",
          project,
          httpStatus: null,
          storageErrorCode: "MissingCredentials",
          clockSkewMs: null,
          bucketMismatch: false,
        }
      );
    }

    const entry = {
      client: buildClient(cfg, 0),
      cfg,
      bucket: cfg.bucket,
      clockOffsetMs: 0,
    };
    clients.set(project, entry);
    return entry;
  }

  function getEffectiveClockOffsetMs(entry: { client: S3Client; clockOffsetMs: number }): number {
    const sdkOffset = Number(
      (entry.client.config as { systemClockOffset?: unknown } | undefined)?.systemClockOffset ?? 0
    );
    if (Number.isFinite(sdkOffset) && Math.abs(sdkOffset) > 30_000) {
      entry.clockOffsetMs = sdkOffset;
      return sdkOffset;
    }
    return entry.clockOffsetMs;
  }

  function applyClockOffsetIfSkewed(
    project: StorageProjectId,
    parsed: ParsedS3Error
  ): { adjusted: boolean; skewMs: number | null } {
    if (parsed.serverDateMs === null) {
      return { adjusted: false, skewMs: null };
    }
    const skewMs = parsed.serverDateMs - Date.now();
    if (Math.abs(skewMs) <= 30_000) {
      return { adjusted: false, skewMs };
    }
    const entry = clients.get(project);
    if (!entry) return { adjusted: false, skewMs };
    if (Math.abs(getEffectiveClockOffsetMs(entry) - skewMs) <= 15_000) {
      return { adjusted: false, skewMs };
    }
    entry.clockOffsetMs = skewMs;
    entry.client = buildClient(entry.cfg, skewMs);
    return { adjusted: true, skewMs };
  }

  const recoveryCooldownUntil = new Map<StorageProjectId, number>();

  function isSignatureOrAddressingError(parsed: ParsedS3Error): boolean {
    const codeLower = (parsed.storageErrorCode ?? "").toLowerCase();
    const status = parsed.httpStatus;
    return (
      codeLower === "signaturedoesnotmatch" ||
      codeLower === "authorizationheadermalformed" ||
      codeLower === "authorizationqueryparameterserror" ||
      codeLower === "signatureversionnotsupported" ||
      codeLower === "invalidrequest" ||
      codeLower === "invalidargument" ||
      codeLower === "accessdenied" ||
      codeLower === "forbidden" ||
      codeLower === "permanentredirect" ||
      codeLower === "nosuchbucket" ||
      status === 403 ||
      status === 400 ||
      status === 301 ||
      (codeLower === "invalidaccesskeyid" && Boolean(parsed.hintRegion)) ||
      Boolean(parsed.hintRegion)
    );
  }

  async function tryAdaptiveSigningRecovery(
    project: StorageProjectId,
    targetBucket: string,
    safeKey: string,
    bucketMismatch: boolean,
    initialError: ParsedS3Error
  ): Promise<ArchiveObjectHead | null> {
    if (clientFactory) return null;
    const now = Date.now();
    const cooldownUntil = recoveryCooldownUntil.get(project) ?? 0;
    if (now < cooldownUntil) return null;

    const entry = getClient(project);
    const baseCfg = entry.cfg;

    const regionCandidates: string[] = [];
    const addRegion = (r: string | null | undefined) => {
      const clean = r?.trim();
      if (clean && !regionCandidates.includes(clean)) {
        regionCandidates.push(clean);
      }
    };
    // Always test hintRegion first, then base region, then common S3/compatible provider regions
    // even if an explicit region env var was misconfigured — only after the primary probe failed.
    addRegion(initialError.hintRegion);
    addRegion(baseCfg.region);
    addRegion("auto");
    addRegion("us-east-1");
    addRegion("ap-southeast-1");
    addRegion("ap-south-1");
    addRegion("eu-central-1");
    addRegion("us-west-2");
    addRegion("us-west-1");
    addRegion("eu-west-1");
    addRegion("ap-northeast-1");
    addRegion("us-east-2");
    addRegion("us-west-004");
    addRegion("eu-central-003");

    const pathStyleCandidates: boolean[] = [baseCfg.forcePathStyle, !baseCfg.forcePathStyle];

    for (const forcePathStyleCandidate of pathStyleCandidates) {
      for (const regionCandidate of regionCandidates) {
        if (
          regionCandidate === baseCfg.region &&
          forcePathStyleCandidate === baseCfg.forcePathStyle
        ) {
          continue;
        }
        const candidateCfg: BucketConfig = {
          ...baseCfg,
          region: regionCandidate,
          forcePathStyle: forcePathStyleCandidate,
        };
        const candidateClient = buildClient(candidateCfg, entry.clockOffsetMs);
        try {
          const headRes = await candidateClient.send(
            new HeadObjectCommand({ Bucket: targetBucket, Key: safeKey })
          );
          entry.cfg = candidateCfg;
          entry.client = candidateClient;
          console.info(
            JSON.stringify({
              event: "storage_signing_recovered",
              project,
              stage: "head_object",
              resolvedRegion: regionCandidate,
              resolvedForcePathStyle: forcePathStyleCandidate,
            })
          );
          return {
            project,
            bucket: targetBucket,
            key: safeKey,
            sizeBytes: Number(headRes.ContentLength ?? 0),
            contentType: headRes.ContentType ?? null,
            lastModifiedEpochMs: headRes.LastModified ? headRes.LastModified.getTime() : null,
            etag: headRes.ETag ?? null,
            probeStage: "head_object",
            clockSkewMs: getEffectiveClockOffsetMs(entry) || null,
            bucketFallbackUsed: bucketMismatch,
          };
        } catch {
          try {
            const getRes = await candidateClient.send(
              new GetObjectCommand({
                Bucket: targetBucket,
                Key: safeKey,
                Range: "bytes=0-0",
              })
            );
            await closeBodyStream(getRes.Body);
            entry.cfg = candidateCfg;
            entry.client = candidateClient;
            console.info(
              JSON.stringify({
                event: "storage_signing_recovered",
                project,
                stage: "range_get_probe",
                resolvedRegion: regionCandidate,
                resolvedForcePathStyle: forcePathStyleCandidate,
              })
            );
            return {
              project,
              bucket: targetBucket,
              key: safeKey,
              sizeBytes: parseTotalBytesFromContentRange(getRes.ContentRange, getRes.ContentLength),
              contentType: getRes.ContentType ?? null,
              lastModifiedEpochMs: getRes.LastModified ? getRes.LastModified.getTime() : null,
              etag: getRes.ETag ?? null,
              probeStage: "range_get_probe",
              clockSkewMs: getEffectiveClockOffsetMs(entry) || null,
              bucketFallbackUsed: bucketMismatch,
            };
          } catch {
            // Try next candidate
          }
        }
      }
    }
    recoveryCooldownUntil.set(project, Date.now() + 60_000);
    return null;
  }

  async function probeSingleBucket(
    project: StorageProjectId,
    targetBucket: string,
    safeKey: string,
    bucketMismatch: boolean
  ): Promise<ArchiveObjectHead> {
    const entry = getClient(project);
    let headErr: ParsedS3Error | null = null;
    try {
      const headRes = await entry.client.send(
        new HeadObjectCommand({
          Bucket: targetBucket,
          Key: safeKey,
        })
      );
      const effectiveSkew = getEffectiveClockOffsetMs(entry);
      return {
        project,
        bucket: targetBucket,
        key: safeKey,
        sizeBytes: Number(headRes.ContentLength ?? 0),
        contentType: headRes.ContentType ?? null,
        lastModifiedEpochMs: headRes.LastModified ? headRes.LastModified.getTime() : null,
        etag: headRes.ETag ?? null,
        probeStage: "head_object",
        clockSkewMs: effectiveSkew || null,
        bucketFallbackUsed: bucketMismatch,
      };
    } catch (err) {
      headErr = parseS3Error(err);
      const { adjusted } = applyClockOffsetIfSkewed(project, headErr);
      if (adjusted) {
        try {
          const retryEntry = getClient(project);
          const retryHead = await retryEntry.client.send(
            new HeadObjectCommand({ Bucket: targetBucket, Key: safeKey })
          );
          return {
            project,
            bucket: targetBucket,
            key: safeKey,
            sizeBytes: Number(retryHead.ContentLength ?? 0),
            contentType: retryHead.ContentType ?? null,
            lastModifiedEpochMs: retryHead.LastModified ? retryHead.LastModified.getTime() : null,
            etag: retryHead.ETag ?? null,
            probeStage: "head_object",
            clockSkewMs: getEffectiveClockOffsetMs(retryEntry) || null,
            bucketFallbackUsed: bucketMismatch,
          };
        } catch (retryErr) {
          headErr = parseS3Error(retryErr);
        }
      }
      // If HEAD explicitly returned 404 NotFound/NoSuchKey, throw 404 immediately.
      if (headErr.httpStatus === 404 && !isSignatureOrAddressingError(headErr)) {
        throw toStorageAccessError(
          "head_object",
          project,
          headErr,
          bucketMismatch,
          getEffectiveClockOffsetMs(entry) || null
        );
      }
    }

    // Fall back to read-only 1-byte Range GET: validates real GetObject GET access + returns detailed XML S3 errors
    try {
      const getRes = await getClient(project).client.send(
        new GetObjectCommand({
          Bucket: targetBucket,
          Key: safeKey,
          Range: "bytes=0-0",
        })
      );
      await closeBodyStream(getRes.Body);
      return {
        project,
        bucket: targetBucket,
        key: safeKey,
        sizeBytes: parseTotalBytesFromContentRange(getRes.ContentRange, getRes.ContentLength),
        contentType: getRes.ContentType ?? null,
        lastModifiedEpochMs: getRes.LastModified ? getRes.LastModified.getTime() : null,
        etag: getRes.ETag ?? null,
        probeStage: "range_get_probe",
        clockSkewMs: getEffectiveClockOffsetMs(getClient(project)) || null,
        bucketFallbackUsed: bucketMismatch,
      };
    } catch (rangeErr) {
      let parsed = parseS3Error(rangeErr);
      const { adjusted, skewMs } = applyClockOffsetIfSkewed(project, parsed);
      if (adjusted) {
        try {
          const retryGet = await getClient(project).client.send(
            new GetObjectCommand({
              Bucket: targetBucket,
              Key: safeKey,
              Range: "bytes=0-0",
            })
          );
          await closeBodyStream(retryGet.Body);
          return {
            project,
            bucket: targetBucket,
            key: safeKey,
            sizeBytes: parseTotalBytesFromContentRange(retryGet.ContentRange, retryGet.ContentLength),
            contentType: retryGet.ContentType ?? null,
            lastModifiedEpochMs: retryGet.LastModified ? retryGet.LastModified.getTime() : null,
            etag: retryGet.ETag ?? null,
            probeStage: "range_get_probe",
            clockSkewMs: skewMs,
            bucketFallbackUsed: bucketMismatch,
          };
        } catch (retryRangeErr) {
          parsed = parseS3Error(retryRangeErr);
        }
      }

      if (isSignatureOrAddressingError(parsed) || (headErr && isSignatureOrAddressingError(headErr))) {
        const recovered = await tryAdaptiveSigningRecovery(
          project,
          targetBucket,
          safeKey,
          bucketMismatch,
          parsed.hintRegion ? parsed : (headErr ?? parsed)
        );
        if (recovered) {
          return recovered;
        }
      }

      throw toStorageAccessError(
        "range_get_probe",
        project,
        parsed,
        bucketMismatch,
        skewMs ?? (getClient(project).clockOffsetMs || null)
      );
    }
  }

  return {
    getStorageStatus(): StorageProjectStatus[] {
      return PROJECTS.map(({ id, envPrefix }) => {
        const cached = clients.get(id);
        if (cached) {
          return {
            project: id,
            configured: true,
            bucket: cached.cfg.bucket,
            region: cached.cfg.region,
            forcePathStyle: cached.cfg.forcePathStyle,
            accessMode: "READ_ONLY",
            ...(isPublicReadEnabledForProject(id, env) ? { publicReadEnabled: true } : {}),
          };
        }
        let configured = false;
        let bucket = sanitizeEnvSecret(env[`${envPrefix}_BUCKET`]) || DEFAULT_ARCHIVE_BUCKET;
        const endpoint = sanitizeEnvSecret(env[`${envPrefix}_ENDPOINT`]);
        let region = resolveProjectRegion(envPrefix, endpoint, env).region;
        let forcePathStyle = resolveForcePathStyle(envPrefix, endpoint, bucket, env).forcePathStyle;
        try {
          const cfg = loadConfig(id, envPrefix, env);
          configured = cfg !== null;
          if (cfg) {
            bucket = cfg.bucket;
            region = cfg.region;
            forcePathStyle = cfg.forcePathStyle;
          }
        } catch {
          configured = false;
        }
        return {
          project: id,
          configured,
          bucket,
          region,
          forcePathStyle,
          accessMode: "READ_ONLY",
          ...(isPublicReadEnabledForProject(id, env) ? { publicReadEnabled: true } : {}),
        };
      });
    },

    getPublicReadObjectUrl(
      project: StorageProjectId,
      bucketName: string,
      objectKey: string
    ): string | null {
      return buildPublicReadObjectUrl(project, bucketName, objectKey, env);
    },

    async createReadOnlySignedGetUrl(
      project: StorageProjectId,
      bucketName: string,
      objectKey: string,
      expiresInSeconds: number
    ): Promise<string> {
      const safeKey = validateObjectKey(objectKey);
      const ttl = clampPresignTtl(expiresInSeconds);
      const entry = getClient(project);
      const targetBucket = bucketName.trim() || entry.bucket;
      try {
        const cmd = new GetObjectCommand({
          Bucket: targetBucket,
          Key: safeKey,
        });
        const effectiveOffset = getEffectiveClockOffsetMs(entry);
        const signingDate = effectiveOffset !== 0 ? new Date(Date.now() + effectiveOffset) : undefined;
        return await getSignedUrl(entry.client, cmd, {
          expiresIn: ttl,
          signingDate,
        });
      } catch (err) {
        if (err instanceof StorageAccessError) throw err;
        const parsed = parseS3Error(err);
        throw toStorageAccessError("presign", project, parsed, false, entry.clockOffsetMs || null);
      }
    },

    async listArchiveObjects(
      project: StorageProjectId,
      options: { prefix?: string; continuationToken?: string; maxKeys?: number } = {}
    ): Promise<ArchiveListResult> {
      const entry = getClient(project);
      const maxKeys = Math.min(200, Math.max(1, Math.floor(options.maxKeys ?? 50)));
      const prefix = options.prefix ? validateObjectKey(options.prefix) : undefined;
      const cmd = new ListObjectsV2Command({
        Bucket: entry.bucket,
        Prefix: prefix,
        ContinuationToken: options.continuationToken || undefined,
        MaxKeys: maxKeys,
      });
      const response = await entry.client.send(cmd);
      return {
        project,
        bucket: entry.bucket,
        objects: (response.Contents ?? [])
          .filter((item): item is typeof item & { Key: string } => Boolean(item.Key))
          .map((item) => ({
            key: item.Key,
            sizeBytes: Number(item.Size ?? 0),
            lastModifiedEpochMs: item.LastModified ? item.LastModified.getTime() : null,
            etag: item.ETag ?? null,
          })),
        nextContinuationToken: response.NextContinuationToken ?? null,
        isTruncated: Boolean(response.IsTruncated),
      };
    },

    async headArchiveObject(
      project: StorageProjectId,
      bucketName: string,
      objectKey: string
    ): Promise<ArchiveObjectHead> {
      const safeKey = validateObjectKey(objectKey);
      const entry = getClient(project);
      const targetBucket = bucketName.trim() || entry.bucket;
      const response = await entry.client.send(
        new HeadObjectCommand({
          Bucket: targetBucket,
          Key: safeKey,
        })
      );
      return {
        project,
        bucket: targetBucket,
        key: safeKey,
        sizeBytes: Number(response.ContentLength ?? 0),
        contentType: response.ContentType ?? null,
        lastModifiedEpochMs: response.LastModified ? response.LastModified.getTime() : null,
        etag: response.ETag ?? null,
      };
    },

    async probeArchiveObject(
      project: StorageProjectId,
      bucketName: string,
      objectKey: string
    ): Promise<ArchiveObjectHead> {
      const safeKey = validateObjectKey(objectKey);
      const entry = getClient(project);
      const dbBucket = bucketName.trim();
      const primaryBucket = dbBucket || entry.bucket;
      try {
        return await probeSingleBucket(project, primaryBucket, safeKey, false);
      } catch (err) {
        // If database row bucket_name differs from configured BGMCLOUD_0X_BUCKET and the bucket lookup/auth failed,
        // retry read-only probe against configured env bucket for the same project.
        if (
          err instanceof StorageAccessError &&
          dbBucket &&
          entry.bucket &&
          dbBucket !== entry.bucket &&
          (err.errorCode === "STORAGE_BUCKET_NOT_FOUND" ||
            err.errorCode === "STORAGE_ACCESS_DENIED" ||
            err.errorCode === "STORAGE_SIGNATURE_MISMATCH" ||
            err.errorCode === "ARCHIVE_OBJECT_NOT_FOUND")
        ) {
          return await probeSingleBucket(project, entry.bucket, safeKey, true);
        }
        throw err;
      }
    },
  };
}

