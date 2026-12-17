package com.zhengshen.citizen.core.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import com.zhengshen.citizen.core.geo.CoordinateConverter
import com.zhengshen.citizen.core.geo.GeoPoint
import com.zhengshen.citizen.core.util.TimeFormatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.UUID

data class LocalEvidenceMedia(
    val id: String,
    val filePath: String,
    val fileName: String,
    val mediaType: String,
    val mimeType: String,
    val fileSizeBytes: Long,
    val sha256: String,
    val captureTimeIso: String?,
    val durationSec: Double?,
    val gpsLng: Double?,
    val gpsLat: Double?,
    val hasExifTime: Boolean,
)

class EvidenceMediaStore(private val context: Context) {
    private val evidenceDir: File
        get() = File(context.filesDir, "evidence").apply { mkdirs() }

    fun createCameraPhotoFile(): File {
        val name = "ZS_IMG_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.jpg"
        return File(evidenceDir, name)
    }

    fun createCameraVideoFile(): File {
        val name = "ZS_VID_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.mp4"
        return File(evidenceDir, name)
    }

    suspend fun stampLocationIfMissing(photoFile: File, wgsPoint: GeoPoint?) = withContext(Dispatchers.IO) {
        if (wgsPoint == null || !CoordinateConverter.isValidWgs84(wgsPoint.lng, wgsPoint.lat)) return@withContext
        runCatching {
            val exif = ExifInterface(photoFile.absolutePath)
            val existing = exif.latLong
            if (existing == null || !CoordinateConverter.isValidWgs84(existing[1], existing[0])) {
                exif.setLatLong(wgsPoint.lat, wgsPoint.lng)
                if (exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL).isNullOrBlank()) {
                    val now = java.time.ZonedDateTime.now(java.time.ZoneId.of("Asia/Shanghai"))
                    val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", java.util.Locale.US)
                    exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, now.format(fmt))
                }
                exif.saveAttributes()
            }
        }
    }

    suspend fun importFromUri(uri: Uri): LocalEvidenceMedia = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val originalUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { MediaStore.setRequireOriginal(uri) }.getOrDefault(uri)
        } else {
            uri
        }
        val mime = resolver.getType(uri)?.lowercase() ?: "image/jpeg"
        val isVideo = mime.startsWith("video/")
        val originalName = queryDisplayName(uri) ?: if (isVideo) "import_${System.currentTimeMillis()}.mp4" else "import_${System.currentTimeMillis()}.jpg"
        val safeExt = originalName.substringAfterLast('.', if (isVideo) "mp4" else "jpg").lowercase().take(5)
        val destFile = File(evidenceDir, "ZS_IMP_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.$safeExt")

        val input = runCatching { resolver.openInputStream(originalUri) }.getOrNull()
            ?: resolver.openInputStream(uri)
            ?: error("无法读取所选媒体原件")

        input.use { src ->
            destFile.outputStream().use { dst ->
                src.copyTo(dst, bufferSize = 32 * 1024)
            }
        }

        inspectLocalFile(
            file = destFile,
            originalFileName = originalName,
            explicitMime = mime,
            fallbackVideoDurationSec = null,
        )
    }

    suspend fun inspectLocalFile(
        file: File,
        originalFileName: String = file.name,
        explicitMime: String? = null,
        fallbackVideoDurationSec: Double? = null,
    ): LocalEvidenceMedia = withContext(Dispatchers.IO) {
        val ext = file.extension.lowercase()
        val mime = explicitMime ?: when (ext) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            "mp4" -> "video/mp4"
            "mov" -> "video/quicktime"
            else -> "image/jpeg"
        }
        val isVideo = mime.startsWith("video/")
        val mediaType = if (isVideo) "VIDEO" else "PHOTO"
        val sha256 = computeSha256(file)

        if (!isVideo) {
            val exif = runCatching { ExifInterface(file.absolutePath) }.getOrNull()
            val dtOriginal = exif?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                ?: exif?.getAttribute(ExifInterface.TAG_DATETIME)
            val subSec = exif?.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL)
            val captureIso = TimeFormatters.parseExifDateTimeToIso(dtOriginal, subSec)
            val latLong = exif?.latLong
            val validLatLong = if (latLong != null && CoordinateConverter.isValidWgs84(latLong[1], latLong[0])) {
                latLong[1] to latLong[0]
            } else {
                null
            }
            LocalEvidenceMedia(
                id = UUID.randomUUID().toString(),
                filePath = file.absolutePath,
                fileName = originalFileName,
                mediaType = mediaType,
                mimeType = mime,
                fileSizeBytes = file.length().coerceAtLeast(1L),
                sha256 = sha256,
                captureTimeIso = captureIso,
                durationSec = null,
                gpsLng = validLatLong?.first,
                gpsLat = validLatLong?.second,
                hasExifTime = captureIso != null,
            )
        } else {
            val retriever = MediaMetadataRetriever()
            var durationSec = fallbackVideoDurationSec
            var captureIso: String? = null
            var gpsLng: Double? = null
            var gpsLat: Double? = null
            runCatching {
                retriever.setDataSource(file.absolutePath)
                val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                if (durMs != null && durMs > 0L) {
                    durationSec = durMs / 1000.0
                }
                val dateRaw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
                captureIso = parseVideoMetadataDate(dateRaw)
                val locRaw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)
                val parsedLoc = parseIso6709Location(locRaw)
                if (parsedLoc != null && CoordinateConverter.isValidWgs84(parsedLoc.lng, parsedLoc.lat)) {
                    gpsLng = parsedLoc.lng
                    gpsLat = parsedLoc.lat
                }
            }
            runCatching { retriever.release() }
            LocalEvidenceMedia(
                id = UUID.randomUUID().toString(),
                filePath = file.absolutePath,
                fileName = originalFileName,
                mediaType = mediaType,
                mimeType = mime,
                fileSizeBytes = file.length().coerceAtLeast(1L),
                sha256 = sha256,
                captureTimeIso = captureIso,
                durationSec = durationSec,
                gpsLng = gpsLng,
                gpsLat = gpsLat,
                hasExifTime = captureIso != null,
            )
        }
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(16 * 1024)
            var read = fis.read(buf)
            while (read > 0) {
                digest.update(buf, 0, read)
                read = fis.read(buf)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    private fun parseVideoMetadataDate(raw: String?): String? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching {
            val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss.SSS'Z'", java.util.Locale.US)
            val ldt = java.time.LocalDateTime.parse(text, fmt)
            ldt.atOffset(java.time.ZoneOffset.UTC)
                .atZoneSameInstant(java.time.ZoneId.of("Asia/Shanghai"))
                .toOffsetDateTime()
                .format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        }.getOrNull() ?: TimeFormatters.parseServerDateTime(text)?.let {
            TimeFormatters.epochMillisToIsoShanghai(it.toEpochMilli())
        }
    }

    private fun parseIso6709Location(raw: String?): GeoPoint? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val match = Regex("([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)").find(text) ?: return null
        val lat = match.groupValues[1].toDoubleOrNull() ?: return null
        val lng = match.groupValues[2].toDoubleOrNull() ?: return null
        return GeoPoint(lng = lng, lat = lat)
    }
}
