@file:Suppress("UnstableApiUsage")

import com.google.protobuf.gradle.id
import groovy.json.JsonSlurper
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.OffsetDateTime
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.agp.app)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.lsplugin.apksign)
    alias(libs.plugins.protobuf)
    id("kotlin-parcelize")
}

val androidCompileSdkVersion = rootProject.extra["androidCompileSdkVersion"] as Int
val androidCompileSdkVersionMinor = rootProject.extra["androidCompileSdkVersionMinor"] as Int
val androidCompileNdkVersion = rootProject.extra["androidCompileNdkVersion"] as String
val androidBuildToolsVersion = rootProject.extra["androidBuildToolsVersion"] as String
val androidMinSdkVersion = rootProject.extra["androidMinSdkVersion"] as Int
val androidTargetSdkVersion = rootProject.extra["androidTargetSdkVersion"] as Int
val androidSourceCompatibility = rootProject.extra["androidSourceCompatibility"] as JavaVersion
val androidTargetCompatibility = rootProject.extra["androidTargetCompatibility"] as JavaVersion
val managerVersionCode = rootProject.extra["managerVersionCode"] as Int
val managerVersionName = rootProject.extra["managerVersionName"] as String

private data class KpmReleaseAsset(
    val name: String,
    val url: String,
    val size: Long,
)

private data class KpmRelease(
    val tag: String,
    val timestamp: Long,
    val assets: Map<String, KpmReleaseAsset>,
)

/**
 * The rolling `kpm-ci` release is updated in place, so replacing its assets
 * does not move its publication timestamp. Prefer it by tag instead of relying
 * on the timestamp sort; KPM_RELEASE_TAG (env) or -PkpmReleaseTag pins another
 * tag. A pinned/preferred tag that lacks the required assets falls back to the
 * newest complete release with a warning.
 */
private val kpmReleaseTagOverride: String? =
    providers.gradleProperty("kpmReleaseTag").orNull?.takeIf { it.isNotBlank() }
        ?: System.getenv("KPM_RELEASE_TAG")?.takeIf { it.isNotBlank() }

private fun kpmPreferredReleaseTag(): String =
    kpmReleaseTagOverride ?: "kpm-ci"

private fun kpmSelectRelease(
    releases: List<KpmRelease>,
    needs: (KpmRelease) -> Boolean,
): KpmRelease? {
    val preferred = kpmPreferredReleaseTag()
    return releases.firstOrNull { it.tag == preferred && needs(it) }
        ?: releases.firstOrNull(needs)
}

private fun List<KpmRelease>.hasReleaseTag(tag: String): Boolean = any { it.tag == tag }

private fun kpmReleaseApiUrl(): String =
    System.getenv("KPM_RELEASE_API")?.takeIf { it.isNotBlank() }
        ?: "https://git.zako.shirkneko.top:20004/api/v1/repos/shirkneko/SukiSU_KernelPatch_patch/releases"

private fun kpmReleaseToken(): String? =
    System.getenv("KPM_TOOLS_TOKEN")?.takeIf { it.isNotBlank() }
        ?: System.getenv("KPM_RELEASE_TOKEN")?.takeIf { it.isNotBlank() }

private fun kpmConnection(url: String, accept: String): HttpURLConnection {
    val connection = URI(url).toURL().openConnection() as HttpURLConnection
    connection.connectTimeout = 10_000
    connection.readTimeout = 30_000
    connection.useCaches = false
    connection.setRequestProperty("User-Agent", "SukiSU-Manager-build")
    connection.setRequestProperty("Accept", accept)
    kpmReleaseToken()?.let { token ->
        if (url.startsWith("https://git.zako.shirkneko.top:20004")) {
            connection.setRequestProperty("Authorization", "token $token")
        }
    }
    return connection
}

private fun kpmReadText(url: String): String {
    val connection = kpmConnection(url, "application/json")
    try {
        check(connection.responseCode == HttpURLConnection.HTTP_OK) {
            "HTTP ${connection.responseCode} for $url"
        }
        return connection.inputStream.bufferedReader().use { it.readText() }
    } finally {
        connection.disconnect()
    }
}

/**
 * The `/releases/latest` endpoint excludes pre-releases, so read the full list.
 * Keep a newest-first order for the fallback; the rolling `kpm-ci` tag is
 * preferred by tag in [kpmSelectRelease] because its timestamp does not move
 * when CI replaces the assets.
 */
