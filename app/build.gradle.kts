import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

val appVersion = "1.0.0"

// Output files: sms-gateway-1.0.0-debug.apk, sms-gateway-1.0.0-release.apk, sms-gateway-1.0.0-release.aab.
base.archivesName = "sms-gateway-$appVersion"

android {
    namespace = "pro.ktf.smsgateway"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "pro.ktf.smsgateway"
        minSdk = 29
        targetSdk = 36
        versionCode = 5
        versionName = appVersion
    }

    // keystore/release.properties is not in git (see README "Release build"). Without it, release
    // builds are produced unsigned.
    val releaseSigning = rootProject.file("keystore/release.properties").takeIf { it.exists() }?.let { file ->
        Properties().apply { file.inputStream().use(::load) }
    }

    signingConfigs {
        // Debug key kept in the project: a new machine (or a reset ~/.android) must sign with the
        // same key, otherwise the phone refuses the update and the app must be uninstalled.
        getByName("debug") {
            storeFile = rootProject.file("keystore/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (releaseSigning != null) {
            create("release") {
                storeFile = rootProject.file("keystore/" + releaseSigning.getProperty("storeFile"))
                storePassword = releaseSigning.getProperty("storePassword")
                keyAlias = releaseSigning.getProperty("keyAlias")
                keyPassword = releaseSigning.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // No shrinking yet (Netty + R8 rules come later).
            isMinifyEnabled = false
            signingConfig = if (releaseSigning != null) signingConfigs.getByName("release") else null
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/INDEX.LIST",
                "META-INF/io.netty.versions.properties",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/license/**",
                // Desktop native libraries shipped inside Netty jars (epoll, kqueue, QUIC): unusable on Android.
                "META-INF/native/**",
                "META-INF/native-image/**",
                "META-INF/NOTICE*",
            )
        }
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

/*
 * Swagger UI is bundled into the APK (no CDN: the docs must work on a LAN without internet).
 * The pinned swagger-ui-dist WebJar is unpacked into generated assets, next to our own
 * index.html / initializer from src/main/swagger-ui.
 */
abstract class BundleSwaggerUiTask : DefaultTask() {
    @get:InputFiles
    abstract val webjar: ConfigurableFileCollection

    @get:Input
    abstract val version: Property<String>

    @get:InputDirectory
    abstract val customFiles: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val fileSystem: FileSystemOperations

    @get:Inject
    abstract val archives: ArchiveOperations

    @TaskAction
    fun bundle() {
        val dist = "META-INF/resources/webjars/swagger-ui-dist/${version.get()}"
        fileSystem.sync {
            into(outputDir.dir("swagger-ui"))
            from(archives.zipTree(webjar.singleFile)) {
                listOf("swagger-ui.css", "swagger-ui-bundle.js", "favicon-32x32.png", "LICENSE")
                    .forEach { include("$dist/$it") }
                eachFile { path = "docs/$name" }
                includeEmptyDirs = false
            }
            from(customFiles)
        }
    }
}

val swaggerUi: Configuration by configurations.creating { isTransitive = false }

val bundleSwaggerUi = tasks.register<BundleSwaggerUiTask>("bundleSwaggerUi") {
    webjar.from(swaggerUi)
    version = libs.versions.swaggerUi
    customFiles = layout.projectDirectory.dir("src/main/swagger-ui")
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(bundleSwaggerUi, BundleSwaggerUiTask::outputDir)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)

    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.auth)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.snakeyaml.engine)
    implementation(libs.libphonenumber)
    implementation(libs.okhttp)
    implementation(libs.androidx.work.runtime.ktx)

    implementation(libs.bouncycastle.bcprov)
    implementation(libs.bouncycastle.bcpkix)

    swaggerUi(libs.swagger.ui.dist)

    testImplementation(libs.junit)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.json.schema.validator)
}
