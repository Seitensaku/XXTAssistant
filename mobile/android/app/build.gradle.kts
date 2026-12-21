import java.io.File
import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

// ==================== Monorepo Single-Source-of-Truth Auto-Sync ====================
// Root workspace (e.g. D:\project\xuexitong_cracked) holds the sole authoritative core/ and web/ trees.
// Every Android build automatically mirrors them without duplicating source files in Git.
val repoRootDir = rootProject.projectDir.parentFile.parentFile
val mobileDir = rootProject.projectDir.parentFile
val generatedNeoAssetsDir = layout.buildDirectory.get().dir("generated/neo_assets").asFile
val generatedMobilePyDir = layout.buildDirectory.get().dir("generated/mobile_python").asFile

val syncSharedNeoPayload by tasks.registering(Sync::class) {
    description = "Syncs shared root core/ and web/ into Android assets for zero-drift dual-platform updates."
    into(generatedNeoAssetsDir.resolve("neo_payload"))
    from(repoRootDir.resolve("core")) {
        into("core")
        exclude("**/__pycache__/**", "**/*.pyc", "**/*.pyo")
    }
    from(repoRootDir.resolve("web")) {
        into("web")
    }
    doLast {
        // Write deterministic SHA-256 fingerprint so AssetRuntimeSyncer updates filesDir only when core/web changed
        val payloadDir = generatedNeoAssetsDir.resolve("neo_payload")
        val digest = MessageDigest.getInstance("SHA-256")
        val fileList = mutableListOf<String>()
        payloadDir.walkTopDown()
            .filter { it.isFile && it.name != "bundle_manifest.txt" && it.name != "bundle_hash.txt" }
            .sortedBy { it.relativeTo(payloadDir).invariantSeparatorsPath }
            .forEach { file ->
                val rel = file.relativeTo(payloadDir).invariantSeparatorsPath
                fileList.add(rel)
                digest.update(rel.toByteArray(Charsets.UTF_8))
                digest.update(file.readBytes())
            }
        val hashHex = digest.digest().joinToString("") { "%02x".format(it) }
        payloadDir.resolve("bundle_hash.txt").writeText(hashHex, Charsets.UTF_8)
        payloadDir.resolve("bundle_manifest.txt").writeText(fileList.joinToString("\n"), Charsets.UTF_8)
    }
}

val syncMobilePythonBridge by tasks.registering(Sync::class) {
    description = "Syncs mobile Python adapters into Chaquopy Python sources."
    into(generatedMobilePyDir)
    from(mobileDir) {
        include("android_bridge.py", "android_cli_arm64.py", "android_study_data.py")
    }
    from(mobileDir.resolve("scripts")) {
        include("fetch_linux_arm64_clis.py")
    }
}

val cleanStaleExamPluginAsset by tasks.registering {
    description = "Ensures no nested APK or keystore is embedded inside main app assets (prevents AV dropper false positives)."
    val staleExamDir = generatedNeoAssetsDir.resolve("exam_plugin")
    val staleTemplatesDir = generatedNeoAssetsDir.resolve("plugin_templates")
    doLast {
        if (staleExamDir.exists()) {
            staleExamDir.deleteRecursively()
        }
        if (staleTemplatesDir.exists()) {
            staleTemplatesDir.deleteRecursively()
        }
    }
}

val xxtVersionName = (rootProject.findProperty("XXT_VERSION_NAME")?.toString()?.trim()).takeUnless { it.isNullOrEmpty() } ?: "2.2.6"
val xxtVersionCode = rootProject.findProperty("XXT_VERSION_CODE")?.toString()?.trim()?.toIntOrNull() ?: 226

