import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.time.Duration
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val buildVersionName = ZonedDateTime.now(ZoneId.of("Asia/Shanghai"))
    .format(DateTimeFormatter.ofPattern("yy.MMddHHmm"))

val buildVersionCode = Duration.between(
    ZonedDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneId.of("Asia/Shanghai")),
    ZonedDateTime.now(ZoneId.of("Asia/Shanghai"))
).toMinutes().toInt()

android {
    namespace = "com.acplus.tv"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.acplus.tv"
        // Android 5.0. Compose 1.10 and later need 6.0, so the Compose BOM below stays on 1.9.
        minSdk = 21
        targetSdk = 34
        versionCode = buildVersionCode
        versionName = buildVersionName
        // `./gradlew -Pdiag ...`: a build for one reporter's TV whose logcat shows no app lines;
        // see system/DiagLog.kt.
        val diag = project.hasProperty("diag")
        buildConfigField("boolean", "DIAG", diag.toString())
        buildConfigField("boolean", "DEBUG_LOGS", "false")
        // Cloud/remote management and the cloud wallpaper library are off by default so a plain
        // build runs entirely on the device. Point the app at a backend at build time, e.g.:
        //   ./gradlew assembleDebug -PtvApiBase=https://your.host \
        //       -PtvMediaCatalogUrl=https://your.host/api/media/catalog \
        //       -PtvMediaCatalogPortraitUrl=... -PtvAudioCatalogUrl=...
        // The cloud wallpaper library (media/audio catalogs) stays available whenever a catalog
        // URL is configured, even when the remote-management backend is not.
        val tvApiBase = (project.findProperty("tvApiBase") as String?)?.trim().orEmpty()
        val tvQbPort = (project.findProperty("tvQbPort") as String?)?.toIntOrNull() ?: 8091
        val tvMediaCatalogUrl = (project.findProperty("tvMediaCatalogUrl") as String?)?.trim().orEmpty()
            .ifEmpty { "https://media.planyourtv.me/media/policy-videos/manifest.json" }
        val tvMediaCatalogPortraitUrl = (project.findProperty("tvMediaCatalogPortraitUrl") as String?)?.trim().orEmpty()
        val tvAudioCatalogUrl = (project.findProperty("tvAudioCatalogUrl") as String?)?.trim().orEmpty()
            .ifEmpty { "https://media.planyourtv.me/media/policy-audio/manifest.json" }
        val tvMqttUrl = (project.findProperty("tvMqttUrl") as String?)?.trim().orEmpty()
        val tvMqttTopicPrefix = (project.findProperty("tvMqttTopicPrefix") as String?)?.trim().orEmpty()
        val tvMqttClientPrefix = (project.findProperty("tvMqttClientPrefix") as String?)?.trim().orEmpty().ifEmpty { "tv-app-" }
        val tvOfficialBuild = (project.findProperty("tvOfficialBuild") as String?)?.toBoolean() ?: false
        val tvAppRecordNumber = (project.findProperty("tvAppRecordNumber") as String?)?.trim().orEmpty()
        buildConfigField("String", "TV_API_BASE", "\"$tvApiBase\"")
        buildConfigField("int", "TV_QB_PORT", tvQbPort.toString())
        buildConfigField("String", "TV_MEDIA_CATALOG_URL", "\"$tvMediaCatalogUrl\"")
        buildConfigField("String", "TV_MEDIA_CATALOG_PORTRAIT_URL", "\"$tvMediaCatalogPortraitUrl\"")
        buildConfigField("String", "TV_AUDIO_CATALOG_URL", "\"$tvAudioCatalogUrl\"")
        buildConfigField("boolean", "CLOUD_ENABLED", tvApiBase.isNotBlank().toString())
        buildConfigField("String", "TV_MQTT_URL", "\"$tvMqttUrl\"")
        buildConfigField("String", "TV_MQTT_TOPIC_PREFIX", "\"$tvMqttTopicPrefix\"")
        buildConfigField("String", "TV_MQTT_CLIENT_PREFIX", "\"$tvMqttClientPrefix\"")
        buildConfigField("boolean", "OFFICIAL_BUILD", tvOfficialBuild.toString())
        buildConfigField("String", "APP_RECORD_NUMBER", "\"$tvAppRecordNumber\"")
        buildConfigField("boolean", "PHONE_SHELL", "false")
        if (diag) versionNameSuffix = "-diag"
        if (project.hasProperty("testPkg")) {
            applicationIdSuffix = ".test"
            versionNameSuffix = "-test"
        }
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
        resourceConfigurations += listOf("en", "zh", "b+zh+Hant")
    }

    // A call newer than minSdk fails the release build (lintVital runs with assembleRelease):
    // 1.74 shipped Context.getSystemService(Class), Android 6+, in the guard's onServiceConnected,
    // and the guard crashed on every bind on Android 5 (issues #1010 #1012 #1017 #1018).
    lint {
        fatal += "NewApi"
    }

    // standard: a normal HOME app. guard: no HOME intent filter at all, for China-market firmwares
    // (some TCL / Hisense builds) that refuse to install any package declaring CATEGORY_HOME. The guard
    // build takes over Home through its accessibility service instead.
    flavorDimensions += "home"
    productFlavors {
        create("standard") { dimension = "home" }
        create("guard") {
            dimension = "home"
            versionNameSuffix = "-guard"
        }
    }

    // The TVs only accept updates signed with the key Aerial was first installed with. That key
    // lives outside version control in local/ (see docs/HANDOFF.md); without it the build falls
    // back to this machine's debug key, which installs fresh but cannot update existing copies.
    val signingProps = rootProject.file("local/signing.properties")
    signingConfigs {
        if (signingProps.exists()) {
            val p = Properties().apply { signingProps.inputStream().use { load(it) } }
            create("aerial") {
                storeFile = rootProject.file("local/" + p.getProperty("storeFile"))
                storePassword = p.getProperty("storePassword")
                keyAlias = p.getProperty("keyAlias")
                keyPassword = p.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("aerial")
                ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        // java.time and friends on Android 5.x to 7.x.
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
    packaging {
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "DebugProbesKt.bin",
            "kotlin-tooling-metadata.json",
            "org/bouncycastle/pqc/**",
            "org/bouncycastle/x509/**",
        )
    }
    // ExoPlayer seeks inside the bundled quiz intro; a compressed asset cannot be opened
    // as a random-access MP4 on Android 5/6.
    androidResources {
        noCompress += "mp4"
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    // Product policy hooks. The modules are no-ops until a policy is installed.
    implementation(project(":policy"))
    implementation(project(":policy-runtime"))
    implementation(project(":policy-quiz"))
    implementation(project(":policy-web"))
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("org.json:json:20231013")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    // Compose 1.9.5, the last release that runs on Android 5.0 (1.10 raised minSdk to 23).
    val composeBom = platform("androidx.compose:compose-bom:2025.11.01")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.2")
    implementation("androidx.core:core-ktx:1.16.0")
    // Baseline Profile install (src/main/baseline-prof.txt) and its compile state in the diagnostics.
    implementation("androidx.profileinstaller:profileinstaller:1.4.0")
    // Aerial films & native trailer ABR. 1.8 is the last Media3 that runs on Android 5.0 (1.9 raised minSdk to 23).
    implementation("androidx.media3:media3-exoplayer:1.8.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.8.1")
    implementation("androidx.media3:media3-datasource:1.8.1")
    implementation("androidx.media3:media3-database:1.8.1")
    // Phone setup page (a tiny LAN web server) and the QR code that opens it.
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("com.google.zxing:core:3.5.3")
    // Android 11+ Wireless Debugging (TLS 1.3 + SPAKE2 pairing + mDNS random port discovery).
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    implementation("com.github.MuntashirAkon:sun-security-android:1.1")
}

/**
 * Release builds carry their own dex metadata (assets/aerial-dm/28.dm and 31.dm): the in-app update
 * writes the matching one into its install session beside the APK, and the system then compiles
 * Aerial with its Baseline Profile as it installs. System installers ignore the profile inside the
 * APK (assets/dexopt), and the background job that would compile it later needs an idle device,
 * which a TV that is on never is (Xiaomi MiTV-MFTR0: not once in 8 hours), so without this an
 * updated Aerial ran uncompiled until the next update (docs/PERF-2026-10-30.md).
 *
 * AGP's dex metadata maps API levels to files in dex-metadata-map.properties (28-30: profile format
 * 010, 31 and up: 015; the wrong one is ignored with "Profile version mismatch"). Xiaomi's Android
 * 14 refuses a .dm without manifest.json (INSTALL_FAILED_BAD_DEX_METADATA), so one is added.
 */
abstract class DexMetadataAssets : DefaultTask() {
    @get:InputDirectory abstract val dmDir: DirectoryProperty
    @get:Input abstract val packageName: Property<String>
    @get:Input abstract val versionCode: Property<Int>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun run() {
        val dir = dmDir.get().asFile
        val map = Properties().apply { File(dir, "dex-metadata-map.properties").inputStream().use { load(it) } }
        val out = File(outputDir.get().asFile, "aerial-dm").apply { deleteRecursively(); mkdirs() }
        val manifest = """{"packageName":"${packageName.get()}","versionCode":${versionCode.get()}}"""
        for (api in listOf("28", "31")) {
            val source = File(dir, map.getProperty(api) ?: error("no dex metadata for API $api in $dir"))
            ZipOutputStream(File(out, "$api.dm").outputStream()).use { zip ->
                ZipFile(source).use { from ->
                    for (entry in from.entries()) {
                        if (entry.name == "manifest.json") continue
                        zip.putNextEntry(ZipEntry(entry.name))
                        from.getInputStream(entry).use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(manifest.toByteArray())
                zip.closeEntry()
            }
        }
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val name = variant.name.replaceFirstChar { it.uppercase() }
        val task = tasks.register<DexMetadataAssets>("${variant.name}DexMetadataAssets") {
            dependsOn("compile${name}ArtProfile")
            dmDir.set(layout.buildDirectory.dir("intermediates/dex_metadata_directory/${variant.name}/compile${name}ArtProfile"))
            packageName.set(variant.applicationId)
            versionCode.set(variant.outputs.single().versionCode.map { it ?: 0 })
        }
        variant.sources.assets?.addGeneratedSourceDirectory(task, DexMetadataAssets::outputDir)
    }
}
