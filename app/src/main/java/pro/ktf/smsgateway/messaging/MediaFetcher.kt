package pro.ktf.smsgateway.messaging

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Downloads `media.url`. */
fun interface MediaFetcher {
    /** @throws MediaException */
    suspend fun fetch(url: String): ByteArray
}

/** 15 s in total, 10 MB at most, `Content-Type` must be an image. */
class OkHttpMediaFetcher(
    client: OkHttpClient = OkHttpClient(),
    private val maxBytes: Int = MediaProcessor.MAX_INPUT_BYTES,
    timeoutSeconds: Long = 15,
) : MediaFetcher {
    private val client = client.newBuilder().callTimeout(timeoutSeconds, TimeUnit.SECONDS).build()

    override suspend fun fetch(url: String): ByteArray = withContext(Dispatchers.IO) {
        val httpUrl = url.toHttpUrlOrNull()
            ?: throw MediaException(MediaException.Reason.DOWNLOAD_FAILED, "'media.url' must be an http or https URL")
        val request = Request.Builder().url(httpUrl).header("Accept", "image/*").build()
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) fail("server answered HTTP ${response.code}")
                val contentType = response.body.contentType()
                if (contentType == null || contentType.type != "image") {
                    throw MediaException(MediaException.Reason.UNSUPPORTED_TYPE, "Downloaded file is not an image (Content-Type: ${contentType ?: "missing"})")
                }
                if (response.body.contentLength() > maxBytes) tooLarge()
                val out = ByteArrayOutputStream()
                response.body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        if (out.size() > maxBytes) tooLarge()
                    }
                }
                out.toByteArray()
            }
        } catch (e: IOException) {
            fail(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun fail(reason: String): Nothing =
        throw MediaException(MediaException.Reason.DOWNLOAD_FAILED, "Could not download 'media.url': $reason")

    private fun tooLarge(): Nothing = throw MediaException(MediaException.Reason.INPUT_TOO_LARGE, "Image is larger than 10 MB")
}
