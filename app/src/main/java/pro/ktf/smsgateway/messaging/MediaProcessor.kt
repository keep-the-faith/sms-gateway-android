package pro.ktf.smsgateway.messaging

import kotlin.math.max
import kotlin.math.min

/** Why an image cannot be sent. Mapped to HTTP errors by the API layer. */
class MediaException(val reason: Reason, message: String) : RuntimeException(message) {
    enum class Reason { INPUT_TOO_LARGE, UNSUPPORTED_TYPE, INVALID, TOO_LARGE, DOWNLOAD_FAILED }
}

object ImageFormats {
    const val JPEG = "image/jpeg"
    const val PNG = "image/png"
    const val GIF = "image/gif"
    const val WEBP = "image/webp"
    const val HEIC = "image/heic"

    /** Content types accepted in requests (`image/heif` is an alias of HEIC). */
    val ACCEPTED = setOf(JPEG, PNG, GIF, WEBP, HEIC, "image/heif")

    private val HEIC_BRANDS = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1")

    /** Actual format from the file's first bytes, whatever the client declared. */
    fun sniff(bytes: ByteArray): String? {
        fun at(offset: Int, ascii: String) =
            bytes.size >= offset + ascii.length && ascii.indices.all { bytes[offset + it] == ascii[it].code.toByte() }
        return when {
            bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte() -> JPEG
            bytes.size >= 8 && bytes[0] == 0x89.toByte() && at(1, "PNG") -> PNG
            at(0, "GIF87a") || at(0, "GIF89a") -> GIF
            at(0, "RIFF") && at(8, "WEBP") -> WEBP
            at(4, "ftyp") && bytes.size >= 12 && String(bytes, 8, 4, Charsets.US_ASCII) in HEIC_BRANDS -> HEIC
            else -> null
        }
    }
}

/** Decoding and JPEG encoding, provided by Android (Bitmap) on the phone and faked in host tests. */
fun interface ImageCodec {
    /** @throws MediaException ([MediaException.Reason.INVALID]) if the image cannot be decoded. */
    fun open(bytes: ByteArray, format: String): SourceImage
}

interface SourceImage : AutoCloseable {
    val animated: Boolean

    /** First frame, EXIF orientation applied, transparency flattened on white, longest side ≤ [maxSide]. */
    fun render(maxSide: Int): RenderedImage
}

interface RenderedImage : AutoCloseable {
    /** JPEG without any metadata (EXIF/GPS are not copied). */
    fun jpeg(quality: Int): ByteArray
}

/**
 * Adapts the client's image to what one MMS can carry (plan §2.2): 1280 px max, JPEG quality 85
 * down to 50, then 20 % smaller each round down to 320 px. Animated GIFs are kept when they fit.
 */
class MediaProcessor(private val codec: ImageCodec) {

    data class Result(val bytes: ByteArray, val contentType: String, val warnings: List<String>)

    fun process(input: ByteArray, budgetBytes: Int): Result {
        if (input.size > MAX_INPUT_BYTES) {
            throw MediaException(MediaException.Reason.INPUT_TOO_LARGE, "Image is larger than 10 MB")
        }
        val format = ImageFormats.sniff(input)
            ?: throw MediaException(MediaException.Reason.UNSUPPORTED_TYPE, "Unsupported image format: use JPEG, PNG, WebP, GIF or HEIC")
        val warnings = mutableListOf<String>()

        codec.open(input, format).use { source ->
            if (format == ImageFormats.GIF) {
                if (input.size <= budgetBytes) return Result(input, ImageFormats.GIF, warnings)
                if (source.animated) warnings += WARNING_CONVERTED_STATIC
            }
            if (budgetBytes > 0) {
                var maxSide = START_MAX_SIDE
                while (true) {
                    source.render(maxSide).use { image ->
                        for (quality in QUALITIES) {
                            val jpeg = image.jpeg(quality)
                            if (jpeg.size <= budgetBytes) return Result(jpeg, ImageFormats.JPEG, warnings)
                        }
                    }
                    if (maxSide <= MIN_MAX_SIDE) break
                    maxSide = max(MIN_MAX_SIDE, (maxSide * SHRINK).toInt())
                }
            }
        }
        throw MediaException(MediaException.Reason.TOO_LARGE, "Image cannot be made small enough for an MMS ($budgetBytes bytes available)")
    }

    companion object {
        const val MAX_INPUT_BYTES = 10 * 1024 * 1024
        const val WARNING_CONVERTED_STATIC = "media_converted_static"
        private const val START_MAX_SIDE = 1280
        private const val MIN_MAX_SIDE = 320
        private const val SHRINK = 0.8
        private val QUALITIES = listOf(85, 75, 65, 55, 50)

        /** Room left for the image: the smaller of the carrier and app limits, minus text, SMIL and headers. */
        fun budget(carrierLimit: Int?, settingLimit: Int, textBytes: Int): Int =
            min(carrierLimit?.takeIf { it > 0 } ?: settingLimit, settingLimit) - textBytes - SMIL_BYTES - HEADER_MARGIN_BYTES

        private const val SMIL_BYTES = 600
        private const val HEADER_MARGIN_BYTES = 5 * 1024
    }
}