private fun kpmFetchReleases(): List<KpmRelease> {
    val parsed = JsonSlurper().parseText(kpmReadText("${kpmReleaseApiUrl()}?limit=50"))
    check(parsed is List<*>) { "KPM release API returned a non-list response" }
    return parsed.mapNotNull { raw ->
        val release = raw as? Map<*, *> ?: return@mapNotNull null
        if (release["draft"] == true) return@mapNotNull null
        val tag = release["tag_name"] as? String ?: return@mapNotNull null
        val published = (release["published_at"] ?: release["created_at"]) as? String ?: ""
        val timestamp = runCatching {
            OffsetDateTime.parse(published).toInstant().toEpochMilli()
        }.getOrDefault(0L)
        val assets = (release["assets"] as? List<*>)
            .orEmpty()
            .mapNotNull { assetRaw ->
                val asset = assetRaw as? Map<*, *> ?: return@mapNotNull null
                val name = asset["name"] as? String ?: return@mapNotNull null
                val url = asset["browser_download_url"] as? String ?: return@mapNotNull null
                val size = (asset["size"] as? Number)?.toLong() ?: 0L
                KpmReleaseAsset(name, url, size)
            }
            .associateBy { it.name }
        KpmRelease(tag, timestamp, assets)
    }.sortedByDescending { it.timestamp }
}

private fun kpmDownload(url: String, target: File): File {
    target.parentFile?.let {
        check(it.isDirectory || it.mkdirs()) { "Cannot create ${it.absolutePath}" }
    }
    target.delete()
    try {
        val connection = kpmConnection(url, "application/octet-stream")
        try {
            check(connection.responseCode == HttpURLConnection.HTTP_OK) {
                "HTTP ${connection.responseCode} for $url"
            }
            val expectedSize = connection.contentLengthLong
            connection.inputStream.use { input ->
                target.outputStream().use { input.copyTo(it) }
            }
            check(target.length() >= 1024 && (expectedSize < 0 || target.length() == expectedSize)) {
                "incomplete download (${target.length()} of $expectedSize bytes) for $url"
            }
        } finally {
            connection.disconnect()
        }
    } catch (networkError: Exception) {
        target.delete()
        val curlCommand = mutableListOf(
            "curl", "--fail", "--location", "--retry", "3", "--silent", "--show-error",
        )
        kpmReleaseToken()?.let { token ->
            if (url.startsWith("https://git.zako.shirkneko.top:20004")) {
                curlCommand += listOf("--header", "Authorization: token $token")
            }
        }
        curlCommand += listOf("--output", target.absolutePath, url)
        val process = ProcessBuilder(*curlCommand.toTypedArray()).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        check(process.waitFor() == 0 && target.length() >= 1024) {
            "curl failed for $url: ${output.trim()}"
        }
    }
    return target
}

val isPrBuild = project.findProperty("IS_PR_BUILD")?.toString()?.toBoolean() ?: false
// Installs as com.li.CoreSU; the code namespace stays com.sukisu.nova so the
// ported Compose tree keeps compiling unchanged. DirtyFrag's own classes already
// ship in package com.li.CoreSU, so they land in the same application id the
// payload expects.
val defaultManagerPackageName = if (isPrBuild) "com.li.CoreSU.pr" else "com.li.CoreSU"
val defaultManagerName = if (isPrBuild) "SukiSU PR" else "SukiSU Nova"
val managerPackageName = project.findProperty("KSU_PACKAGE_NAME")?.toString() ?: defaultManagerPackageName
val managerName = project.findProperty("KSU_NAME")?.toString() ?: defaultManagerName

apksign {
    storeFileProperty = "KEYSTORE_FILE"
    storePasswordProperty = "KEYSTORE_PASSWORD"
    keyAliasProperty = "KEY_ALIAS"
    keyPasswordProperty = "KEY_PASSWORD"
}

protobuf {
    protoc {
        artifact = libs.protobuf.protoc.get().toString()
    }
    generateProtoTasks {
        ofNonTest().forEach { task ->
            task.builtins {
                id("java") {
                    option("lite")
                }
                id("kotlin") {
                    option("lite")
                }
            }
        }
    }
}

val baseCFlags = listOf(
    "-Wall", "-Qunused-arguments", "-fvisibility=hidden", "-fvisibility-inlines-hidden",
    "-fno-exceptions", "-fno-stack-protector", "-fomit-frame-pointer",
    "-Wno-builtin-macro-redefined", "-Wno-unused-value", "-D__FILE__=__FILE_NAME__"
)
val baseCppFlags = baseCFlags + "-fno-rtti"

