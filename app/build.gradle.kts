import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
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
        versionCode = 61474
        versionName = "6.14.76"
        // v6.8.5: arm64-v8a ONLY (user decision; a separate 32-bit
        // file will be built later). Halves the APK: every core was
        // packaged twice before.
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    // v6.8.4 root cause (akma's phone): every Actions build used a
    // FRESH auto-generated debug key, so each new APK had a different
    // signature and Android forced uninstall-first, wiping ALL app
    // data (Geph free account, configs, settings) on every update.
    // One fixed signing key (base64 text like icon.b64, decoded at
    // build time) makes updates install in place and keep data.
    // NOTE: repo is public, so this key is public; it only protects
    // update continuity. Move to an Actions secret later.
    signingConfigs {
        create("kurd") {
            val ksB64 = layout.projectDirectory
                .file("kurd-debug.keystore.b64").asFile
            val ksFile = layout.buildDirectory
                .file("kurd-debug.keystore").get().asFile
            ksFile.parentFile.mkdirs()
            ksFile.writeBytes(Base64.getDecoder().decode(
                ksB64.readText().replace(Regex("\\s"), "")))
            storeFile = ksFile
            storeType = "PKCS12"
            storePassword = "kurdvpn"
            keyAlias = "kurdvpn"
            keyPassword = "kurdvpn"
        }
    }
    buildTypes {
        release { isMinifyEnabled = true; isShrinkResources = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro"); signingConfig = signingConfigs.getByName("kurd") }
        debug { isMinifyEnabled = true; isShrinkResources = true; isDebuggable = false; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro"); signingConfig = signingConfigs.getByName("kurd") }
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
            // URnetwork SDK native lib (fetchUrSdk below); separate
            // dir because fetchCores wipes generated/jniLibs.
            jniLibs.srcDir(layout.buildDirectory.dir("generated/urJni").get().asFile)
            assets.srcDir(layout.buildDirectory.dir("generated/assets").get().asFile)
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
        // v6.13.26 (akma: icon did not change on his phone):
        // adaptive-icon foreground + per-density mipmaps, so
        // every launcher shows his exact eagle.
        listOf("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi")
            .forEach { density ->
                val dir = outDir.resolve("mipmap-$density")
                dir.mkdirs()
                // v6.13.44 cleanup: old icon names no longer
                // generated (same PNG was duplicated 6x/density).
                // v6.13.43: NEW resource names force launcher refresh
                // (old name stayed cached on his phone).
                dir.resolve("ic_launcher_kurd_eagle4.png").writeBytes(bytes)
                dir.resolve("ic_launcher_kurd_eagle4_round.png").writeBytes(bytes)
                val fg = outDir.resolve("drawable-$density")
                fg.mkdirs()
                fg.resolve("ic_launcher_kurd_eagle4_fg.png").writeBytes(bytes)
            }
        // Same eagle emblem inside the app (welcome screen logo).
        val assetsDir = layout.buildDirectory
            .dir("generated/assets").get().asFile
        assetsDir.mkdirs()
        assetsDir.resolve("icon.png").writeBytes(bytes)
        // v6.13.56: flying red eagle (transparent) for loading.
        val flyFile = layout.projectDirectory
            .file("loading_eagle.b64").asFile
        if (flyFile.exists()) {
            val flyBytes = Base64.getDecoder().decode(
                flyFile.readText().replace(Regex("\\s"), ""))
            assetsDir.resolve("loading_eagle.png")
                .writeBytes(flyBytes)
        }
    }
}
tasks.named("preBuild") { dependsOn(generateLauncherIcon) }

// URnetwork official SDK (MPL-2.0): pinned AAR from
// github.com/urnetwork/build releases, SHA-256 verified like the
// other cores. Only classes.jar + the arm64-v8a native lib are
// packaged (the AAR also carries other ABIs; arm64-only build).
// ~37 MB AAR; the packaged .so is the size cost of this protocol.
val fetchUrSdk by tasks.registering {
    val urDir = layout.buildDirectory.dir("generated/ur").get().asFile
    val urJniDir = layout.buildDirectory.dir("generated/urJni").get().asFile
    outputs.dir(urDir)
    outputs.dir(urJniDir)
    outputs.upToDateWhen { false }
    doLast {
        val version = "2026.12.28-1136907510"
        val asset = "URnetworkSdk-$version.aar"
        val tmp = File(urDir, asset)
        urDir.mkdirs(); urJniDir.mkdirs()
        var lastError: Exception? = null
        var downloaded = false
        repeat(3) { attempt ->
            if (!downloaded) try {
                val conn = URL(
                    "https://github.com/urnetwork/build/releases/" +
                        "download/v$version/$asset")
                    .openConnection() as HttpURLConnection
                conn.setRequestProperty("User-Agent", "KURD-VPN-build")
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 30000; conn.readTimeout = 300000
                val code = conn.responseCode
                if (code !in 200..299)
                    throw IllegalStateException("HTTP $code for $asset")
                conn.inputStream.use { input ->
                    tmp.outputStream().use { input.copyTo(it) } }
                println("fetchUrSdk: downloaded $asset (${tmp.length()} bytes)")
                downloaded = true
            } catch (e: Exception) {
                lastError = e
                println("fetchUrSdk: attempt ${attempt + 1} failed: ${e.message}")
                Thread.sleep(3000)
            }
        }
        if (!downloaded) throw IllegalStateException(
            "fetchUrSdk: download failed after 3 attempts", lastError)
        val digest = MessageDigest.getInstance("SHA-256")
        tmp.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        val expected =
            "ff2f6496c304b8ccc5e5ef6053b58b6f2f77c4a007a54de8f70dc5b418c6d803"
        if (actual != expected) throw IllegalStateException(
            "fetchUrSdk: $asset SHA-256 mismatch: $actual != $expected")
        println("fetchUrSdk: $asset SHA-256 OK")
        project.copy {
            from(project.zipTree(tmp))
            into(urDir)
            include("classes.jar")
            includeEmptyDirs = false
        }
        project.copy {
            from(project.zipTree(tmp))
            into(urJniDir)
            include("jni/arm64-v8a/*.so")
            eachFile {
                setRelativePath(RelativePath(
                    true, "arm64-v8a", name))
            }
            includeEmptyDirs = false
        }
        val classes = File(urDir, "classes.jar")
        if (!classes.isFile || classes.length() < 100_000)
            throw IllegalStateException(
                "fetchUrSdk: classes.jar missing/small (${classes.length()})")
        val sos = File(urJniDir, "arm64-v8a")
            .listFiles { f -> f.name.endsWith(".so") }?.toList()
            ?: emptyList()
        val soBytes = sos.sumOf { it.length() }
        if (sos.isEmpty() || soBytes < 5_000_000)
            throw IllegalStateException(
                "fetchUrSdk: arm64 native lib missing/small " +
                    "(${sos.map { it.name }} $soBytes bytes)")
        println("fetchUrSdk: classes.jar ${classes.length()} bytes, " +
            "native ${sos.map { "${it.name} ${it.length()}" }}")
        tmp.delete()
    }
}
tasks.named("preBuild") { dependsOn(fetchUrSdk) }
tasks.matching { it.name.startsWith("merge") && it.name.contains("JniLib") }
    .configureEach { dependsOn(fetchUrSdk) }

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
    // v6.8.7: real QR decoding from gallery images (ZXing core, Apache-2.0).
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.webkit:webkit:1.12.1")
    // URnetwork SDK classes (fetchUrSdk downloads + verifies the
    // pinned official AAR; native lib via generated/urJni).
    implementation(files(layout.buildDirectory
        .file("generated/ur/classes.jar")).builtBy(fetchUrSdk))
}