fun registerExportAllPluginApksTask(taskName: String, variantName: String) = tasks.register(taskName) {
    val variantCap = variantName.replaceFirstChar { it.uppercaseChar() }
    description = "Builds all 4 standalone plugin APKs ($variantName) and copies them alongside the main app $variantName APK output (never inside main APK assets)."
    val pluginSpecs = listOf(
        Triple(":plugin-exam", "plugin-exam", "XxtAssistant-Plugin-exam.apk"),
        Triple(":plugin-agy", "plugin-agy", "XxtAssistant-Plugin-agy.apk"),
        Triple(":plugin-claude", "plugin-claude", "XxtAssistant-Plugin-claude.apk"),
        Triple(":plugin-codex", "plugin-codex", "XxtAssistant-Plugin-codex.apk"),
    )
    dependsOn(pluginSpecs.map { "${it.first}:assemble$variantCap" })
    outputs.upToDateWhen { false }

    val appBuildDir = layout.buildDirectory
    val appReleaseExportDir = project.file("release")
    val mainApkReleaseName = "aaaXxtAssistant_v${xxtVersionName}_Android.apk"
    val injectedApkLoc = (findProperty("android.injected.apk.location")?.toString() ?: "").trim()
    val pluginDirs = pluginSpecs.map { (projPath, moduleName, outName) ->
        Triple(project(projPath).layout.buildDirectory, moduleName, outName)
    }

    doLast {
        val primaryDestDir = appBuildDir.dir("outputs/apk/$variantName").get().asFile
        val destDirs = mutableListOf(primaryDestDir)
        if (variantName == "release") {
            appReleaseExportDir.mkdirs()
            destDirs += appReleaseExportDir
        }
        if (injectedApkLoc.isNotEmpty()) {
            destDirs += File(injectedApkLoc)
            destDirs += File(injectedApkLoc, variantName)
        }
        val resolvedDests = destDirs.distinctBy { it.canonicalPath }

        for ((pluginBuildDir, moduleName, outName) in pluginDirs) {
            val candidates = mutableListOf<File>()
            val redirectFile = pluginBuildDir
                .file("intermediates/apk_ide_redirect_file/$variantName/create${variantCap}ApkListingFileRedirect/redirect.txt")
                .get().asFile
            if (redirectFile.isFile) {
                val listingLine = redirectFile.readLines(Charsets.UTF_8)
                    .firstOrNull { it.startsWith("listingFile=") }
                    ?.substringAfter("listingFile=")
                    ?.trim()
                    .orEmpty()
                if (listingLine.isNotEmpty()) {
                    val listingFile = File(listingLine).let { lf ->
                        if (lf.isAbsolute) lf else redirectFile.parentFile.resolve(lf).normalize()
                    }
                    val redirectDir = listingFile.parentFile
                    if (redirectDir != null && redirectDir.isDirectory) {
                        candidates += redirectDir.resolve("$moduleName-$variantName.apk")
                        candidates += redirectDir.resolve("$moduleName-$variantName-unsigned.apk")
                        redirectDir.listFiles()
                            ?.filter { it.isFile && it.name.endsWith(".apk") }
                            ?.let { candidates += it }
                    }
                }
            }
            candidates += pluginBuildDir.file("outputs/apk/$variantName/$moduleName-$variantName.apk").get().asFile
            if (variantName == "release") {
                candidates += pluginBuildDir.file("outputs/apk/release/$moduleName-release-unsigned.apk").get().asFile
            }
            candidates += pluginBuildDir.file("intermediates/apk/$variantName/$moduleName-$variantName.apk").get().asFile
            val src = candidates
                .distinctBy { it.canonicalPath }
                .filter { it.isFile && it.length() > 32 * 1024L }
                .maxByOrNull { it.lastModified() }
                ?: error("Could not locate built $moduleName-$variantName.apk")

            for (dir in resolvedDests) {
                if (dir == primaryDestDir || (variantName == "release" && dir == appReleaseExportDir) || dir.isDirectory) {
                    dir.mkdirs()
                    val dest = File(dir, outName)
                    if (src.canonicalPath != dest.canonicalPath) {
                        src.copyTo(dest, overwrite = true)
                    }
                }
            }
        }

        if (variantName == "release") {
            val mainCandidates = mutableListOf<File>()
            val mainRedirectFile = appBuildDir
                .file("intermediates/apk_ide_redirect_file/release/createReleaseApkListingFileRedirect/redirect.txt")
                .get().asFile
            if (mainRedirectFile.isFile) {
                val listingLine = mainRedirectFile.readLines(Charsets.UTF_8)
                    .firstOrNull { it.startsWith("listingFile=") }
                    ?.substringAfter("listingFile=")
                    ?.trim()
                    .orEmpty()
                if (listingLine.isNotEmpty()) {
                    val listingFile = File(listingLine).let { lf ->
                        if (lf.isAbsolute) lf else mainRedirectFile.parentFile.resolve(lf).normalize()
                    }
                    val redirectDir = listingFile.parentFile
                    if (redirectDir != null && redirectDir.isDirectory) {
                        mainCandidates += redirectDir.resolve("app-release.apk")
                        mainCandidates += redirectDir.resolve("app-release-unsigned.apk")
                        redirectDir.listFiles()
                            ?.filter { it.isFile && it.name.endsWith(".apk") && !it.name.startsWith("XxtAssistant-Plugin-") }
                            ?.let { mainCandidates += it }
                    }
                }
            }
            mainCandidates += appBuildDir.file("outputs/apk/release/app-release.apk").get().asFile
            mainCandidates += appBuildDir.file("outputs/apk/release/app-release-unsigned.apk").get().asFile
            mainCandidates += appBuildDir.file("intermediates/apk/release/app-release.apk").get().asFile
            val mainSrc = mainCandidates
                .distinctBy { it.canonicalPath }
                .filter { it.isFile && it.length() > 32 * 1024L && !it.name.startsWith("XxtAssistant-Plugin-") }
                .maxByOrNull { it.lastModified() }
            if (mainSrc != null) {
                appReleaseExportDir.listFiles()
                    ?.filter {
                        it.isFile &&
                            it.name.startsWith("aaaXxtAssistant_v") &&
                            it.name.endsWith("_Android.apk") &&
                            it.name != mainApkReleaseName
                    }
                    ?.forEach { it.delete() }
                val mainExportDest = File(appReleaseExportDir, mainApkReleaseName)
                if (mainSrc.canonicalPath != mainExportDest.canonicalPath) {
                    mainSrc.copyTo(mainExportDest, overwrite = true)
                }
                val primaryNamedDest = File(primaryDestDir, mainApkReleaseName)
                if (mainSrc.canonicalPath != primaryNamedDest.canonicalPath) {
                    mainSrc.copyTo(primaryNamedDest, overwrite = true)
                }
                logger.lifecycle("[XxtAssistant] Exported release APKs to ${appReleaseExportDir.absolutePath} (main: $mainApkReleaseName)")
            } else {
                logger.warn("[XxtAssistant] Main app release APK not found for export to ${appReleaseExportDir.absolutePath}")
            }
        }
    }
}

