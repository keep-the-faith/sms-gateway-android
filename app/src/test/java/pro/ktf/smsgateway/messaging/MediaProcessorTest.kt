package pro.ktf.smsgateway.messaging

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import pro.ktf.smsgateway.testing.FakeImageCodec
import pro.ktf.smsgateway.testing.TestImages

class MediaProcessorTest {
    private val codec = FakeImageCodec(fullSizeJpegBytes = 200_000)
    private val processor = MediaProcessor(codec)

    @Test
    fun `sniffs the real format`() {
        assertEquals(ImageFormats.JPEG, ImageFormats.sniff(TestImages.jpeg()))
        assertEquals(ImageFormats.PNG, ImageFormats.sniff(TestImages.png()))
        assertEquals(ImageFormats.GIF, ImageFormats.sniff(TestImages.gif()))
        assertEquals(ImageFormats.WEBP, ImageFormats.sniff("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray()))
        assertEquals(ImageFormats.HEIC, ImageFormats.sniff("\u0000\u0000\u0000\u0018ftypheic\u0000\u0000".toByteArray()))
        assertEquals(null, ImageFormats.sniff("%PDF-1.7".toByteArray()))
    }

    @Test
    fun `fits at 1280 px and the first quality that is small enough`() {
        val result = processor.process(TestImages.png(), budgetBytes = 150_000)
        assertEquals(ImageFormats.JPEG, result.contentType)
        assertTrue(result.bytes.size <= 150_000)
        assertEquals(listOf(1280 to 85, 1280 to 75, 1280 to 65, 1280 to 55), codec.rendered)
        assertEquals(emptyList<String>(), result.warnings)
    }

    @Test
    fun `shrinks by 20 percent per round when quality 50 is not enough`() {
        val result = processor.process(TestImages.jpeg(), budgetBytes = 60_000)
        assertTrue(result.bytes.size <= 60_000)
        val sides = codec.rendered.map { it.first }.distinct()
        assertEquals(listOf(1280, 1024, 819), sides)
    }

    @Test
    fun `too large even at 320 px`() {
        val e = assertThrows(MediaException::class.java) { processor.process(TestImages.jpeg(), budgetBytes = 3_000) }
        assertEquals(MediaException.Reason.TOO_LARGE, e.reason)
        assertEquals(320, codec.rendered.last().first)
    }

    @Test
    fun `animated GIF kept when it fits, first frame otherwise`() {
        val small = TestImages.gif(5_000, animated = true)
        val kept = processor.process(small, budgetBytes = 10_000)
        assertEquals(ImageFormats.GIF, kept.contentType)
        assertArrayEquals(small, kept.bytes)

        val converted = processor.process(TestImages.gif(50_000, animated = true), budgetBytes = 40_000)
        assertEquals(ImageFormats.JPEG, converted.contentType)
        assertEquals(listOf(MediaProcessor.WARNING_CONVERTED_STATIC), converted.warnings)

        val staticGif = processor.process(TestImages.gif(50_000, animated = false), budgetBytes = 40_000)
        assertEquals(emptyList<String>(), staticGif.warnings)
    }

    @Test
    fun `input limits and bad images`() {
        assertEquals(
            MediaException.Reason.INPUT_TOO_LARGE,
            assertThrows(MediaException::class.java) { processor.process(TestImages.jpeg(MediaProcessor.MAX_INPUT_BYTES + 1), 100_000) }.reason,
        )
        assertEquals(
            MediaException.Reason.UNSUPPORTED_TYPE,
            assertThrows(MediaException::class.java) { processor.process("%PDF-1.7".toByteArray(), 100_000) }.reason,
        )
        assertEquals(
            MediaException.Reason.INVALID,
            assertThrows(MediaException::class.java) { processor.process(TestImages.jpeg() + "BROKEN".toByteArray(), 100_000) }.reason,
        )
    }

    @Test
    fun `budget = smaller limit minus text, SMIL and header margin`() {
        assertEquals(300_000 - 100 - 600 - 5_120, MediaProcessor.budget(carrierLimit = 614_400, settingLimit = 300_000, textBytes = 100))
        assertEquals(200_000 - 600 - 5_120, MediaProcessor.budget(carrierLimit = 200_000, settingLimit = 300_000, textBytes = 0))
        assertEquals(300_000 - 600 - 5_120, MediaProcessor.budget(carrierLimit = null, settingLimit = 300_000, textBytes = 0))
    }
}