// ---------------------------------------------------------------------------
// Real cores, downloaded at build time from official GitHub releases (the repo
// is pushed through a text-only channel, so binaries cannot be committed).
//  * aether (CluvexStudio/Aether, AGPL-3.0): aether-android-{arm64,armv7}.tar.gz
//    -> libaether.so + pt/ helpers renamed to the exact names aether searches
//       for in nativeLibraryDir: libpsiphon-tunnel-core.so and liblyrebird.so
//  * hev-socks5-tunnel (heiher, MIT): hev-socks5-tunnel.aar
//    -> libhev-socks5-tunnel.so per ABI
//  * brook / chisel / awg: built from pinned Go source with
//    the official Go toolchain -> libbrook.so / libchisel.so /
//    libawg.so per ABI. OPTIONAL: a failure is logged loudly and
//    skipped (no empty file), it does not fail the build.
//
// Pinned official releases (v5): aether v2.5.0, hev-socks5-tunnel 2.21.0,
// Xray-core v26.11.9, sing-box v1.15.0-beta.6 (SHA-256 verified below; beta pin because ikev2-client/sstp-client endpoints only exist in 1.15). Direct versioned download URLs are used on purpose:
// the previous
// version regex-parsed the releases API JSON ("name" ... "browser_download_url")
// and the FIRST match paired the release's own "name" (e.g. "v2.5.0") with the
// first asset's URL, silently swallowing aether-android-arm64.tar.gz. The
// arm64 core therefore never reached the APK while the build stayed green.
//
// This task FAILS THE BUILD if any MANDATORY core cannot be downloaded,
// extracted or verified, so a green build always means those cores are
// really in the APK. The optional Go cores (brook/chisel) are
// the one exception: failure is logged and skipped, never silent.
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
        // v6.11.12: pinned SHA-256 for downloaded cores (official
        // GitHub release asset digests / Xray .dgst), same pattern as
        // sing-box below. A mismatch fails the build, never ships.
        fun verifySha256(file: File, expected: String, what: String) {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            val actual = digest.digest()
                .joinToString("") { "%02x".format(it) }
            if (actual != expected) throw IllegalStateException(
                "fetchCores: $what SHA-256 mismatch: $actual != $expected")
            println("fetchCores: $what SHA-256 OK")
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
        val abiOf = mapOf("arm64" to "arm64-v8a")
        for ((arch, abi) in abiOf) {
            val asset = "aether-android-$arch.tar.gz"
            val tmp = File(tmpDir, asset)
            download("https://github.com/patterniha/Aether/releases/download/v2.5.4/$asset", tmp)
            verifySha256(tmp,
                "6e39bf29d07fe5da5424a0a3ce804a830989cc69badacb49c49b346dd1a7ee0a",
                "aether $asset")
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
        verifySha256(hevTmp,
            "1bbdf035cf1185bcff63a3c8396b4949cff8cf385023d3f4d16dff786902ad34",
            "hev-socks5-tunnel.aar")
        project.copy {
            from(project.zipTree(hevTmp))
            into(outDir)
            include("jni/arm64-v8a/libhev-socks5-tunnel.so")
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
        )
        for ((abi, asset) in xrayAssets) {
            val tmp = File(tmpDir, asset)
            download("https://github.com/XTLS/Xray-core/releases/download/v26.12.22/$asset", tmp)
            verifySha256(tmp,
                "ba5dd0993cb79f43f061cdc786d1b01bd7476782696d787b4e43388daf129373",
                "xray $asset")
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

        // Geo data (geoip.dat/geosite.dat) ships inside the Xray zip;
        // keep it as app assets so routing rules (geoip:ir,
        // geosite:category-ads-all, ...) really work at runtime.
        run {
            val assetDir = layout.buildDirectory.dir("generated/assets").get().asFile
                .apply { mkdirs() }
            val tmp = File(tmpDir, xrayAssets.getValue("arm64-v8a"))
            project.copy {
                from(project.zipTree(tmp))
                into(assetDir)
                include("geoip.dat", "geosite.dat")
                eachFile {
                    setRelativePath(RelativePath(true,
                        relativePath.pathString.substringAfterLast("/")))
                }
                includeEmptyDirs = false
            }
            println("fetchCores: geo assets = " +
                assetDir.listFiles()?.joinToString { it.name + " " + it.length() })
        }

        // --- classic tor (Guardian Project tor-android, BSD-3-Clause) ---
        // v6.11.0: real ExitNodes exit-country selection needs little-t
        // tor; the aether core's arti Tor has no exit-country option.
        // Pinned Maven Central AAR; libtor.so (arm64) + geoip/geoip6
        // assets (country codes for ExitNodes) extracted from it.
        run {
            val torTmp = File(tmpDir, "tor-android.aar")
            download(
                "https://repo1.maven.org/maven2/info/guardianproject/" +
                    "tor-android/0.4.9.18.1/tor-android-0.4.9.18.1.aar",
                torTmp
            )
            val destDir = File(outDir, "arm64-v8a").apply { mkdirs() }
            project.copy {
                from(project.zipTree(torTmp))
                into(destDir)
                include("jni/arm64-v8a/libtor.so")
                eachFile {
                    setRelativePath(RelativePath(true, "libtor.so"))
                }
                includeEmptyDirs = false
            }
            requireCore(File(destDir, "libtor.so"), 3_000_000,
                "tor arm64-v8a libtor.so")
            val assetDir = layout.buildDirectory.dir("generated/assets")
                .get().asFile.apply { mkdirs() }
            project.copy {
                from(project.zipTree(torTmp))
                into(assetDir)
                include("res/raw/geoip", "res/raw/geoip6")
                eachFile {
                    val base = relativePath.pathString
                        .substringAfterLast("/")
                    setRelativePath(RelativePath(true, "tor-$base"))
                }
                includeEmptyDirs = false
            }
            requireCore(File(assetDir, "tor-geoip"), 1_000_000,
                "tor geoip asset")
            requireCore(File(assetDir, "tor-geoip6"), 1_000_000,
                "tor geoip6 asset")
        }

        // --- dnscrypt-proxy (official DNSCrypt release, ISC) ---
        // Real DNSCrypt protocol only (DoH/ODoH disabled in our
        // generated config); arm64 binary run as libdnscrypt.so.
        run {
            val tmp = File(tmpDir, "dnscrypt-proxy-android_arm64.zip")
            download(
                "https://github.com/DNSCrypt/dnscrypt-proxy/releases/" +
                    "download/2.1.22/" +
                    "dnscrypt-proxy-android_arm64-2.1.22.zip",
                tmp
            )
            verifySha256(tmp,
                "fd1a69c0f25ed7318a9791de446930133e3ca498e9453707e5bb33950f01ffe1",
                "dnscrypt-proxy android_arm64 2.1.22")
            val destDir = File(outDir, "arm64-v8a").apply { mkdirs() }
            project.copy {
                from(project.zipTree(tmp))
                into(destDir)
                include("android-arm64/dnscrypt-proxy")
                eachFile {
                    setRelativePath(RelativePath(true, "libdnscrypt.so"))
                }
                includeEmptyDirs = false
            }
            requireCore(File(destDir, "libdnscrypt.so"), 5_000_000,
                "dnscrypt arm64-v8a libdnscrypt.so")
        }

        // --- i2pd (Purple I2P official android binary, BSD-3) ---
        // Experimental I2P router; arm64 binary as libi2pd.so plus
        // reseed/family certificates as assets (copied to the app
        // data dir on first run; verify=true stays on).
        run {
            val tmp = File(tmpDir, "i2pd_android_binary.zip")
            download(
                "https://github.com/PurpleI2P/i2pd-android/releases/" +
                    "download/3.0.0/i2pd_3.0.0_android_binary.zip",
                tmp
            )
            verifySha256(tmp,
                "38b7ab84347153bd048134d6d2a13a7582a70b0c90d2e63261608223e752b9d6",
                "i2pd android binary 3.0.0")
            val destDir = File(outDir, "arm64-v8a").apply { mkdirs() }
            project.copy {
                from(project.zipTree(tmp))
                into(destDir)
                include("i2pd-aarch64")
                eachFile {
                    setRelativePath(RelativePath(true, "libi2pd.so"))
                }
                includeEmptyDirs = false
            }
            requireCore(File(destDir, "libi2pd.so"), 5_000_000,
                "i2pd arm64-v8a libi2pd.so")
            val assetDir = layout.buildDirectory.dir("generated/assets")
                .get().asFile.apply { mkdirs() }
            project.copy {
                from(project.zipTree(tmp))
                into(assetDir)
                include("certificates/**")
                eachFile {
                    val rel = relativePath.pathString
                    setRelativePath(RelativePath(true,
                        "i2p-certificates/" +
                            rel.removePrefix("certificates/")))
                }
                includeEmptyDirs = false
            }
            val certCount = File(assetDir, "i2p-certificates")
                .walkTopDown().count { it.isFile }
            if (certCount < 5) throw IllegalStateException(
                "fetchCores: i2p certificates missing (count=$certCount)")
            println("fetchCores: OK i2p certificates = $certCount files")
        }

        // --- CottenDNS client (TaJirax/cottenDNS, MIT lineage
        // MasterDnsVPN/StormDNS; official Android engine zip,
        // pinned + SHA-256 verified). DNS tunnel: needs the
        // user's own delegated domain + server key; no bundled
        // third-party servers/keys.
        run {
            val tmp = File(tmpDir, "cottendns-android.zip")
            download(
                "https://github.com/TaJirax/cottenDNS/releases/" +
                    "download/v2026.11.04.181149-ac8e86e/" +
                    "CottenDNS-Android-v2026.11.04.181149-ac8e86e.zip",
                tmp
            )
            verifySha256(tmp,
                "ba28b5e4121a41c9af1d5a44c6b892da3e750e61830a5fd3e487573fb0fef083",
                "CottenDNS android engine v2026.11.04")
            val destDir = File(outDir, "arm64-v8a").apply { mkdirs() }
            project.copy {
                from(project.zipTree(tmp))
                into(destDir)
                include("jniLibs/arm64-v8a/libcottendns_client.so")
                eachFile {
                    setRelativePath(RelativePath(true, "libcotten.so"))
                }
                includeEmptyDirs = false
            }
            requireCore(File(destDir, "libcotten.so"), 5_000_000,
                "cottendns arm64-v8a libcotten.so")
        }

        // --- sing-box (official SagerNet release, GPL-3.0-or-later) ---
        // Real android CLI binaries for both ABIs; TUIC/AnyTLS/full
        // Hysteria2 + rule-set routing + (v6.5.0) openvpn-client /
        // ikev2-client / sstp-client endpoints. Pinned to 1.15.0-beta.6
        // because IKEv2/SSTP endpoints only exist in 1.15; SHA-256 of
        // each asset (from the GitHub release digest) is pinned and
        // verified before extraction; a mismatch fails the build.
        val singBoxAssets = mapOf(
            "arm64-v8a" to ("sing-box-1.15.0-beta.7-android-arm64.tar.gz" to
                "e967a73fb5678eb3e09d7d1abd754af9f24b4323636894142f6160c2135f811f"),
        )
        for ((abi, assetAndHash) in singBoxAssets) {
            val (asset, expectedSha) = assetAndHash
            val tmp = File(tmpDir, asset)
            download(
                "https://github.com/SagerNet/sing-box/releases/download/v1.15.0-beta.7/$asset",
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


        // Firefox core is built from pinned source below with the
        // other Go cores (GOOS=android); the linux release binary
        // is not used on Android.

        // --- Go cores built from pinned source (v6.2, OPTIONAL) ---
        // brook (txthinking/brook, cli/brook), chisel and awg
        // (artem-russkikh/wireproxy-awg, cmd/wireproxy; AmneziaWG
        // client on amneziawg-go exposing SOCKS5) have no usable
        // official Android CLI binaries, so they are built here from
        // pinned source with the official Go toolchain for arm64+armv7
        // and packaged as libbrook.so / libchisel.so / libawg.so.
        // Unlike the mandatory cores above, a failure here must NOT
        // fail the whole build: it is logged loudly, no empty/partial
        // file is left behind, and the app must error honestly for
        // that one method while everything else keeps working.
        // Builds run in parallel (4 workers) with a shared module/build
        // cache under build/go-cache so repeat builds stay fast.
        try {
            val goVersion = "1.27.5"
            val goTar = File(tmpDir, "go$goVersion.linux-amd64.tar.gz")
            download("https://go.dev/dl/go$goVersion.linux-amd64.tar.gz", goTar)
            // SHA-256 published by go.dev for this exact archive.
            val goDigest = MessageDigest.getInstance("SHA-256")
            goTar.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    goDigest.update(buf, 0, n)
                }
            }
            val goSha = goDigest.digest().joinToString("") { "%02x".format(it) }
            val goShaExpected =
                "174b28eaedab04ef98bf14ee72d24122d14f66fcde618c76028b61d9f88fff91"
            if (goSha != goShaExpected) {
                throw IllegalStateException(
                    "Go toolchain SHA-256 mismatch: $goSha != $goShaExpected")
            }
            println("fetchCores: Go $goVersion toolchain SHA-256 OK")
            val goRoot = File(tmpDir, "goroot").apply { mkdirs() }
            project.copy {
                from(project.tarTree(project.resources.gzip(goTar)))
                into(goRoot)
                includeEmptyDirs = false
            }
            val goBin = File(goRoot, "go/bin/go")
            if (!goBin.isFile) throw IllegalStateException("go binary missing after extract")
            goBin.setExecutable(true)

            val cacheRoot = File(layout.buildDirectory.get().asFile, "go-cache")
            val goEnv = mapOf(
                "CGO_ENABLED" to "0",
                "GO111MODULE" to "on",
                "GOTOOLCHAIN" to "local",
                "GOPATH" to File(cacheRoot, "gopath").absolutePath,
                "GOMODCACHE" to File(cacheRoot, "gomodcache").absolutePath,
                "GOCACHE" to File(cacheRoot, "gocache").absolutePath,
                "HOME" to cacheRoot.absolutePath,
            )
            cacheRoot.mkdirs()

            // Run a command, capture output, hard timeout. Returns
            // exit code to output; -1 on timeout/start failure.
            fun runCmd(
                cmd: List<String>, dir: File,
                env: Map<String, String>, timeoutMin: Long,
            ): Pair<Int, String> {
                return try {
                    val pb = ProcessBuilder(cmd).directory(dir)
                        .redirectErrorStream(true)
                    pb.environment().putAll(env)
                    val proc = pb.start()
                    val out = StringBuilder()
                    val reader = Thread {
                        try {
                            proc.inputStream.bufferedReader().forEachLine {
                                synchronized(out) {
                                    if (out.length < 200_000) out.appendLine(it)
                                }
                            }
                        } catch (_: Exception) { }
                    }
                    reader.isDaemon = true; reader.start()
                    val done = proc.waitFor(timeoutMin, TimeUnit.MINUTES)
                    if (!done) {
                        proc.destroyForcibly()
                        -1 to "TIMEOUT after ${timeoutMin}min: ${cmd.joinToString(" ")}\n$out"
                    } else {
                        reader.join(5_000)
                        proc.exitValue() to out.toString()
                    }
                } catch (e: Exception) {
                    -1 to "failed to start ${cmd.firstOrNull()}: ${e.message}"
                }
            }

            // Pinned sources: name, archive URL (or git clone), package
            // path inside the source tree, output library name.
            data class GoCore(
                val name: String, val lib: String, val pkg: String,
                val archiveUrl: String?, val gitUrl: String?, val gitRef: String?,
                val subDir: String = "",
            )
            val goCores = listOf(
                GoCore(
                    "brook", "libbrook.so", "./cli/brook",
                    "https://github.com/txthinking/brook/archive/refs/tags/v20270101.tar.gz",
                    null, null,
                ),
                GoCore(
                    "awg", "libawg.so", "./cmd/wireproxy",
                    "https://github.com/artem-russkikh/wireproxy-awg/archive/refs/tags/v1.0.18.tar.gz",
                    null, null,
                ),
                GoCore(
                    "chisel", "libchisel.so", ".",
                    "https://github.com/jpillora/chisel/archive/refs/tags/v1.11.3.tar.gz",
                    null, null,
                ),
                // Arman Firefox core (GPL-3.0), unmodified, separate
                // process; module lives in core/ subdir.
                // v6.13.44: native SoftEther client, OUR source in
                // app/softether (govpn MIT), VPN Gate second path.
                GoCore(
                    "softether", "libsoftether.so", ".",
                    null, null, null,
                ),
                GoCore(
                    "trusttunnel", "libtrusttunnel.so",
                    "./cmd/sing-trusttunnel",
                    "https://github.com/xchacha20-poly1305/sing-trusttunnel/archive/refs/tags/v0.3.3.tar.gz",
                    null, null,
                ),
                GoCore(
                    "mieru", "libmieru.so", "./cmd/mieru",
                    "https://github.com/enfein/mieru/archive/refs/tags/v3.41.0.tar.gz",
                    null, null,
                ),
                GoCore(
                    "sudoku", "libsudoku.so", "./cmd/sudoku-tunnel",
                    "https://github.com/SUDOKU-ASCII/sudoku/archive/refs/tags/v0.5.2-2.tar.gz",
                    null, null,
                ),
                GoCore(
                    "fox", "libfox.so", "./cmd/arman-vpn-core",
                    "https://github.com/armanlife/arman-vpn-client/archive/refs/tags/v1.0.24.tar.gz",
                    null, null, "core",
                ),
                // Tor+DNSTT emergency path: upstream dnstt-client
                // (public domain/CC0), pinned release tag. Built as
                // libdnstt.so and run per public Tor bridge.
                // Tor Conjure PT (BSD-3, experimental upstream):
                // client only, pure Go. Bridge line is extracted
                // below from the repo's public client/torrc.
                GoCore(
                    "conjure", "libconjure.so", "./client",
                    null,
                    "https://gitlab.torproject.org/tpo/anti-censorship/pluggable-transports/conjure.git",
                    "main",
                ),
                GoCore(
                    "dnstt", "libdnstt.so", "./dnstt-client",
                    null,
                    "https://www.bamsoftware.com/git/dnstt.git",
                    "v1.20260501.0",
                ),
                // Lyrebird built from official source with the
                // same DNS-bootstrap patch as conjure (akma meek
                // log 2027-01-01: front lookup via refused system
                // DNS [::1]:53). Separate lib name so Aether's
                // bundled liblyrebird.so (phone-proven WebTunnel
                // via Aether) is never overwritten; TorClassic
                // prefers this one, falls back if absent.
                GoCore(
                    "lyrebird2", "liblyrebird2.so", "./cmd/lyrebird",
                    null,
                    "https://gitlab.torproject.org/tpo/anti-censorship/pluggable-transports/lyrebird.git",
                    "main",
                ),
            )
            val goAbis = listOf(
                Triple("arm64-v8a", "arm64", null as String?),
            )

            // Fetch each source tree once; a fetch failure skips only
            // that core (logged), never the whole build.
            val srcDirs = mutableMapOf<String, File>()
            for (core in goCores) {
                try {
                    val dest = File(tmpDir, "src-${core.name}").apply { mkdirs() }
                    if (core.archiveUrl == null && core.gitUrl == null) {
                        // Local source shipped in the repo (softether).
                        srcDirs[core.name] = layout.projectDirectory
                            .file(core.name).asFile
                    } else if (core.archiveUrl != null) {
                        val tar = File(tmpDir, "${core.name}-src.tar.gz")
                        download(core.archiveUrl, tar)
                        project.copy {
                            from(project.tarTree(project.resources.gzip(tar)))
                            into(dest)
                            includeEmptyDirs = false
                        }
                        // Archive wraps everything in one top folder.
                        val top = dest.listFiles()
                            ?.firstOrNull { it.isDirectory }
                            ?: dest
                        srcDirs[core.name] = if (core.subDir.isNotBlank())
                            File(top, core.subDir) else top
                    } else {
                        val cloneDir = File(dest, core.name)
                        var (code, out) = runCmd(
                            listOf(
                                "git", "clone", "--depth", "1", "--branch",
                                core.gitRef!!, core.gitUrl!!, cloneDir.absolutePath,
                            ),
                            dest, goEnv, 5,
                        )
                        if (code != 0) {
                            // dnstt upstream serves dumb HTTP, which
                            // rejects shallow clones ("dumb http
                            // transport does not support shallow
                            // capabilities" — v6.14.31-34 red builds:
                            // libdnstt.so mandatory but never built).
                            // Fall back to a full clone + checkout.
                            println("fetchCores: ${core.name} shallow " +
                                "clone failed, retrying full clone")
                            cloneDir.deleteRecursively()
                            val full = runCmd(
                                listOf("git", "clone", core.gitUrl!!,
                                    cloneDir.absolutePath),
                                dest, goEnv, 10,
                            )
                            code = full.first; out = full.second
                            if (code == 0) {
                                val co = runCmd(
                                    listOf("git", "checkout", "-q",
                                        core.gitRef!!),
                                    cloneDir, goEnv, 5,
                                )
                                code = co.first; out = co.second
                            }
                        }
                        if (code != 0) throw IllegalStateException(
                            "git clone failed (exit $code): ${out.takeLast(2000)}")
                        srcDirs[core.name] = cloneDir
                    }
                    println("fetchCores: ${core.name} source ready at ${srcDirs[core.name]}")
                } catch (e: Exception) {
                    println(
                        "fetchCores: WARNING optional core ${core.name} source " +
                        "fetch FAILED, skipping it (build continues): ${e.message}")
                }
            }

            // Conjure bridge line: copy the public Bridge line
            // from the pinned repo's client/torrc into generated
            // assets, so no stale/dead line is hardcoded here.
            srcDirs["conjure"]?.let { src ->
                try {
                    val torrc = File(src, "client/torrc")
                    val line = torrc.readLines()
                        .map { it.trim() }
                        .firstOrNull { it.startsWith("Bridge conjure ") }
                        ?.removePrefix("Bridge ")?.trim()
                    if (!line.isNullOrBlank()) {
                        val assetDir = layout.buildDirectory
                            .dir("generated/assets").get().asFile
                        assetDir.mkdirs()
                        File(assetDir, "conjure_bridge.txt")
                            .writeText(line + "\n")
                        println("fetchCores: conjure bridge line " +
                            "extracted from client/torrc")
                    } else println(
                        "fetchCores: WARNING no conjure Bridge " +
                        "line in client/torrc")
                } catch (e: Exception) {
                    println("fetchCores: WARNING conjure bridge " +
                        "extract failed: ${e.message}")
                }
            }

            // Conjure DNS bootstrap fix (akma log 2027-01-01):
            // the Go client resolved front/STUN hosts via the
            // system resolver, which Android refuses ([::1]:53),
            // so registration failed repeatedly. Inject a
            // package-main init() that forces the pure Go
            // resolver onto public UDP DNS by IP literal
            // (1.1.1.1 / 8.8.8.8 / 9.9.9.9 — UDP DNS answers on
            // his network); TLS SNI stays the real front name
            // because only resolution changes, not the dial
            // target name.
            srcDirs["conjure"]?.let { src ->
                try {
                    val clientDir = File(src, "client")
                    if (clientDir.isDirectory) {
                        File(clientDir, "kurd_dns.go").writeText(
                            "package main\n\n" +
                            "import (\n" +
                            "\t\"context\"\n" +
                            "\t\"net\"\n" +
                            "\t\"sync/atomic\"\n" +
                            "\t\"time\"\n" +
                            ")\n\n" +
                            "var kurdDnsTry uint32\n\n" +
                            "func init() {\n" +
                            "\tservers := []string{\"1.1.1.1:53\", " +
                            "\"8.8.8.8:53\", \"9.9.9.9:53\"}\n" +
                            "\tnet.DefaultResolver = &net.Resolver{\n" +
                            "\t\tPreferGo: true,\n" +
                            "\t\tDial: func(ctx context.Context, " +
                            "network, address string) " +
                            "(net.Conn, error) {\n" +
                            "\t\t\tn := atomic.AddUint32(" +
                            "&kurdDnsTry, 1)\n" +
                            "\t\t\td := net.Dialer{" +
                            "Timeout: 5 * time.Second}\n" +
                            "\t\t\treturn d.DialContext(ctx, " +
                            "\"udp\", servers[int(n)%len(servers)])\n" +
                            "\t\t},\n" +
                            "\t}\n" +
                            "}\n")
                        println("fetchCores: conjure DNS " +
                            "bootstrap patch injected")
                    }
                } catch (e: Exception) {
                    println("fetchCores: WARNING conjure DNS " +
                        "patch failed: ${e.message}")
                }
            }

            // Same DNS-bootstrap patch for lyrebird (meek_lite /
            // snowflake / webtunnel fronts resolve hostnames).
            srcDirs["lyrebird2"]?.let { src ->
                try {
                    val cmdDir = File(src, "cmd/lyrebird")
                    if (cmdDir.isDirectory) {
                        File(cmdDir, "kurd_dns.go").writeText(
                            "package main\n\n" +
                            "import (\n" +
                            "\t\"context\"\n" +
                            "\t\"net\"\n" +
                            "\t\"sync/atomic\"\n" +
                            "\t\"time\"\n" +
                            ")\n\n" +
                            "var kurdDnsTry uint32\n\n" +
                            "func init() {\n" +
                            "\tservers := []string{\"1.1.1.1:53\", " +
                            "\"8.8.8.8:53\", \"9.9.9.9:53\"}\n" +
                            "\tnet.DefaultResolver = &net.Resolver{\n" +
                            "\t\tPreferGo: true,\n" +
                            "\t\tDial: func(ctx context.Context, " +
                            "network, address string) " +
                            "(net.Conn, error) {\n" +
                            "\t\t\tn := atomic.AddUint32(" +
                            "&kurdDnsTry, 1)\n" +
                            "\t\t\td := net.Dialer{" +
                            "Timeout: 5 * time.Second}\n" +
                            "\t\t\treturn d.DialContext(ctx, " +
                            "\"udp\", servers[int(n)%len(servers)])\n" +
                            "\t\t},\n" +
                            "\t}\n" +
                            "}\n")
                        println("fetchCores: lyrebird DNS " +
                            "bootstrap patch injected")
                    }
                } catch (e: Exception) {
                    println("fetchCores: WARNING lyrebird DNS " +
                        "patch failed: ${e.message}")
                }
            }

            // v6.8.6 AmneziaWG fix (akma's phone log): wireproxy-awg
            // calls go-landlock at startup (main.lock ->
            // LandlockGetABIVersion); Android seccomp bans that
            // syscall, so libawg.so died with SIGSYS before ever
            // reading the config. Same class as Lantern's netlink
            // ban. Patch the pinned source at build time: empty the
            // lock()/lockNetwork() sandbox bodies (Android app
            // sandbox already confines the process) and drop the
            // landlock import if it becomes unused.
            srcDirs["awg"]?.let { src ->
                val mainGo = File(src, "cmd/wireproxy/main.go")
                if (mainGo.isFile) {
                    fun emptyBody(t: String, sig: String): String {
                        val start = t.indexOf(sig)
                        if (start < 0) return t
                        val open = t.indexOf('{', start)
                        if (open < 0) return t
                        var depth = 0
                        var i = open
                        while (i < t.length) {
                            when (t[i]) {
                                '{' -> depth++
                                '}' -> {
                                    depth--
                                    if (depth == 0) {
                                        return t.substring(0, open + 1) +
                                            "\n\t// landlock sandbox disabled on Android (SIGSYS)\n" +
                                            t.substring(i)
                                    }
                                }
                            }
                            i++
                        }
                        return t
                    }
                    var text = mainGo.readText()
                    val before = text
                    text = emptyBody(text, "func lock(")
                    text = emptyBody(text, "func lockNetwork(")
                    if (!text.contains("landlock.")) {
                        text = text.lines()
                            .filterNot { it.contains("go-landlock") }
                            .joinToString("\n")
                    }
                    if (text != before) {
                        mainGo.writeText(text)
                        println("fetchCores: awg landlock sandbox " +
                            "patched off for Android")
                    } else {
                        println("fetchCores: WARNING awg landlock " +
                            "patch found nothing to change")
                    }
                }
            }

            // v6.8.7 AmneziaWG traffic fix (akma's phone: handshake
            // response received, no traffic; same config works in the
            // official app): wireproxy's resolver shuffles A/AAAA and
            // dials the first, so an IPv6 answer on an IPv4-only
            // tunnel kills every dial; endpoint resolution can also
            // pick IPv6. Prefer IPv4 in both places (fall back to v6
            // only when no v4 answer exists).
            srcDirs["awg"]?.let { src ->
                val routineGo = File(src, "routine.go")
                if (routineGo.isFile) {
                    var t = routineGo.readText()
                    val before = t
                    t = t.replace(
                        "rand.Shuffle(size, func(i, j int) {\n\t\taddrs[i], addrs[j] = addrs[j], addrs[i]\n\t})",
                        "// v6.8.7: prefer IPv4 (IPv6-first dials die on IPv4-only tunnels)\n" +
                        "\tsort.SliceStable(addrs, func(i, j int) bool {\n" +
                        "\t\tai, _ := netip.ParseAddr(addrs[i])\n" +
                        "\t\taj, _ := netip.ParseAddr(addrs[j])\n" +
                        "\t\treturn ai.Is4() && !aj.Is4()\n\t})")
                    if (t != before && !t.contains("\"sort\"")) {
                        t = t.replace("import (", "import (\n\t\"sort\"", )
                    }
                    if (t != before) {
                        routineGo.writeText(t)
                        println("fetchCores: awg resolver IPv4-preference patched")
                    } else println("fetchCores: WARNING awg resolver patch no-op")
                }
                val configGo = File(src, "config.go")
                if (configGo.isFile) {
                    var t = configGo.readText()
                    val before = t
                    t = t.replace(
                        "func resolveIP(ip string) (*net.IPAddr, error) {\n\treturn net.ResolveIPAddr(\"ip\", ip)\n}",
                        "func resolveIP(ip string) (*net.IPAddr, error) {\n" +
                        "\t// v6.8.7: prefer an IPv4 endpoint answer\n" +
                        "\tif a, err := net.ResolveIPAddr(\"ip4\", ip); err == nil { return a, nil }\n" +
                        "\treturn net.ResolveIPAddr(\"ip\", ip)\n}")
                    if (t != before) {
                        configGo.writeText(t)
                        println("fetchCores: awg endpoint IPv4-preference patched")
                    } else println("fetchCores: WARNING awg endpoint patch no-op")
                }
            }


            // v6.13.40 Firefox fix: GOOS=android also matches the
            // linux build tag, so tray.go pulled fyne.io/systray
            // (undefined on android) and the fox core silently fell
            // back to a GOOS=linux binary, which never brought its
            // dashboard API up on akma's phone (30s, no token).
            // Exclude the desktop-linux files on android so the
            // real GOOS=android build succeeds (verified locally).
            srcDirs["fox"]?.let { src ->
                fun retag(rel: String, from: String, to: String) {
                    val f = File(src, rel)
                    if (!f.isFile) return
                    val t = f.readText()
                    if (t.contains(from)) {
                        f.writeText(t.replace(from, to))
                        println("fetchCores: fox retagged $rel")
                    }
                }
                retag("internal/desktop/tray.go",
                    "//go:build windows || linux",
                    "//go:build windows || (linux && !android)")
                retag("internal/desktop/tray_other.go",
                    "//go:build !windows && !linux",
                    "//go:build (!windows && !linux) || android")
                retag("internal/desktop/programs_other.go",
                    "//go:build !windows && !linux",
                    "//go:build (!windows && !linux) || android")
                // Anchored regex: only the real package clause at
                // line start is retagged, never a comment/string
                // mentioning it, and never twice.
                run {
                    val f = File(src,
                        "internal/desktop/programs_linux.go")
                    if (f.isFile) {
                        val t = f.readText()
                        val pkg = Regex("(?m)^package desktop\\b")
                        if (!t.contains("//go:build linux && !android") &&
                            pkg.containsMatchIn(t)) {
                            f.writeText(pkg.replaceFirst(t,
                                "//go:build linux && !android\n\n" +
                                    "package desktop"))
                            println("fetchCores: fox retagged " +
                                "internal/desktop/programs_linux.go")
                        }
                    }
                }
                retag("internal/desktop/sysproxy_linux.go",
                    "//go:build linux\n",
                    "//go:build linux && !android\n")
                retag("internal/desktop/sysproxy_other.go",
                    "//go:build !windows && !linux && !darwin",
                    "//go:build (!windows && !linux && !darwin) || android")
            }

            // Build every (core, ABI) in parallel; GOOS=android first,
            // GOOS=linux as fallback (pure-Go static binaries run on
            // Android either way, same as the armv7 Xray core above).
            val pool = Executors.newFixedThreadPool(4)
            try {
                val futures = mutableListOf<Future<String>>()
                for (core in goCores) {
                    val src = srcDirs[core.name] ?: continue
                    for ((abi, goarch, goarm) in goAbis) {
                        futures.add(pool.submit(Callable<String> {
                            val destFile = File(outDir, "$abi/${core.lib}")
                            try {
                                destFile.parentFile.mkdirs()
                                var lastOut = ""
                                var built = false
                                for (goos in if (core.name == "fox") listOf("android") else listOf("android", "linux")) {
                                    val env = goEnv + mapOf(
                                        "GOOS" to goos, "GOARCH" to goarch,
                                    ) + (if (goarm != null)
                                        mapOf("GOARM" to goarm) else emptyMap())
                                    val (code, out) = runCmd(
                                        listOf(
                                            goBin.absolutePath, "build",
                                            "-trimpath", "-ldflags", "-s -w",
                                            "-o", destFile.absolutePath, core.pkg,
                                        ),
                                        src, env, 12,
                                    )
                                    lastOut = out
                                    if (code == 0 && destFile.isFile &&
                                        destFile.length() >= 500_000
                                    ) {
                                        built = true
                                        println(
                                            "fetchCores: ${core.name} $abi built " +
                                            "with GOOS=$goos GOARCH=$goarch")
                                        break
                                    }
                                    println(
                                        "fetchCores: ${core.name} $abi GOOS=$goos " +
                                        "failed (exit $code), " +
                                        (if (goos == "android") "retrying GOOS=linux"
                                        else "giving up on this ABI"))
                                    destFile.delete()
                                }
                                if (!built) throw IllegalStateException(
                                    "go build failed for both GOOS values: " +
                                    lastOut.takeLast(3000))
                                requireCore(destFile, 500_000,
                                    "${core.name} $abi ${core.lib}")
                                "${core.name} $abi OK"
                            } catch (e: Exception) {
                                // Never leave an empty/partial core behind.
                                destFile.delete()
                                println(
                                    "fetchCores: WARNING optional core " +
                                    "${core.name} $abi FAILED, ${core.lib} " +
                                    "will be absent from the APK and that " +
                                    "method must error honestly (build " +
                                    "continues): ${e.message}")
                                "${core.name} $abi FAILED"
                            }
                        }))
                    }
                }
                futures.forEach { println("fetchCores: go-core result: ${it.get()}") }
            } finally {
                pool.shutdown()
            }
        } catch (e: Exception) {
            println(
                "fetchCores: WARNING optional Go cores (brook/chisel) " +
                "FAILED as a whole, continuing without them; those " +
                "methods must error honestly: ${e.message}")
            // Remove any partial optional core so nothing empty ships.
            for (abi in listOf("arm64-v8a")) {
                for (lib in listOf("libbrook.so", "libawg.so", "libchisel.so", "libfox.so", "libsoftether.so", "libdnstt.so")) {
                    val f = File(outDir, "$abi/$lib")
                    if (f.isFile && f.length() < 500_000) f.delete()
                }
            }
        }

        // v6.11.1: AmneziaWG is phone-proven and its card claims a
        // real engine, so it is MANDATORY like Geph/Lantern — a build
        // without libawg.so must fail loudly, never ship green with a
        // dead AmneziaWG card.
        requireCore(File(outDir, "arm64-v8a/libawg.so"), 500_000,
            "awg arm64-v8a libawg.so (mandatory)")
        // v6.13.41: Firefox card claims a real Mozilla engine, so
        // libfox.so is mandatory too — a build without it must fail
        // loudly, never ship green with a dead Firefox card.
        requireCore(File(outDir, "arm64-v8a/libfox.so"), 500_000,
            "fox arm64-v8a libfox.so (mandatory)")
        // v6.13.44: SoftEther is VPN Gate's promised second path;
        // a build without it must fail loudly, not ship silently.
        requireCore(File(outDir, "arm64-v8a/libsoftether.so"), 500_000,
            "softether arm64-v8a libsoftether.so (mandatory)")
        // Tor+DNSTT card claims a real dnstt engine; mandatory too.
        requireCore(File(outDir, "arm64-v8a/libdnstt.so"), 500_000,
            "dnstt arm64-v8a libdnstt.so (mandatory)")

        // --- Geph + Lantern engines (v6.6.0, MANDATORY) ---
        // geph5-client (MPL-2.0, Rust) and Lantern Radiance lanternd
        // (GPL-3.0, Go, novpn SOCKS tag) built from pinned official
        // source by the scripts in app/. Mandatory: their cards claim
        // a real engine, so a failed build must fail loudly here
        // instead of shipping a label without the binary.
        run {
            val goBin = File(tmpDir, "goroot/go/bin/go")
            val scripts = listOf(
                "geph" to listOf("bash",
                    layout.projectDirectory.file("build-geph.sh").asFile.absolutePath,
                    outDir.absolutePath, tmpDir.absolutePath),
                "lantern" to listOf("bash",
                    layout.projectDirectory.file("build-lantern.sh").asFile.absolutePath,
                    outDir.absolutePath, tmpDir.absolutePath,
                    goBin.absolutePath),
            )
            for ((name, cmd) in scripts) {
                println("fetchCores: building $name engine (this takes a while)...")
                val pb = ProcessBuilder(cmd).redirectErrorStream(true)
                pb.environment()["ANDROID_HOME"] =
                    System.getenv("ANDROID_HOME") ?: ""
                val proc = pb.start()
                val reader = Thread {
                    try {
                        proc.inputStream.bufferedReader().forEachLine {
                            println("fetchCores[$name]: $it")
                        }
                    } catch (_: Exception) { }
                }
                reader.isDaemon = true; reader.start()
                val done = proc.waitFor(50, TimeUnit.MINUTES)
                if (!done) {
                    proc.destroyForcibly()
                    throw IllegalStateException("fetchCores: $name engine build TIMEOUT")
                }
                reader.join(5_000)
                if (proc.exitValue() != 0) {
                    throw IllegalStateException(
                        "fetchCores: $name engine build FAILED exit=" +
                        proc.exitValue() + " (see fetchCores[$name] lines above)")
                }
            }
            for (abi in listOf("arm64-v8a")) {
                requireCore(File(outDir, "$abi/libgeph.so"), 3_000_000,
                    "geph $abi libgeph.so")
                requireCore(File(outDir, "$abi/liblanternd.so"), 10_000_000,
                    "lantern $abi liblanternd.so")
            }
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

// Diagnostic: surface compiler errors as GitHub annotations
// (public API) since the full Actions log needs sign-in.
gradle.buildFinished {
    if (failure != null) {
        try {
            val daemonDir = File(System.getProperty("user.home"),
                ".gradle/daemon")
            val logs = daemonDir.walkTopDown()
                .filter { it.isFile && it.name.endsWith(".out.log") }
                .sortedByDescending { it.lastModified() }.toList()
            val text = logs.firstOrNull()?.readText() ?: ""
            val lines = text.lines()
                .filter { it.contains("error:") || it.startsWith("e: ") ||
                    it.contains("fetchCores: WARNING") ||
                    it.contains("missing or too small") ||
                    it.contains("FAILED") || it.contains("What went wrong") }
                .distinct().takeLast(12).joinToString(" | ")
            println("::error title=KURD_COMPILE_ERRORS::" +
                lines.replace("%", "%25").take(1800))
        } catch (t: Throwable) {
            println("::error title=KURD_DIAG_FAIL::" + t.message)
        }
    }
}
