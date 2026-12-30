package com.kanglei.sana.player

import java.util.Locale

enum class MediaKind {
    VIDEO,
    IMAGE
}

/**
 * Classifies storage objects into VIDEO vs IMAGE using MIME metadata first (supporting extensionless
 * objects) and falling back to safe object-key filename extensions.
 * Never alters Room DB schema or storage object keys.
 */
object MediaTypeDetector {

    private val IMAGE_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif"
    )

    private val VIDEO_EXTENSIONS = setOf(
        "mp4", "m4v", "mov", "mkv", "webm", "avi", "ts", "m3u8", "3gp", "mpg", "mpeg"
    )

    fun extractExtension(objectKey: String?): String? {
        val clean = objectKey?.substringBefore('?')?.trim()?.lowercase(Locale.US).orEmpty()
        if (clean.isEmpty()) return null
        val fileName = clean.substringAfterLast('/')
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0 || dot >= fileName.lastIndex) return null
        val ext = fileName.substring(dot + 1)
        return ext.takeIf { it.length in 1..6 && it.all(Char::isLetterOrDigit) }
    }

    fun normalizeMime(contentType: String?): String? {
        val clean = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (clean.isEmpty()) return null
        if (clean == "application/octet-stream" || clean == "video/octet-stream" || clean == "image/octet-stream") {
            return null
        }
        return clean
    }

    fun detectKind(
        objectKey: String?,
        contentType: String? = null,
        serverMediaKind: String? = null
    ): MediaKind {
        val mime = normalizeMime(contentType)
        if (mime != null) {
            if (mime.startsWith("image/")) return MediaKind.IMAGE
            if (mime.startsWith("video/") || mime == "application/x-mpegurl") return MediaKind.VIDEO
        }
        if (serverMediaKind.equals("IMAGE", ignoreCase = true)) return MediaKind.IMAGE
        if (serverMediaKind.equals("VIDEO", ignoreCase = true)) return MediaKind.VIDEO

        val ext = extractExtension(objectKey)
        if (ext != null && ext in IMAGE_EXTENSIONS) return MediaKind.IMAGE
        if (ext != null && ext in VIDEO_EXTENSIONS) return MediaKind.VIDEO
        return MediaKind.VIDEO
    }

    fun isImage(
        objectKey: String?,
        contentType: String? = null,
        serverMediaKind: String? = null
    ): Boolean = detectKind(objectKey, contentType, serverMediaKind) == MediaKind.IMAGE

    fun isSupportedImageExtension(ext: String?): Boolean =
        ext != null && ext.lowercase(Locale.US) in IMAGE_EXTENSIONS
}
