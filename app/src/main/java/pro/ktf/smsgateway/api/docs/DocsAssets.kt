package pro.ktf.smsgateway.api.docs

import android.content.res.AssetManager
import java.io.FileNotFoundException

/** Static Swagger UI files: `index.html` and `docs/…`. */
fun interface DocsAssets {
    /** Null if the file does not exist. */
    fun read(path: String): ByteArray?
}

/** Swagger UI bundled in the APK under `assets/swagger-ui/` (see the `bundleSwaggerUi` Gradle task). */
class AndroidDocsAssets(private val assets: AssetManager) : DocsAssets {
    override fun read(path: String): ByteArray? = try {
        assets.open("swagger-ui/$path").use { it.readBytes() }
    } catch (_: FileNotFoundException) {
        null
    }
}
