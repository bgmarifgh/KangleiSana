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
  endpoint: string;
  accessKeyId: string;
  secretAccessKey: string;
}

export interface StorageProjectStatus {
  project: StorageProjectId;
  configured: boolean;
  bucket: string;
  region: string;
  forcePathStyle: boolean;
  accessMode: "READ_ONLY";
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
}

const PROJECTS: ReadonlyArray<{ id: StorageProjectId; envPrefix: string }> = [
  { id: "bgmCloud-01", envPrefix: "BGMCLOUD_01" },
  { id: "bgmCloud-02", envPrefix: "BGMCLOUD_02" },
  { id: "bgmCloud-03", envPrefix: "BGMCLOUD_03" },
  { id: "bgmCloud-04", envPrefix: "BGMCLOUD_04" },
  { id: "bgmCloud-05", envPrefix: "BGMCLOUD_05" },
];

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
 * Validates configured S3 endpoint URLs: requires HTTPS and rejects local/private/metadata IPs.
 */
export function validateStorageEndpoint(rawEndpoint: string): string {
  let parsed: URL;
  try {
    parsed = new URL(rawEndpoint);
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

function loadConfig(id: StorageProjectId, prefix: string, env: NodeJS.ProcessEnv): BucketConfig | null {
  const endpoint = env[`${prefix}_ENDPOINT`]?.trim() ?? "";
  const accessKeyId = env[`${prefix}_ACCESS_KEY_ID`]?.trim() ?? "";
  const secretAccessKey = env[`${prefix}_SECRET_ACCESS_KEY`]?.trim() ?? "";
  const bucket = env[`${prefix}_BUCKET`]?.trim() || DEFAULT_ARCHIVE_BUCKET;
  if (!endpoint || !accessKeyId || !secretAccessKey) return null;
  return {
    id,
    envPrefix: prefix,
    bucket,
    endpoint: validateStorageEndpoint(endpoint),
    accessKeyId,
    secretAccessKey,
  };
}

/**
 * Strictly READ-ONLY S3 storage router for bgmCloud-01 through bgmCloud-05.
 * Uses AWS Signature V4, region ap-southeast-1, and path-style addressing.
 * Only imports GetObjectCommand, HeadObjectCommand, and ListObjectsV2Command.
 * Upload, overwrite, copy, and delete commands are architecturally absent.
 */
export function createS3StorageService(
  env: NodeJS.ProcessEnv = process.env,
  clientFactory?: (cfg: BucketConfig) => S3Client
): StorageService {
  const clients = new Map<StorageProjectId, { client: S3Client; bucket: string }>();

  function getClient(project: StorageProjectId): { client: S3Client; bucket: string } {
    const existing = clients.get(project);
    if (existing) return existing;

    const meta = PROJECTS.find((p) => p.id === project);
    if (!meta) throw new Error(`Unknown storage project: ${project}`);
    const cfg = loadConfig(meta.id, meta.envPrefix, env);
    if (!cfg) {
      throw new Error(`Storage project ${project} is missing S3 credentials in server environment.`);
    }

    const client = clientFactory
      ? clientFactory(cfg)
      : new S3Client({
          region: STORAGE_REGION,
          endpoint: cfg.endpoint,
          forcePathStyle: true,
          credentials: {
            accessKeyId: cfg.accessKeyId,
            secretAccessKey: cfg.secretAccessKey,
          },
        });

    const entry = { client, bucket: cfg.bucket };
    clients.set(project, entry);
    return entry;
  }

  return {
    getStorageStatus(): StorageProjectStatus[] {
      return PROJECTS.map(({ id, envPrefix }) => {
        let configured = false;
        let bucket = env[`${envPrefix}_BUCKET`]?.trim() || DEFAULT_ARCHIVE_BUCKET;
        try {
          const cfg = loadConfig(id, envPrefix, env);
          configured = cfg !== null;
          if (cfg) bucket = cfg.bucket;
        } catch {
          configured = false;
        }
        return {
          project: id,
          configured,
          bucket,
          region: STORAGE_REGION,
          forcePathStyle: true,
          accessMode: "READ_ONLY",
        };
      });
    },

    async createReadOnlySignedGetUrl(
      project: StorageProjectId,
      bucketName: string,
      objectKey: string,
      expiresInSeconds: number
    ): Promise<string> {
      const safeKey = validateObjectKey(objectKey);
      const ttl = clampPresignTtl(expiresInSeconds);
      const { client, bucket } = getClient(project);
      const cmd = new GetObjectCommand({
        Bucket: bucketName.trim() || bucket,
        Key: safeKey,
      });
      return getSignedUrl(client, cmd, { expiresIn: ttl });
    },

    async listArchiveObjects(
      project: StorageProjectId,
      options: { prefix?: string; continuationToken?: string; maxKeys?: number } = {}
    ): Promise<ArchiveListResult> {
      const { client, bucket } = getClient(project);
      const maxKeys = Math.min(200, Math.max(1, Math.floor(options.maxKeys ?? 50)));
      const prefix = options.prefix ? validateObjectKey(options.prefix) : undefined;
      const cmd = new ListObjectsV2Command({
        Bucket: bucket,
        Prefix: prefix,
        ContinuationToken: options.continuationToken || undefined,
        MaxKeys: maxKeys,
      });
      const response = await client.send(cmd);
      return {
        project,
        bucket,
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
      const { client, bucket } = getClient(project);
      const targetBucket = bucketName.trim() || bucket;
      const response = await client.send(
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
  };
}
