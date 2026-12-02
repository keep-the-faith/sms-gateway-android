package pro.ktf.smsgateway.messaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import androidx.core.graphics.createBitmap
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** ImageDecoder applies the EXIF orientation; re-encoding the bitmap drops every metadata. */
class AndroidImageCodec : ImageCodec {
    override fun open(bytes: ByteArray, format: String): SourceImage {
        var animated = false
        try {
            // Header pass, decoded at 1×1 to stay cheap.
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                animated = info.isAnimated
                decoder.setTargetSize(1, 1)
            }.recycle()
        } catch (e: Exception) {
            throw MediaException(MediaException.Reason.INVALID, "Image cannot be decoded: ${e.message ?: e.javaClass.simpleName}")
        }
        return Source(bytes, animated)
    }

    private class Source(private val bytes: ByteArray, override val animated: Boolean) : SourceImage {
        override fun render(maxSide: Int): RenderedImage {
            val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val scale = min(1.0, maxSide.toDouble() / max(info.size.width, info.size.height))
                decoder.setTargetSize(
                    max(1, (info.size.width * scale).roundToInt()),
                    max(1, (info.size.height * scale).roundToInt()),
                )
            }
            // JPEG has no alpha: flatten transparent pixels on white instead of black.
            val flat = createBitmap(decoded.width, decoded.height)
            Canvas(flat).apply {
                drawColor(Color.WHITE)
                drawBitmap(decoded, 0f, 0f, null)
            }
            decoded.recycle()
            return Rendered(flat)
        }

        override fun close() = Unit
    }

    private class Rendered(private val bitmap: Bitmap) : RenderedImage {
        override fun jpeg(quality: Int): ByteArray =
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

        override fun close() = bitmap.recycle()
    }
}
