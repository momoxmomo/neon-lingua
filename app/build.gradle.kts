import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 自分用の版:gradlew assembleRelease -Pmine(app/src/mine があるときだけ。GitHubには入れない)
val mine = providers.gradleProperty("mine").isPresent && file("src/mine").exists()

android {
    namespace = "com.example.livetranslator"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.neonlingua.translator"
        minSdk = if (mine) 28 else 29   // Android 9 で使える PIPE は自分用の版だけ
        targetSdk = 34
        versionCode = 8
        versionName = "1.5"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    // 公開用の署名鍵(signing/keystore.properties があればそれを使う。無ければデバッグ鍵)
    val keyProps = Properties().apply {
        val f = rootProject.file("signing/keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    signingConfigs {
        if (keyProps.isNotEmpty()) create("release") {
            storeFile = rootProject.file("signing/" + keyProps.getProperty("storeFile"))
            storePassword = keyProps.getProperty("storePassword")
            keyAlias = keyProps.getProperty("keyAlias")
            keyPassword = keyProps.getProperty("keyPassword")
        }
    }
    buildFeatures { buildConfig = true }
    defaultConfig { buildConfigField("boolean", "MINE", "$mine") }
    if (mine) {
        sourceSets["main"].java.srcDir("src/mine/java")
        sourceSets["release"].manifest.srcFile("src/mine/AndroidManifest.xml")
        sourceSets["debug"].manifest.srcFile("src/mine/AndroidManifest.xml")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = mine
    }
    kotlinOptions {
        jvmTarget = "17"
        if (mine) freeCompilerArgs += "-Xskip-metadata-version-check"
    }
    if (mine) packaging { resources.excludes += listOf("META-INF/DEPENDENCIES", "META-INF/*.md", "META-INF/LICENSE*", "META-INF/NOTICE*") }
    androidResources {
        noCompress += listOf("mdl", "fst", "int", "conf", "mat", "txt", "dubm", "ie", "stats")
    }
}

dependencies {
    implementation("com.alphacephei:vosk-android:0.3.47")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.1")
    if (mine) {
        implementation(files("src/mine/libs/michi.aar"))   // 外出先からの接続(内蔵Tailscale)
        implementation("com.github.teamnewpipe:NewPipeExtractor:v0.27.2")
        implementation("androidx.media3:media3-exoplayer:1.4.1")
        implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
        implementation("androidx.media3:media3-ui:1.4.1")
        coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    }
}

// ビルドしたAPKをデスクトップにコピーする
//   デバッグ版 → LiveTranslator.apk(自分の確認用)
//   リリース版 → NeonLingua-v(バージョン).apk(公開用)
val apkBuildDir = layout.buildDirectory.get().asFile
val appVersion = android.defaultConfig.versionName
fun copyApk(from: String, name: String) {
    val apk = File(apkBuildDir, from).takeIf { it.exists() } ?: return
    val dest = File(File(System.getProperty("user.home"), "Desktop"), name)
    apk.copyTo(dest, overwrite = true)
    println("APKをデスクトップにコピーしました: $dest")
}
tasks.register("copyApkToDesktop") {
    doLast { copyApk("outputs/apk/debug/app-debug.apk", "LiveTranslator.apk") }
}
tasks.register("copyReleaseApkToDesktop") {
    doLast { copyApk("outputs/apk/release/app-release.apk", "NeonLingua${if (mine) "-me" else ""}-v$appVersion.apk") }
}
tasks.matching { it.name == "assembleDebug" }.configureEach { finalizedBy("copyApkToDesktop") }
tasks.matching { it.name == "assembleRelease" }.configureEach { finalizedBy("copyReleaseApkToDesktop") }
