import java.net.URI
import java.security.MessageDigest

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
}

/**
 * Downloads the prebuilt PDFium libraries (https://github.com/bblanchon/pdfium-binaries),
 * checks each archive against a pinned SHA-256 and unpacks it into one folder per ABI.
 */
abstract class FetchPdfium : DefaultTask() {
  @get:Input abstract val release: Property<String>
  @get:Input abstract val packages: MapProperty<String, String>
  @get:Input abstract val checksums: MapProperty<String, String>
  @get:OutputDirectory abstract val outputDir: DirectoryProperty

  @get:Inject abstract val files: FileSystemOperations
  @get:Inject abstract val archives: ArchiveOperations

  @TaskAction
  fun fetch() {
    packages.get().forEach { (abi, arch) ->
      val name = "pdfium-android-$arch.tgz"
      val archive = temporaryDir.resolve("${release.get()}-$name")
      val expected = checksums.get().getValue(arch)
      if (!archive.isFile || sha256(archive) != expected) {
        val url = "https://github.com/bblanchon/pdfium-binaries/releases/download/chromium%2F${release.get()}/$name"
        logger.lifecycle("Downloading $url")
        val connection = URI(url).toURL().openConnection()
        connection.connectTimeout = 30_000
        connection.readTimeout = 120_000
        connection.getInputStream().use { input -> archive.outputStream().use { input.copyTo(it) } }
        check(sha256(archive) == expected) { "Checksum mismatch for $name" }
      }
      files.sync {
        from(archives.tarTree(archives.gzip(archive)))
        into(outputDir.get().dir(abi))
        include("lib/libpdfium.so", "include/**", "LICENSE", "licenses/**")
      }
    }
  }

  private fun sha256(file: File): String =
    MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
}

val pdfiumDir = layout.buildDirectory.dir("pdfium")

val fetchPdfium = tasks.register<FetchPdfium>("fetchPdfium") {
  release.set("8179")
  packages.set(mapOf("arm64-v8a" to "arm64", "armeabi-v7a" to "arm", "x86_64" to "x64"))
  checksums.set(
    mapOf(
      "arm64" to "e74f8d3deb968dcf7e09a15152f19393df932ffc4e519149e61e8e0ee15c9753",
      "arm" to "e4270c933ba496681cde6274389b598d97383403acb75ec10fe8b8de1aa51007",
      "x64" to "fd7f3afdae094549e77b44a95e88ff00cb59e84ba5eb5fc79470ccf10c85ccf9",
    )
  )
  outputDir.set(pdfiumDir)
}

// The native build needs PDFium's headers and libraries in place first.
tasks.configureEach {
  if (name == "preBuild" || name.startsWith("configureCMake") || name.startsWith("buildCMake")) {
    dependsOn(fetchPdfium)
  }
}

val abis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")

// Gradle cannot build an app bundle (AAB) while APK splits are on, so build the APKs and the bundle in
// separate runs: asking for a bundle turns the splits off.
val buildingBundle = gradle.startParameter.taskNames.any { it.substringAfterLast(':').startsWith("bundle") }

android {
  namespace = "com.tbtechs.folioreader"
  compileSdk = 36
  ndkVersion = "29.0.14206865"

  defaultConfig {
    applicationId = "com.tbtechs.folioreader"
    minSdk = 29
    targetSdk = 36
    versionCode = 1
    versionName = "0.0.1"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    // With splits on they pick the CPU types; without them this has to.
    if (buildingBundle) ndk { abiFilters += abis }

    externalNativeBuild {
      cmake {
        arguments += "-DPDFIUM_ROOT=${pdfiumDir.get().asFile.absolutePath}"
        arguments += "-DANDROID_STL=none"
      }
    }
  }

  externalNativeBuild {
    cmake {
      path = file("src/main/cpp/CMakeLists.txt")
      version = "3.31.5"
    }
  }

  // One small APK per CPU type, plus a universal one.
  splits {
    abi {
      isEnable = !buildingBundle
      reset()
      include(*abis.toTypedArray())
      isUniversalApk = true
    }
  }

  androidResources { localeFilters += "en" }

  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = System.getenv("KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: "folioreader"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("release")
    }
    debug { signingConfig = signingConfigs.getByName("debugConfig") }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures { compose = true }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
  packaging {
    // Libraries bring 32-bit x86 code that Folio does not build for; leave that CPU type out.
    jniLibs { excludes += "lib/x86/**" }
    resources { excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "DebugProbesKt.bin", "kotlin-tooling-metadata.json") }
  }
}

dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.animation)
  implementation(libs.androidx.compose.foundation)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.heifwriter)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.kotlinx.coroutines.android)

  testImplementation(libs.junit)

  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}

// A failing unit test shows its whole message in the build log, not only the name of the test.
tasks.withType<Test>().configureEach {
  testLogging {
    events("failed")
    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
  }
}
