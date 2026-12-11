import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

val websiteBrowserPackage = providers.gradleProperty("zigsWebsiteBrowserPackage").orNull.orEmpty()
val websiteBrowserCertificate = providers.gradleProperty("zigsWebsiteBrowserCertificateSha256").orNull.orEmpty()
val websiteConnectionEnabled = websiteBrowserPackage.isNotEmpty() || websiteBrowserCertificate.isNotEmpty()
if (websiteConnectionEnabled) {
    require(websiteBrowserPackage.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")) &&
        websiteBrowserCertificate.matches(Regex("[a-fA-F0-9]{64}"))) {
        "Set both the website browser package and its SHA-256 signing certificate digest."
    }
}

// Seeker Edition API (Genesis Token check, complimentary Pro, CoinGecko data). No API keys ship in the app.
val seekerApi = providers.gradleProperty("zigsSeekerApi").orNull ?: "https://seeker-api.zigs.app/"
val isLoopback = seekerApi.matches(Regex("http://(127\\.0\\.0\\.1|localhost)(:[0-9]+)?/"))
require(seekerApi.matches(Regex("https://[a-z0-9.-]+(:[0-9]+)?/")) || isLoopback) {
    "zigsSeekerApi must be an https:// origin (or local http://127.0.0.1:port/ for debug) ending in /."
}

val releaseSigningFile = rootProject.file("keystore.properties")
val releaseSigningProperties = Properties().apply {
    if (releaseSigningFile.isFile) releaseSigningFile.inputStream().use { load(it) }
}
fun releaseSigning(env: String, key: String): String? =
    providers.environmentVariable(env).orNull?.takeIf { it.isNotBlank() }
        ?: releaseSigningProperties.getProperty(key)?.takeIf { it.isNotBlank() }
val releaseStoreFile = releaseSigning("ZIGS_UPLOAD_STORE_FILE", "storeFile")
val releaseStorePassword = releaseSigning("ZIGS_UPLOAD_STORE_PASSWORD", "storePassword")
val releaseKeyAlias = releaseSigning("ZIGS_UPLOAD_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = releaseSigning("ZIGS_UPLOAD_KEY_PASSWORD", "keyPassword")
val releaseSigningValues = listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword)
val releaseSigningConfigured = releaseSigningValues.all { it != null }
require(releaseSigningConfigured || releaseSigningValues.all { it == null }) {
    "Set all four upload key values (store file, store password, key alias, key password) or none."
}

val zigsVersionCode = (providers.gradleProperty("zigsVersionCode").orNull
    ?: providers.environmentVariable("ZIGS_VERSION_CODE").orNull ?: "1").toInt()
val zigsVersionName = providers.gradleProperty("zigsVersionName").orNull
    ?: providers.environmentVariable("ZIGS_VERSION_NAME").orNull ?: "0.1.0"
val flexaPublishableKey = (providers.gradleProperty("zigsFlexaPublishableKey").orNull
    ?: providers.environmentVariable("ZIGS_FLEXA_PUBLISHABLE_KEY").orNull ?: "").trim()
require(flexaPublishableKey.isEmpty() || flexaPublishableKey.matches(Regex("[A-Za-z0-9_\\-]{8,128}"))) {
    "zigsFlexaPublishableKey must be empty or an alphanumeric Flexa publishable key."
}
require(zigsVersionCode in 1..2_100_000_000) { "zigsVersionCode must be between 1 and 2100000000." }
require(zigsVersionName.matches(Regex("\\d+\\.\\d+\\.\\d+([-.][0-9A-Za-z.]+)?"))) {
    "zigsVersionName must look like 1.2.3 or 1.2.3-beta.1."
}

android {
    namespace = "app.zigs.android"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "app.zigs.seeker"
        minSdk = 33
        targetSdk = 36
        versionCode = zigsVersionCode
        versionName = zigsVersionName
        ndk { abiFilters.addAll(listOf("arm64-v8a", "x86_64")) }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        manifestPlaceholders["websiteConnectionEnabled"] = websiteConnectionEnabled.toString()
        manifestPlaceholders["websiteBrowserPackage"] = websiteBrowserPackage.ifEmpty { "com.android.chrome" }
        buildConfigField("String", "WEBSITE_BROWSER_PACKAGE", "\"$websiteBrowserPackage\"")
        buildConfigField("String", "SEEKER_API", "\"$seekerApi\"")
        buildConfigField("String", "FLEXA_PUBLISHABLE_KEY", "\"$flexaPublishableKey\"")
        buildConfigField("String", "WEBSITE_BROWSER_CERTIFICATE", "\"${websiteBrowserCertificate.lowercase()}\"")
    }

    signingConfigs {
        if (releaseSigningConfigured) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            if (providers.gradleProperty("zigsJudgeInstall").orNull == "true") {
                applicationIdSuffix = ".demo"
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseSigningConfigured) signingConfig = signingConfigs.getByName("release")
        }
    }

    packaging {
        jniLibs { useLegacyPackaging = false }
    }


    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

}

kotlin.compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.browser:browser:1.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("info.guardianproject:tor-android:0.4.9.17")
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("com.google.zxing:core:3.5.4")
    implementation("co.flexa:spend:1.1.3")
    implementation(libs.multimult)
    implementation(libs.seeker.connect)
    implementation(libs.seeker.connect.compose)
    implementation("com.solanamobile:seedvault-wallet-sdk:0.4.0")
    implementation("androidx.work:work-runtime-ktx:2.11.0")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
