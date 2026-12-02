package pro.ktf.smsgateway.messaging

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class OkHttpMediaFetcherTest {
    private val server = MockWebServer()

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() = server.close()

    private fun image(bytes: ByteArray, contentType: String = "image/png") =
        MockResponse.Builder().code(200).addHeader("Content-Type", contentType).body(Buffer().write(bytes)).build()

    private fun fail(fetcher: OkHttpMediaFetcher, url: String = server.url("/img").toString()) =
        assertThrows(MediaException::class.java) { runBlocking { fetcher.fetch(url) } }.reason

    @Test
    fun `downloads an image`() = runBlocking {
        server.enqueue(image(byteArrayOf(1, 2, 3)))
        assertArrayEquals(byteArrayOf(1, 2, 3), OkHttpMediaFetcher().fetch(server.url("/img").toString()))
        assertEquals("image/*", server.takeRequest().headers["Accept"])
    }

    @Test
    fun `rejects non images, HTTP errors, oversized files, slow servers and bad URLs`() {
        server.enqueue(image("<html>".toByteArray(), "text/html"))
        assertEquals(MediaException.Reason.UNSUPPORTED_TYPE, fail(OkHttpMediaFetcher()))

        server.enqueue(MockResponse.Builder().code(404).build())
        assertEquals(MediaException.Reason.DOWNLOAD_FAILED, fail(OkHttpMediaFetcher()))

        server.enqueue(image(ByteArray(2_000)))
        assertEquals(MediaException.Reason.INPUT_TOO_LARGE, fail(OkHttpMediaFetcher(maxBytes = 1_000)))

        server.enqueue(image(ByteArray(10)).newBuilder().headersDelay(3, TimeUnit.SECONDS).build())
        assertEquals(MediaException.Reason.DOWNLOAD_FAILED, fail(OkHttpMediaFetcher(timeoutSeconds = 1)))

        assertEquals(MediaException.Reason.DOWNLOAD_FAILED, fail(OkHttpMediaFetcher(), "ftp://example.com/a.png"))
    }
}
