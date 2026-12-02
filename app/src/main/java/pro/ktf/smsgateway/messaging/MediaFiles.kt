package pro.ktf.smsgateway.messaging

import java.io.File

/** Converted MMS images, kept in private storage only until the message is finished. */
class MediaFiles(private val directory: File) {
    fun write(id: String, bytes: ByteArray, contentType: String): String {
        directory.mkdirs()
        val extension = if (contentType == ImageFormats.GIF) "gif" else "jpg"
        return File(directory, "$id.$extension").apply { writeBytes(bytes) }.absolutePath
    }

    /** Files left by messages that no longer exist (e.g. after a crash between two steps). */
    fun deleteOrphans(keep: Set<String>) {
        directory.listFiles()?.filter { it.absolutePath !in keep }?.forEach { it.delete() }
    }
}
