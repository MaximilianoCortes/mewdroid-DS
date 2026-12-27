plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ch.plum.mewgenics"
    compileSdk = 35
    ndkVersion = "27.3.13750724"   // the NDK tools/build_android_so.sh uses
    buildToolsVersion = "35.0.0"
    defaultConfig {
        // Its own id, so that it installs next to the original port and touches nothing of it. MEW_APP_ID picks another.
        applicationId = System.getenv("MEW_APP_ID") ?: "io.github.espi0207.mewdroidduo"
        resValue("string", "app_id", applicationId!!)
        minSdk = 29
        targetSdk = 35
        versionCode = 30
        versionName = "1.0.10"
        ndk { abiFilters += "arm64-v8a" }
        val libMain = file("src/main/jniLibs/arm64-v8a/libmain.so")
        val isLazy = System.getenv("MEW_LAZY_JIT") == "1" ||
            (System.getenv("MEW_LAZY_JIT") != "0" && libMain.exists() && libMain.length() < 30_000_000L)
        buildConfigField("boolean", "LAZY_JIT", isLazy.toString())
        // the menu translates the game again when the format of the translated code changes
        val cacheRs = file("../../jit/src/cache.rs").readText()
        buildConfigField("int", "JIT_CACHE", Regex("CACHE_VERSION: u32 = (\\d+)").find(cacheRs)!!.groupValues[1])
    }
    buildFeatures { buildConfig = true; resValues = true }
    // Release signing: your own key via MEW_KEYSTORE (+ _PASSWORD, MEW_KEY_ALIAS, MEW_KEY_PASSWORD),
    // otherwise the SDK debug key, which is fine for sideloading.
    val ks = System.getenv("MEW_KEYSTORE")?.takeIf { it.isNotBlank() }
    signingConfigs {
        if (ks != null) create("own") {
            storeFile = file(ks)
            storePassword = System.getenv("MEW_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("MEW_KEY_ALIAS")
            keyPassword = System.getenv("MEW_KEY_PASSWORD")
        }
    }
    buildTypes {
        getByName("debug") { isDebuggable = true }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (ks != null) "own" else "debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        jniLibs { useLegacyPackaging = true }
        resources {
            excludes += setOf(
                "META-INF/INDEX.LIST",
                "META-INF/io.netty.versions.properties",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.SF",
                "META-INF/*.DSA",
                "META-INF/*.RSA"
            )
        }
    }
}

dependencies {
    implementation("in.dragonbra:javasteam:1.8.0")
    implementation("com.github.luben:zstd-jni:1.5.7-2@aar")
    implementation("org.tukaani:xz:1.10")
    implementation("com.google.protobuf:protobuf-java:4.31.1")
    implementation("org.bouncycastle:bcprov-jdk15to18:1.78.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.google.zxing:core:3.5.3")
}

// The second screen's page (our code; its drawings and texts are made on the device from the player's copy).
val panelWeb = tasks.register<Sync>("panelWeb") {
    from("../../panel-web") { include("index.html", "*.css", "*.js", "terreno.svg") }
    into(layout.buildDirectory.dir("panelWeb/panel"))
}
android.sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("panelWeb"))
tasks.named("preBuild") { dependsOn(panelWeb) }
