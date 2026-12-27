package uk.daviduk.photosort.engine

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class PhotoDetails(val takenAt: Long?, val lat: Double?, val lon: Double?)

/** Reads photos. Never writes to them. */
object PhotoReader {
    /** The photo the right way up, with its long side no larger than [maxSide]. */
    fun decode(file: File, maxSide: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val long = maxOf(info.size.width, info.size.height)
            if (long > maxSide) {
                val scale = maxSide.toFloat() / long
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
            }
            // Software, so the pixels can be read. sRGB, because that is what the models expect.
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            // Use what can be read of a damaged photo rather than give up.
            decoder.setOnPartialImageListener { true }
        }.let { if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false) }

    /** Date and place from EXIF. File dates are ignored because copying a file changes them. */
    fun details(file: File): PhotoDetails = try {
        val exif = ExifInterface(file)
        val where = exif.latLong
            ?.takeIf { (it[0] != 0.0 || it[1] != 0.0) && it[0] in -90.0..90.0 && it[1] in -180.0..180.0 }
        PhotoDetails(taken(exif), where?.get(0), where?.get(1))
    } catch (e: Exception) {
        PhotoDetails(null, null, null)
    }

    private val format = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

    private fun taken(exif: ExifInterface): Long? {
        val text = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: return null
        return try {
            val local = LocalDateTime.parse(text.trim(), format)
            if (local.year < 1980) return null
            val zone: ZoneId = exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)
                ?.let { try { ZoneOffset.of(it.trim()) } catch (e: Exception) { null } } ?: ZoneId.systemDefault()
            local.atZone(zone).toInstant().toEpochMilli()
        } catch (e: Exception) {
            null
        }
    }
}