val exportDebugPluginApksBesideApp = registerExportAllPluginApksTask("exportDebugPluginApksBesideApp", "debug")
val exportReleasePluginApksBesideApp = registerExportAllPluginApksTask("exportReleasePluginApksBesideApp", "release")

// ==================== Slim Main APK (Plugin Mode Default) ====================
// By default, the main APK stays slim (~25-35 MB) and loads ARM64 CLIs from standalone plugin APKs
// (:plugin-agy / :plugin-claude / :plugin-codex) installed on demand via Android PackageInstaller.
// Pass -PbundleAgy=true (and optional -PbundleCliTargets=agy,claude,codex) to build an all-in-one APK.
val shouldBundleAgyCli = (findProperty("bundleAgy")?.toString()?.toBooleanStrictOrNull()) ?: false
val pluginBaseUrlProp = (findProperty("pluginBaseUrl")?.toString() ?: "").trim().trimEnd('/')
val bundleCliTargets = (findProperty("bundleCliTargets")?.toString() ?: "agy,claude,codex")
    .split(",", " ")
    .map { it.trim().lowercase() }
    .filter { it in setOf("agy", "claude", "codex") }
    .ifEmpty { listOf("agy", "claude", "codex") }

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

val agyBundledBin = file("src/main/jniLibs/arm64-v8a/libagy_va39.so")
val agyBundledLd = file("src/main/jniLibs/arm64-v8a/libagy_ld.so")
val agySonameMap = file("src/main/assets/glibc_soname_map.json")
val claudeBundledBin = file("src/main/jniLibs/arm64-v8a/libclaude.so")
val muslBundledLd = file("src/main/jniLibs/arm64-v8a/libmusl_ld.so")
val codexBundledBin = file("src/main/jniLibs/arm64-v8a/libcodex.so")
val fetchCliScript = mobileDir.resolve("scripts/fetch_linux_arm64_clis.py")

val bundleAndroidAgyCli by tasks.registering(Exec::class) {
    description = "Auto-fetches VA39-patched Antigravity (agy) + Android Termux glibc into jniLibs/arm64-v8a/."
    val targets = bundleCliTargets
    val enabledFlag = shouldBundleAgyCli
    val agyBin = agyBundledBin
    val agyLd = agyBundledLd
    val sonameMap = agySonameMap
    val claudeBin = claudeBundledBin
    val muslLd = muslBundledLd
    val codexBin = codexBundledBin
    onlyIf {
        if (!enabledFlag) return@onlyIf false
        val needAgy = "agy" in targets && (!agyBin.isFile || !agyLd.isFile || !sonameMap.isFile)
        val needClaude = "claude" in targets && (!claudeBin.isFile || !muslLd.isFile)
        val needCodex = "codex" in targets && !codexBin.isFile
        needAgy || needClaude || needCodex
    }
    executable = resolveHostPythonExe()
    args(listOf(fetchCliScript.absolutePath, "--if-missing", "--targets") + targets)
}