android {
    namespace = "com.sukisu.nova"

    buildTypes {
        debug {
            externalNativeBuild {
                cmake {
                    arguments += listOf("-DCMAKE_CXX_FLAGS_DEBUG=-Og", "-DCMAKE_C_FLAGS_DEBUG=-Og")
                }
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            vcsInfo.include = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            externalNativeBuild {
                cmake {
                    arguments += "-DDEBUG_SYMBOLS_PATH=${layout.buildDirectory.get().asFile.absolutePath}/symbols"
                    arguments += "-DCMAKE_BUILD_TYPE=Release"

                    val releaseFlags = listOf(
                        "-flto", "-ffunction-sections", "-fdata-sections", "-Wl,--gc-sections",
                        "-fno-unwind-tables", "-fno-asynchronous-unwind-tables", "-Wl,--exclude-libs,ALL"
                    )
                    val configFlags = listOf("-Oz", "-DNDEBUG").joinToString(" ")

                    cppFlags += releaseFlags
                    cFlags += releaseFlags

                    arguments += listOf(
                        "-DCMAKE_CXX_FLAGS_RELEASE=$configFlags",
                        "-DCMAKE_C_FLAGS_RELEASE=$configFlags",
                        "-DCMAKE_SHARED_LINKER_FLAGS=-Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,--icf=all -s -Wl,--hash-style=sysv -Wl,-z,norelro"
                    )
                }
            }
        }
    }

    buildFeatures {
        aidl = true
        buildConfig = true
        resValues = true
        compose = true
        prefab = true
    }

    packaging {
        dex {
            useLegacyPackaging = true
        }
        jniLibs {
            useLegacyPackaging = true
            excludes += "lib/*/libandroidx.graphics.path.so"
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    androidResources {
        generateLocaleConfig = true
    }
    compileSdk {
        version =
            release(androidCompileSdkVersion) {
                minorApiLevel = androidCompileSdkVersionMinor
            }
    }
    buildToolsVersion = androidBuildToolsVersion
    ndkVersion = androidCompileNdkVersion

    defaultConfig {
        minSdk = androidMinSdkVersion
        targetSdk = androidTargetSdkVersion
        versionCode = managerVersionCode
        versionName = managerVersionName
        applicationId = managerPackageName

        buildConfigField("boolean", "IS_PR_BUILD", isPrBuild.toString())
        val commit = providers.exec { commandLine("git", "rev-parse", "HEAD") }.standardOutput.asText.get().trim()
        buildConfigField("String", "MANAGER_COMMIT", "\"$commit\"")
        resValue("string", "app_name", managerName)

        externalNativeBuild {
            cmake {
                // The payload execve()s an absolute path under the app's
                // device-protected dir. That path is built from the package
                // name, so the real applicationId has to reach the native
                // sources or every rename silently breaks the chain.
                arguments += "-DDF_MANAGER_PACKAGE=${managerPackageName}"
                arguments += "-DANDROID_STL=none"
                cFlags += baseCFlags + "-std=c2x"
                cppFlags += baseCppFlags + "-std=c++2b"
            }
        }

        ndk {
            // The DirtyFrag payload is arm64 only: exp.c drives the kernel
            // through arm64 syscall numbers and libcxx.S is arm64 assembly.
            // Building the other three ABIs would fail at the native step, so
            // the APK ships arm64-v8a alone.
            abiFilters += listOf("arm64-v8a")
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = androidSourceCompatibility
        targetCompatibility = androidTargetCompatibility
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) {
        it.packaging.resources.excludes.addAll(listOf(
            "META-INF/**",
            "kotlin/**",
            "**.bin",
            // Strip protobuf source files bundled by the protobuf runtime jar
            "google/**",
            "src/**",
        ))
    }
}

base {
    archivesName.set(
        "${managerName.replace(" ", "_")}_${managerVersionName}_${managerVersionCode}"
    )
}

dependencies {
    // java.time and java.nio.file are used throughout the manager but only exist
    // from Android 8.0; desugaring keeps them available on Android 7.
    coreLibraryDesugaring(libs.desugar.jdk.libs.nio)

    // Stable bridge shared with the optional assistant AAR.
    implementation(project(":ai-api"))
    implementation(libs.androidx.exifinterface)

    // The assistant itself is optional: a drop-in app/libs/ai.aar wins,
    // otherwise the :ai module is used when it is part of the build. Without
    // either, the host compiles and AiFeatureBridge hides every AI entry.
    val aiAar = file("libs/ai.aar")
    val aiProject = findProject(":ai")
    if (aiAar.isFile) {
        implementation(files(aiAar))
    } else if (aiProject != null) {
        implementation(project(":ai"))
    }

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.splashscreen)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material.icons.core)
    implementation(files("libs/material-icons-custom.jar"))
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.documentfile)

    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigationevent.compose)

    implementation(libs.com.github.topjohnwu.libsu.core)
    implementation(libs.com.github.topjohnwu.libsu.service)
    implementation(libs.com.github.topjohnwu.libsu.io)

    implementation(libs.dev.rikka.rikkax.parcelablelist)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.commonmark)
    implementation(libs.commonmark.ext.gfm.tables)
    implementation(libs.commonmark.ext.gfm.strikethrough)
    implementation(libs.commonmark.ext.autolink)
    implementation(libs.commonmark.ext.task.list.items)

    implementation(libs.androidx.webkit)

    implementation(libs.lsposed.cxx)

    implementation(libs.hiddenapibypass)

    implementation(libs.miuix.ui)
    implementation(libs.miuix.icons)
    implementation(libs.miuix.nav)
    implementation(libs.miuix.preference)
    implementation(libs.miuix.blur)

    implementation(libs.reorderable)

    implementation(platform(libs.okhttp.bom))
    implementation(libs.okhttp)

    implementation(libs.material.kolor)

    implementation(libs.appiconloader)

    implementation(libs.commons.compress)
    implementation(libs.xz)
    implementation(libs.protobuf.kotlin.lite)
    implementation(libs.coil.compose)

    testImplementation(libs.junit)
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
        )
    }
}

