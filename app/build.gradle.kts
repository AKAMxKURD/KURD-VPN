import java.util.Base64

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
        versionCode = 1
        versionName = "0.1.0-phase1"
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
        jniLibs { useLegacyPackaging = false }
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
    sourceSets {
        getByName("main") {
            res.srcDir(layout.buildDirectory.dir("generated/res/icon"))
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
