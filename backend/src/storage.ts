import { GetObjectCommand, S3Client } from "@aws-sdk/client-s3";
import { getSignedUrl } from "@aws-sdk/s3-request-presigner";

export type StorageProjectId =
  | "bgmCloud-01"
  | "bgmCloud-02"
  | "bgmCloud-03"
  | "bgmCloud-04"
  | "bgmCloud-05";

interface BucketConfig {
  id: StorageProjectId;
  envPrefix: string;
  bucket: string;
  endpoint: string;
  accessKeyId: string;
  secretAccessKey: string;
}

const PROJECTS: Array<{ id: StorageProjectId; envPrefix: string }> = [
  { id: "bgmCloud-01", envPrefix: "BGMCLOUD_01" },
  { id: "bgmCloud-02", envPrefix: "BGMCLOUD_02" },
  { id: "bgmCloud-03", envPrefix: "BGMCLOUD_03" },
  { id: "bgmCloud-04", envPrefix: "BGMCLOUD_04" },
  { id: "bgmCloud-05", envPrefix: "BGMCLOUD_05" },
];

const clients = new Map<StorageProjectId, { client: S3Client; bucket: string }>();

function loadConfig(id: StorageProjectId, prefix: string): BucketConfig | null {
  const endpoint = process.env[`${prefix}_ENDPOINT`]?.trim() ?? "";
  const accessKeyId = process.env[`${prefix}_ACCESS_KEY_ID`]?.trim() ?? "";
  const secretAccessKey = process.env[`${prefix}_SECRET_ACCESS_KEY`]?.trim() ?? "";
  const bucket = process.env[`${prefix}_BUCKET`]?.trim() || "telegram-archive";
  if (!endpoint || !accessKeyId || !secretAccessKey) return null;
  return { id, envPrefix: prefix, bucket, endpoint, accessKeyId, secretAccessKey };
}

export function getStorageStatus(): Array<{ project: StorageProjectId; configured: boolean; bucket: string }> {
  return PROJECTS.map(({ id, envPrefix }) => {
    const cfg = loadConfig(id, envPrefix);
    return {
      project: id,
      configured: cfg !== null,
      bucket: cfg?.bucket ?? "telegram-archive",
    };
  });
}

function getClient(project: StorageProjectId): { client: S3Client; bucket: string } {
  const existing = clients.get(project);
  if (existing) return existing;

  const meta = PROJECTS.find((p) => p.id === project);
  if (!meta) throw new Error(`Unknown storage project: ${project}`);
  const cfg = loadConfig(meta.id, meta.envPrefix);
  if (!cfg) {
    throw new Error(`Storage project ${project} is missing S3 credentials in server environment.`);
  }

  const client = new S3Client({
    region: "auto",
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

/**
 * Generates a short-lived READ-ONLY presigned GET URL.
 * Never mutates, deletes, moves, or duplicates any object in telegram-archive.
 */
export async function createReadOnlySignedGetUrl(
  project: StorageProjectId,
  bucketName: string,
  objectKey: string,
  expiresInSeconds: number
): Promise<string> {
  const { client, bucket } = getClient(project);
  const cmd = new GetObjectCommand({
    Bucket: bucketName || bucket,
    Key: objectKey,
  });
  return getSignedUrl(client, cmd, { expiresIn: expiresInSeconds });
}
