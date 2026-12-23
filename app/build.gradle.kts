import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Base64
import org.gradle.api.file.RelativePath

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.kurd.vpn"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.kurd.vpn"
        minSdk = 31
        targetSdk = 35
        versionCode = 11
        versionName = "6.1.0"
        // Universal APK: both 64-bit and 32-bit ARM in one file, no splits.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    buildTypes {
        release { isMinifyEnabled = true; isShrinkResources = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") }
        debug { isMinifyEnabled = true; isShrinkResources = true; isDebuggable = false; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    packaging {
        jniLibs { useLegacyPackaging = true } // cores must be extracted to exec them
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
    sourceSets {
        getByName("main") {
            res.srcDir(layout.buildDirectory.dir("generated/res/icon").get().asFile)
            jniLibs.srcDir(layout.buildDirectory.dir("generated/jniLibs").get().asFile)
        }
    }
}

// The launcher icon ships as base64 text (app/icon.b64) because the repo is
// pushed through a text-only channel; decode it into generated mipmap res.
val generateLauncherIcon by tasks.registering {
    val iconB64File = layout.projectDirectory.file("icon.b64").asFile
    val outDir = layout.buildDirectory.dir("generated/res/icon").get().asFile
    inputs.file(iconB64File)
    outputs.dir(outDir)
    doLast {
        val b64 = iconB64File.readText().replace(Regex("\\s"), "")
        val bytes = Base64.getDecoder().decode(b64)
        listOf(
            "mipmap-mdpi", "mipmap-hdpi", "mipmap-xhdpi",
            "mipmap-xxhdpi", "mipmap-xxxhdpi"
        ).forEach { density ->
            val dir = outDir.resolve(density)
            dir.mkdirs()
            dir.resolve("ic_launcher_img.png").writeBytes(bytes)
        }
    }
}
tasks.named("preBuild") { dependsOn(generateLauncherIcon) }
dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}

// ---------------------------------------------------------------------------
// Real cores, downloaded at build time from official GitHub releases (the repo
// is pushed through a text-only channel, so binaries cannot be committed).
//  * aether (CluvexStudio/Aether, AGPL-3.0): aether-android-{arm64,armv7}.tar.gz
//    -> libaether.so + pt/ helpers renamed to the exact names aether searches
//       for in nativeLibraryDir: libpsiphon-tunnel-core.so and liblyrebird.so
//  * hev-socks5-tunnel (heiher, MIT): hev-socks5-tunnel.aar
//    -> libhev-socks5-tunnel.so per ABI
//
// Pinned official releases (v5): aether v2.5.0, hev-socks5-tunnel 2.21.0,
// Xray-core v26.11.9, sing-box v1.14.10 (SHA-256 verified below). Direct versioned download URLs are used on purpose:
// the previous
// version regex-parsed the releases API JSON ("name" ... "browser_download_url")
// and the FIRST match paired the release's own "name" (e.g. "v2.5.0") with the
// first asset's URL, silently swallowing aether-android-arm64.tar.gz. The
// arm64 core therefore never reached the APK while the build stayed green.
//
// This task FAILS THE BUILD if any core cannot be downloaded, extracted or
// verified, so a green build always means the cores are really in the APK.
// ---------------------------------------------------------------------------
val fetchCores by tasks.registering {
    val outDir = layout.buildDirectory.dir("generated/jniLibs").get().asFile
    outputs.dir(outDir)
    outputs.upToDateWhen { false } // always re-fetch; never trust a stale dir
    doLast {
        fun download(url: String, dest: File) {
            var lastError: Exception? = null
            repeat(3) { attempt ->
                try {
                    val conn = URL(url).openConnection() as HttpURLConnection
                    conn.setRequestProperty("User-Agent", "KURD-VPN-build")
                    conn.instanceFollowRedirects = true
                    conn.connectTimeout = 30000; conn.readTimeout = 180000
                    val code = conn.responseCode
                    if (code !in 200..299) throw IllegalStateException("HTTP $code for $url")
                    dest.parentFile.mkdirs()
                    conn.inputStream.use { input -> dest.outputStream().use { input.copyTo(it) } }
                    println("fetchCores: downloaded $url -> ${dest.name} (${dest.length()} bytes)")
                    if (dest.length() < 10_000) throw IllegalStateException("suspiciously small download: $url (${dest.length()} bytes)")
                    return
                } catch (e: Exception) {
                    lastError = e
                    println("fetchCores: attempt ${attempt + 1} failed for $url: ${e.message}")
                    Thread.sleep(3000)
                }
            }
            throw IllegalStateException("download failed after 3 attempts: $url", lastError)
        }
        fun requireCore(file: File, minBytes: Long, what: String) {
            if (!file.isFile || file.length() < minBytes) {
                throw IllegalStateException(
                    "fetchCores: $what missing or too small: ${file.absolutePath} " +
                    "(exists=${file.exists()}, bytes=${if (file.exists()) file.length() else 0}, need >= $minBytes)")
            }
            println("fetchCores: OK $what = ${file.absolutePath} (${file.length()} bytes)")
        }

        // Start clean so leftovers from an older run can never mask a failure.
        outDir.deleteRecursively()
        outDir.mkdirs()
        val tmpDir = File(outDir, "_tmp").apply { mkdirs() }

        // --- aether (both ABIs are mandatory) ---
        val abiOf = mapOf("arm64" to "arm64-v8a", "armv7" to "armeabi-v7a")
        for ((arch, abi) in abiOf) {
            val asset = "aether-android-$arch.tar.gz"
            val tmp = File(tmpDir, asset)
            download("https://github.com/CluvexStudio/Aether/releases/download/v2.5.0/$asset", tmp)
            val destDir = File(outDir, abi).apply { mkdirs() }
            project.copy {
                from(project.tarTree(project.resources.gzip(tmp)))
                into(destDir)
                eachFile {
                    val rel = relativePath.pathString
                    val base = rel.substringAfterLast("/")
                    when {
                        // binary at archive root or in a subfolder
                        base == "aether" ->
                            setRelativePath(RelativePath(true, "libaether.so"))
                        // pt/ helpers (root pt/ or nested */pt/), keep original name
                        (rel.startsWith("pt/") || rel.contains("/pt/")) && base.isNotBlank() ->
                            setRelativePath(RelativePath(true, "lib$base.so"))
                        else -> exclude()
                    }
                }
                includeEmptyDirs = false
            }
            requireCore(File(destDir, "libaether.so"), 1_000_000, "aether $abi libaether.so")
            // Hard check, exact names: aether only finds its Psiphon/Tor
            // helpers as libpsiphon-tunnel-core.so / liblyrebird.so inside
            // nativeLibraryDir. A libpt_* name (v4) is invisible to it.
            requireCore(File(destDir, "libpsiphon-tunnel-core.so"), 1_000_000,
                "psiphon helper $abi libpsiphon-tunnel-core.so")
            requireCore(File(destDir, "liblyrebird.so"), 1_000_000,
                "tor helper $abi liblyrebird.so")
        }

        // --- hev-socks5-tunnel AAR (exact asset name confirmed in releases) ---
        val hevTmp = File(tmpDir, "hev-socks5-tunnel.aar")
        download(
            "https://github.com/heiher/hev-socks5-tunnel/releases/download/2.21.0/hev-socks5-tunnel.aar",
            hevTmp
        )
        project.copy {
            from(project.zipTree(hevTmp))
            into(outDir)
            include("jni/*/libhev-socks5-tunnel.so")
            eachFile {
                val rel = relativePath.pathString // jni/<abi>/libhev-socks5-tunnel.so
                val abi = rel.split("/").getOrNull(1)
                    ?: throw IllegalStateException("fetchCores: unexpected hev AAR entry: $rel")
                setRelativePath(RelativePath(true, abi, "libhev-socks5-tunnel.so"))
            }
            includeEmptyDirs = false
        }
        for (abi in abiOf.values) {
            requireCore(File(outDir, "$abi/libhev-socks5-tunnel.so"), 50_000, "hev $abi libhev-socks5-tunnel.so")
        }

        // --- Xray-core (official XTLS release; config methods need it) ---
        // arm64 has an official android asset; armv7 uses the static Go
        // linux-arm32 build (runs on Android; verify on a real armv7 device).
        val xrayAssets = mapOf(
            "arm64-v8a" to "Xray-android-arm64-v8a.zip",
            "armeabi-v7a" to "Xray-linux-arm32-v7a.zip",
        )
        for ((abi, asset) in xrayAssets) {
            val tmp = File(tmpDir, asset)
            download("https://github.com/XTLS/Xray-core/releases/download/v26.11.9/$asset", tmp)
            val destDir = File(outDir, abi).apply { mkdirs() }
            project.copy {
                from(project.zipTree(tmp))
                into(destDir)
                eachFile {
                    val base = relativePath.pathString.substringAfterLast("/")
                    if (base == "xray") setRelativePath(RelativePath(true, "libxray.so"))
                    else exclude()
                }
                includeEmptyDirs = false
            }
            requireCore(File(destDir, "libxray.so"), 5_000_000, "xray $abi libxray.so")
        }

        // --- sing-box (official SagerNet release, GPL-3.0-or-later) ---
        // Real android CLI binaries for both ABIs; TUIC/AnyTLS/full
        // Hysteria2 + rule-set routing. SHA-256 of each asset is pinned
        // and verified before extraction; a mismatch fails the build.
        val singBoxAssets = mapOf(
            "arm64-v8a" to ("sing-box-1.14.10-android-arm64.tar.gz" to
                "f0ba978bec169b8b1672c5c184915cf56de5f74507198c539866fe85048f0386"),
            "armeabi-v7a" to ("sing-box-1.14.10-android-arm.tar.gz" to
                "8803edac1d35141cc84b8c0b138195f03f0c38cb82215dd37d9554ee6507405d"),
        )
        for ((abi, assetAndHash) in singBoxAssets) {
            val (asset, expectedSha) = assetAndHash
            val tmp = File(tmpDir, asset)
            download(
                "https://github.com/SagerNet/sing-box/releases/download/v1.14.10/$asset",
                tmp
            )
            val digest = MessageDigest.getInstance("SHA-256")
            tmp.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (actualSha != expectedSha) {
                throw IllegalStateException(
                    "fetchCores: sing-box $abi SHA-256 mismatch: $actualSha != $expectedSha")
            }
            println("fetchCores: sing-box $abi SHA-256 OK")
            val destDir = File(outDir, abi).apply { mkdirs() }
            project.copy {
                from(project.tarTree(project.resources.gzip(tmp)))
                into(destDir)
                eachFile {
                    val base = relativePath.pathString.substringAfterLast("/")
                    when (base) {
                        "sing-box" -> setRelativePath(RelativePath(true, "libsingbox.so"))
                        // NaiveProxy outbound (Cronet) may ship its native
                        // library beside the binary; keep it if present so
                        // the naive outbound can really load at runtime.
                        "libcronet.so" -> setRelativePath(RelativePath(true, "libcronet.so"))
                        else -> exclude()
                    }
                }
                includeEmptyDirs = false
            }
            requireCore(File(destDir, "libsingbox.so"), 5_000_000,
                "sing-box $abi libsingbox.so")
        }

        tmpDir.deleteRecursively()
        println("fetchCores: all cores present:")
        outDir.walkTopDown().filter { it.isFile }.sortedBy { it.path }.forEach {
            println("fetchCores:   ${it.relativeTo(outDir).path} (${it.length()} bytes)")
        }
    }
}
tasks.named("preBuild") { dependsOn(fetchCores) }
// The generated jniLibs must exist before they are merged into the APK.
tasks.matching { it.name.startsWith("merge") && it.name.contains("JniLib") }
    .configureEach { dependsOn(fetchCores) }
