import java.io.File
import java.net.HttpURLConnection
import java.net.URL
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
        versionCode = 2
        versionName = "1.0.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    buildTypes {
        release { isMinifyEnabled = true; isShrinkResources = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") }
        debug { isMinifyEnabled = false }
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
            res.srcDir(layout.buildDirectory.dir("generated/res/icon"))
            jniLibs.srcDir(layout.buildDirectory.dir("generated/jniLibs"))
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
//    -> libaether.so (+ pt/ helpers as libpt_*.so)
//  * hev-socks5-tunnel (heiher, MIT): release AAR -> libhev-socks5-tunnel.so
// If a download fails the build still succeeds; the app then reports honestly
// that the core is missing instead of faking a connection.
// ---------------------------------------------------------------------------
val fetchCores by tasks.registering {
    val outDir = layout.buildDirectory.dir("generated/jniLibs").get().asFile
    outputs.dir(outDir)
    doLast {
        fun latestAssets(repo: String): List<Pair<String, String>> {
            val conn = URL("https://api.github.com/repos/$repo/releases/latest")
                .openConnection() as HttpURLConnection
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "KURD-VPN-build")
            conn.connectTimeout = 30000; conn.readTimeout = 30000
            val body = conn.inputStream.bufferedReader().readText()
            val assets = mutableListOf<Pair<String, String>>()
            Regex("\"name\"\\s*:\\s*\"([^\"]+)\"[^}]*?\"browser_download_url\"\\s*:\\s*\"([^\"]+)\"")
                .findAll(body).forEach { assets += it.groupValues[1] to it.groupValues[2] }
            return assets
        }
        fun download(url: String, dest: File) {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.setRequestProperty("User-Agent", "KURD-VPN-build")
            conn.connectTimeout = 30000; conn.readTimeout = 180000
            conn.inputStream.use { input -> dest.outputStream().use { input.copyTo(it) } }
        }
        val abiOf = mapOf("arm64" to "arm64-v8a", "armv7" to "armeabi-v7a")
        // --- aether ---
        try {
            val assets = latestAssets("CluvexStudio/Aether")
            for ((arch, abi) in abiOf) {
                val asset = assets.firstOrNull { it.first == "aether-android-$arch.tar.gz" } ?: continue
                val tmp = File(outDir, "aether-$arch.tar.gz")
                tmp.parentFile.mkdirs()
                download(asset.second, tmp)
                val destDir = File(outDir, abi).apply { mkdirs() }
                project.copy {
                    from(project.tarTree(project.resources.gzip(tmp)))
                    into(destDir)
                    eachFile {
                        val rel = relativePath.pathString
                        when {
                            rel == "aether" || rel.endsWith("/aether") ->
                                setRelativePath(RelativePath(true, "libaether.so"))
                            rel.contains("pt/") && !rel.endsWith("/") ->
                                setRelativePath(RelativePath(true, "libpt_" + rel.substringAfterLast("/") + ".so"))
                            else -> exclude()
                        }
                    }
                    includeEmptyDirs = false
                }
                tmp.delete()
                println("fetchCores: aether $arch -> $abi (${destDir.list()?.toList()})")
            }
        } catch (e: Exception) {
            println("fetchCores: WARNING aether download failed: ${e.message}")
        }
        // --- hev-socks5-tunnel AAR ---
        try {
            val assets = latestAssets("heiher/hev-socks5-tunnel")
            val aar = assets.firstOrNull { it.first.endsWith(".aar") }
            if (aar != null) {
                val tmp = File(outDir, "hev.aar")
                tmp.parentFile.mkdirs()
                download(aar.second, tmp)
                project.copy {
                    from(project.zipTree(tmp))
                    into(outDir)
                    include("jni/*/libhev-socks5-tunnel.so")
                    eachFile {
                        val rel = relativePath.pathString // jni/<abi>/libhev-socks5-tunnel.so
                        val abi = rel.split("/").getOrNull(1) ?: return@eachFile
                        setRelativePath(RelativePath(true, abi, "libhev-socks5-tunnel.so"))
                    }
                    includeEmptyDirs = false
                }
                tmp.delete()
                println("fetchCores: hev AAR ${aar.first} extracted")
            } else println("fetchCores: WARNING no hev AAR asset in latest release")
        } catch (e: Exception) {
            println("fetchCores: WARNING hev download failed: ${e.message}")
        }
    }
}
tasks.named("preBuild") { dependsOn(fetchCores) }
