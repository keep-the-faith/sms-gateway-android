package pro.ktf.smsgateway.testing

import pro.ktf.smsgateway.messaging.ImageCodec
import pro.ktf.smsgateway.messaging.MediaException
import pro.ktf.smsgateway.messaging.RenderedImage
import pro.ktf.smsgateway.messaging.SourceImage

/** Image bytes with a real signature, so that format sniffing works. */
object TestImages {
    fun jpeg(size: Int = 1000) = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + ByteArray(size - 3)
    fun png(size: Int = 1000) = byteArrayOf(0x89.toByte()) + "PNG\r\n\u001a\n".toByteArray() + ByteArray(size - 8)
    fun gif(size: Int = 1000, animated: Boolean = false) =
        "GIF89a".toByteArray() + (if (animated) "ANIM" else "STAT").toByteArray() + ByteArray(size - 10)
}

/**
 * Fake codec: a JPEG rendered at `maxSide` and `quality` weighs
 * `fullSizeJpegBytes × (side / 1280)² × quality / 85`. "Undecodable" images contain `BROKEN`.
 */
class FakeImageCodec(
    var fullSizeJpegBytes: Int = 200_000,
    var sourceLongSide: Int = 4000,
) : ImageCodec {
    val rendered = mutableListOf<Pair<Int, Int>>()

    override fun open(bytes: ByteArray, format: String): SourceImage {
        if (String(bytes, Charsets.ISO_8859_1).contains("BROKEN")) {
            throw MediaException(MediaException.Reason.INVALID, "Image cannot be decoded")
        }
        val animated = String(bytes.copyOfRange(0, minOf(10, bytes.size)), Charsets.ISO_8859_1).endsWith("ANIM")
        return object : SourceImage {
            override val animated = animated
            override fun render(maxSide: Int): RenderedImage {
                val side = minOf(maxSide, sourceLongSide)
                return object : RenderedImage {
                    override fun jpeg(quality: Int): ByteArray {
                        rendered += side to quality
                        val ratio = side / 1280.0
                        return ByteArray((fullSizeJpegBytes * ratio * ratio * quality / 85).toInt().coerceAtLeast(1))
                    }
                    override fun close() = Unit
                }
            }
            override fun close() = Unit
        }
    }
}