android {
    namespace = "com.xxtcracked.neo"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.XxtAssistant.mobile"
        minSdk = 26
        targetSdk = 36
        versionCode = xxtVersionCode
        versionName = xxtVersionName

        val escapedPluginBaseUrl = pluginBaseUrlProp.replace("\\", "\\\\").replace("\"", "\\\"")
        buildConfigField("String", "PLUGIN_BASE_URL", "\"$escapedPluginBaseUrl\"")

        ndk {
            // Chaquopy 17 + Python 3.12+ targets 64-bit ABIs (including 16 KB page-size Android 15-17 devices)
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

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
        release {
            isMinifyEnabled = false
            if (hasReleaseSigningConfig) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets {
        getByName("main") {
            assets.srcDir(generatedNeoAssetsDir)
        }
    }

    packaging {
        jniLibs {
            // Required so optional Linux ARM64 CLIs placed in jniLibs/arm64-v8a/lib*.so
            // are extracted to nativeLibraryDir and permitted to execute under Android 10-17 W^X SELinux rules.
            useLegacyPackaging = true
            // When plugin mode is active (default), exclude any previously cached CLI .so files from the main APK
            // so the main APK stays slim while plugin APKs (:plugin-agy / :plugin-claude / :plugin-codex) carry them.
            if (!shouldBundleAgyCli) {
                excludes += setOf(
                    "**/libagy_va39.so",
                    "**/libagy_ld.so",
                    "**/libagy.so",
                    "**/libglibc_*.so",
                    "**/libmusl_ld.so",
                    "**/libclaude.so",
                    "**/libcodex.so",
                )
            }
            // Never strip bundled Go/Rust/glibc/musl CLI ELF binaries (stripping breaks Go runtime & ld-linux)
            keepDebugSymbols += setOf(
                "**/libagy_va39.so",
                "**/libagy_ld.so",
                "**/libagy.so",
                "**/libglibc_*.so",
                "**/libmusl_ld.so",
                "**/libclaude.so",
                "**/libcodex.so",
            )
        }
    }
}

chaquopy {
    defaultConfig {
        version = "3.13"
    }
    sourceSets {
        getByName("main") {
            srcDir(generatedMobilePyDir)
        }
    }
}

tasks.named("preBuild") {
    dependsOn(syncSharedNeoPayload, syncMobilePythonBridge, bundleAndroidAgyCli, cleanStaleExamPluginAsset)
}

tasks.configureEach {
    if ((name.startsWith("merge") || name.startsWith("generate") || name.startsWith("compress")) && name.endsWith("Assets")) {
        dependsOn(syncSharedNeoPayload, bundleAndroidAgyCli, cleanStaleExamPluginAsset)
    }
    if (name.contains("lint", ignoreCase = true) &&
        name != "cleanStaleExamPluginAsset" &&
        name != "exportDebugPluginApksBesideApp" &&
        name != "exportReleasePluginApksBesideApp"
    ) {
        dependsOn(syncSharedNeoPayload, bundleAndroidAgyCli, cleanStaleExamPluginAsset)
    }
    if (name == "assembleDebug") {
        finalizedBy(exportDebugPluginApksBesideApp)
    }
    if (name == "assembleRelease") {
        finalizedBy(exportReleasePluginApksBesideApp)
    }
    if (name.startsWith("merge") && name.endsWith("JniLibFolders")) {
        dependsOn(bundleAndroidAgyCli)
    }
    if (name.contains("Python", ignoreCase = true) && name != "syncMobilePythonBridge") {
        dependsOn(syncMobilePythonBridge)
    }
}

dependencies {
    // Jetpack Compose BOM + Material 3 Expressive (Android 17 UI guidelines)
    implementation(platform("androidx.compose:compose-bom:2026.02.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.compose.material3:material3-window-size-class:1.5.0")
    implementation("androidx.compose.material:material-icons-extended")

    // Core AndroidX / Activity / Lifecycle / Edge-to-Edge / WebKit
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.webkit:webkit:1.14.0")

    // Coroutines for non-blocking backend & Live Updates state streaming
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // Local JVM unit tests
    testImplementation("junit:junit:4.13.2")
}
