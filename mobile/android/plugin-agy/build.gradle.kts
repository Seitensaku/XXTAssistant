import java.io.File

plugins {
    id("com.android.application")
}

val repoRootDir = rootProject.projectDir.parentFile.parentFile
val mobileDir = rootProject.projectDir.parentFile
val fetchCliScript = mobileDir.resolve("scripts/fetch_linux_arm64_clis.py")
val pluginJniDir = file("src/main/jniLibs/arm64-v8a")
val pluginAssetsDir = file("src/main/assets")

fun resolveHostPythonExe(): String {
    val isWin = System.getProperty("os.name").lowercase().contains("win")
    val bundled = repoRootDir.resolve(if (isWin) "runtime/python.exe" else "runtime/bin/python3")
    if (bundled.isFile) return bundled.absolutePath
    val pathEnv = System.getenv("PATH") ?: ""
    val pathDirs = pathEnv.split(File.pathSeparator).filter { it.isNotBlank() }.map { File(it) }
    val names = if (isWin) listOf("python.exe", "python3.exe", "py.exe") else listOf("python3", "python")
    for (dir in pathDirs) {
        for (name in names) {
            val cand = File(dir, name)
            if (cand.isFile && cand.canExecute()) return cand.absolutePath
        }
    }
    if (isWin) {
        val localApp = System.getenv("LOCALAPPDATA")
        if (!localApp.isNullOrBlank()) {
            val pyBase = File(localApp, "Programs/Python")
            val found = pyBase.listFiles()
                ?.filter { it.isDirectory && it.name.startsWith("Python3") }
                ?.sortedByDescending { it.name }
                ?.map { File(it, "python.exe") }
                ?.firstOrNull { it.isFile }
            if (found != null) return found.absolutePath
        }
    }
    return if (isWin) "python" else "python3"
}

val fetchPluginAgy by tasks.registering(Exec::class) {
    description = "Fetches VA39-patched Antigravity (agy) + Termux glibc into plugin-agy."
    val jni = pluginJniDir
    val assets = pluginAssetsDir
    onlyIf {
        !jni.resolve("libagy_va39.so").isFile ||
            !jni.resolve("libagy_ld.so").isFile ||
            !assets.resolve("glibc_soname_map.json").isFile
    }
    executable = resolveHostPythonExe()
    args(
        fetchCliScript.absolutePath,
        "--if-missing",
        "--out-jnilibs", jni.absolutePath,
        "--out-assets", assets.absolutePath,
        "--targets", "agy",
    )
}

val xxtVersionName = (rootProject.findProperty("XXT_VERSION_NAME")?.toString()?.trim()).takeUnless { it.isNullOrEmpty() } ?: "2.2.6"
val xxtVersionCode = rootProject.findProperty("XXT_VERSION_CODE")?.toString()?.trim()?.toIntOrNull() ?: 226

android {
    namespace = "com.xxtcracked.neo.plugin.agy"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.XxtAssistant.mobile.plugin.agy"
        minSdk = 26
        targetSdk = 37
        versionCode = xxtVersionCode
        versionName = xxtVersionName

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    val persistentPluginKeystore = rootProject.file("app/plugin_signer.p12")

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
    }

    buildTypes {
        debug {
            if (persistentPluginKeystore.isFile) {
                signingConfig = signingConfigs.getByName("pluginSigner")
            }
        }
        release {
            isMinifyEnabled = false
            if (persistentPluginKeystore.isFile) {
                signingConfig = signingConfigs.getByName("pluginSigner")
            }
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += setOf(
                "**/libagy_va39.so",
                "**/libagy_ld.so",
                "**/libagy.so",
                "**/libglibc_*.so",
            )
        }
    }
}

tasks.named("preBuild") {
    dependsOn(fetchPluginAgy)
}

tasks.configureEach {
    if ((name.startsWith("merge") && name.endsWith("JniLibFolders")) ||
        (name.startsWith("merge") && name.endsWith("Assets"))
    ) {
        dependsOn(fetchPluginAgy)
    }
}
