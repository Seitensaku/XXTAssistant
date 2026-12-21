import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
}

val xxtVersionName = (rootProject.findProperty("XXT_VERSION_NAME")?.toString()?.trim()).takeUnless { it.isNullOrEmpty() } ?: "2.2.6"
val xxtVersionCode = rootProject.findProperty("XXT_VERSION_CODE")?.toString()?.trim()?.toIntOrNull() ?: 226

android {
    namespace = "com.xxtcracked.mobile.plugin.exam"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.XxtAssistant.mobile.plugin.exam"
        minSdk = 26
        targetSdk = 37
        versionCode = xxtVersionCode
        versionName = xxtVersionName
    }

    val persistentPluginKeystore = rootProject.file("app/plugin_signer.p12")
    val keystorePropertiesFile = rootProject.file("keystore.properties")
    val keystoreProperties = Properties().apply {
        if (keystorePropertiesFile.isFile) {
            keystorePropertiesFile.inputStream().use { load(it) }
        }
    }
    val releaseStoreFileProp = keystoreProperties.getProperty("storeFile")?.trim().orEmpty()
    val releaseStorePasswordProp = keystoreProperties.getProperty("storePassword")?.trim().orEmpty()
    val releaseKeyAliasProp = keystoreProperties.getProperty("keyAlias")?.trim().orEmpty()
    val releaseKeyPasswordProp = keystoreProperties.getProperty("keyPassword")?.trim().orEmpty()
    val releaseKeystoreFile = releaseStoreFileProp.takeIf { it.isNotEmpty() }?.let { path ->
        val candidate = File(path)
        if (candidate.isAbsolute) candidate else rootProject.file(path)
    }
    val hasReleaseSigningConfig = releaseKeystoreFile != null &&
        releaseKeystoreFile.isFile &&
        releaseStorePasswordProp.isNotEmpty() &&
        releaseKeyAliasProp.isNotEmpty() &&
        releaseKeyPasswordProp.isNotEmpty()

    signingConfigs {
        if (persistentPluginKeystore.isFile) {
            create("pluginSigner") {
                storeFile = persistentPluginKeystore
                storeType = "PKCS12"
                storePassword = "neoPlugin2026"
                keyAlias = "neoplugin"
                keyPassword = "neoPlugin2026"
            }
        }
        if (hasReleaseSigningConfig) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releaseStorePasswordProp
                keyAlias = releaseKeyAliasProp
                keyPassword = releaseKeyPasswordProp
            }
        }
    }

    buildTypes {
        debug {
            if (persistentPluginKeystore.isFile) {
                signingConfig = signingConfigs.getByName("pluginSigner")
            }
        }
        release {
            isMinifyEnabled = false
            when {
                hasReleaseSigningConfig -> signingConfig = signingConfigs.getByName("release")
                persistentPluginKeystore.isFile -> signingConfig = signingConfigs.getByName("pluginSigner")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-ktx:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
