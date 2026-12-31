export interface VersionPolicyRecord {
  enabled: boolean;
  latestVersion: string;
  minSupportedVersion: string;
  updateMessage: string;
  downloadUrl: string | null;
  updatedAtEpochMs: number;
  updatedByUserId: string | null;
  updatedByUsername: string | null;
}

export interface BlockedVersionRecord {
  version: string;
  reason: string | null;
  blockedAtEpochMs: number;
  blockedByUserId: string | null;
  blockedByUsername: string | null;
}

export type VersionBlockReason =
  | "NONE"
  | "POLICY_DISABLED"
  | "ADMIN_BYPASS"
  | "VERSION_BLOCKED"
  | "BELOW_MINIMUM"
  | "MISSING_VERSION";

export interface VersionAccessEvaluation {
  allowed: boolean;
  status: "ALLOWED" | "BLOCKED" | "ADMIN_BYPASS";
  reason: VersionBlockReason;
  clientVersion: string | null;
  latestVersion: string;
  minSupportedVersion: string;
  updateAvailable: boolean;
  enforcementEnabled: boolean;
  updateMessage: string;
  downloadUrl: string | null;
}

export const DEFAULT_UPDATE_MESSAGE =
  "A new version of KangleiSana is required to continue. Please update to the latest version.";

const VERSION_PATTERN = /^\d{1,4}(?:\.\d{1,4}){0,3}$/;

export function normalizeVersion(raw: unknown): string | null {
  if (typeof raw !== "string") return null;
  const trimmed = raw.trim().replace(/^v/i, "");
  if (!trimmed || trimmed.length > 32) return null;
  // Strip build metadata/prerelease suffix only if caller passed e.g. 1.2.3+10? No, enforce strict numeric segments.
  if (!VERSION_PATTERN.test(trimmed)) return null;
  return trimmed;
}

export function isValidVersion(raw: unknown): boolean {
  return normalizeVersion(raw) !== null;
}

/**
 * Compares two validated numeric versions (e.g., "1.0", "1.0.0", "1.2.3", "1.10.0").
 * Trailing zero segments are treated as equal ("1.0" == "1.0.0", "1.2" < "1.10").
 */
export function compareVersions(a: string, b: string): number {
  const normA = normalizeVersion(a);
  const normB = normalizeVersion(b);
  if (normA === null || normB === null) {
    throw new Error("Invalid version string for comparison");
  }
  const partsA = normA.split(".").map((n) => Number(n));
  const partsB = normB.split(".").map((n) => Number(n));
  const maxLen = Math.max(partsA.length, partsB.length);
  for (let i = 0; i < maxLen; i += 1) {
    const valA = partsA[i] ?? 0;
    const valB = partsB[i] ?? 0;
    if (valA < valB) return -1;
    if (valA > valB) return 1;
  }
  return 0;
}

/**
 * Matches exact normalized version or canonical trailing-zero equivalent
 * (so blocking "1.0" also blocks "1.0.0" and vice versa).
 */
export function isVersionInBlockedSet(clientVersion: string, blockedVersions: Iterable<string>): boolean {
  for (const blocked of blockedVersions) {
    const normalizedBlocked = normalizeVersion(blocked);
    if (!normalizedBlocked) continue;
    if (compareVersions(clientVersion, normalizedBlocked) === 0) {
      return true;
    }
  }
  return false;
}

export function sanitizeDownloadUrl(raw: unknown): { valid: boolean; value: string | null } {
  if (raw === undefined || raw === null) {
    return { valid: true, value: null };
  }
  if (typeof raw !== "string") {
    return { valid: false, value: null };
  }
  const trimmed = raw.trim();
  if (!trimmed) {
    return { valid: true, value: null };
  }
  if (trimmed.length > 512) {
    return { valid: false, value: null };
  }
  try {
    const parsed = new URL(trimmed);
    if (parsed.protocol !== "https:") {
      return { valid: false, value: null };
    }
    return { valid: true, value: trimmed };
  } catch {
    return { valid: false, value: null };
  }
}

export function evaluateVersionAccess(
  policy: VersionPolicyRecord,
  blockedVersions: Iterable<string>,
  rawClientVersion: string | null | undefined,
  isAdmin: boolean
): VersionAccessEvaluation {
  const clientVersion = normalizeVersion(rawClientVersion ?? null);
  const safeLatest = normalizeVersion(policy.latestVersion) ?? "1.0.0";
  const safeMin = normalizeVersion(policy.minSupportedVersion) ?? "1.0.0";
  const message = policy.updateMessage?.trim() || DEFAULT_UPDATE_MESSAGE;
  const downloadUrl = sanitizeDownloadUrl(policy.downloadUrl).value;

  const updateAvailable = clientVersion !== null ? compareVersions(clientVersion, safeLatest) < 0 : false;

  if (!policy.enabled) {
    return {
      allowed: true,
      status: "ALLOWED",
      reason: "POLICY_DISABLED",
      clientVersion,
      latestVersion: safeLatest,
      minSupportedVersion: safeMin,
      updateAvailable,
      enforcementEnabled: false,
      updateMessage: message,
      downloadUrl,
    };
  }

  let blockReason: VersionBlockReason | null = null;
  if (clientVersion === null) {
    blockReason = "MISSING_VERSION";
  } else if (isVersionInBlockedSet(clientVersion, blockedVersions)) {
    blockReason = "VERSION_BLOCKED";
  } else if (compareVersions(clientVersion, safeMin) < 0) {
    blockReason = "BELOW_MINIMUM";
  }

  if (blockReason === null) {
    return {
      allowed: true,
      status: "ALLOWED",
      reason: "NONE",
      clientVersion,
      latestVersion: safeLatest,
      minSupportedVersion: safeMin,
      updateAvailable,
      enforcementEnabled: true,
      updateMessage: message,
      downloadUrl,
    };
  }

  // Verified server-side DB ADMIN role always bypasses version blocking.
  if (isAdmin) {
    return {
      allowed: true,
      status: "ADMIN_BYPASS",
      reason: "ADMIN_BYPASS",
      clientVersion,
      latestVersion: safeLatest,
      minSupportedVersion: safeMin,
      updateAvailable,
      enforcementEnabled: true,
      updateMessage: message,
      downloadUrl,
    };
  }

  return {
    allowed: false,
    status: "BLOCKED",
    reason: blockReason,
    clientVersion,
    latestVersion: safeLatest,
    minSupportedVersion: safeMin,
    updateAvailable: true,
    enforcementEnabled: true,
    updateMessage: message,
    downloadUrl,
  };
}
