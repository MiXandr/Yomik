import mihon.gradle.Config
import mihon.gradle.getBuildTime
import mihon.gradle.getLatestCommitCount
import mihon.gradle.getLatestCommitSha
import java.io.FileInputStream
import java.util.Properties
import kotlin.io.encoding.Base64

plugins {
    alias(mihonx.plugins.android.application)
    alias(mihonx.plugins.compose)
    alias(mihonx.plugins.spotless)

    alias(libs.plugins.aboutLibraries)
    alias(libs.plugins.androidx.baselineProfile)
    alias(libs.plugins.kotlin.serialization)
}

val keystorePropertiesFile = rootProject.file("keystore.properties")

/** Resolved release keystore values, or `null` when release signing is not configured. */
data class ReleaseKeystore(
    val storeFile: java.io.File,
    val storePassword: String?,
    val keyAlias: String?,
    val keyPassword: String?,
)

/**
 * Fails the build when a release variant would be produced without a real signing key.
 *
 * Registered lazily so `assembleDebug` keeps working on a machine with no release key at all: only
 * a task that actually builds a release variant fails, and it fails with a clear message instead of
 * silently shipping a debug-signed release.
 */
fun org.gradle.api.Project.requireReleaseSigning(storeFile: java.io.File?) {
    if (storeFile != null) return
    // `validateSigning<Variant>` 在打包前就会因 "Keystore file not set" 中止，且信息很含糊。
    // 这里提前拦一道，给出可执行的修复指引。
    tasks.configureEach {
        if (name.contains("Release") && name.startsWith("validateSigning")) {
            doFirst {
                throw GradleException(
                    "Release signing is not configured. Use the EXISTING Yomik release keystore " +
                        "(never generate a new one; its certificate is what existing installs trust).\n" +
                        "Either provide environment variables:\n" +
                        "  ANDROID_RELEASE_KEYSTORE_BASE64, ANDROID_RELEASE_STORE_PASSWORD, " +
                        "ANDROID_RELEASE_KEY_ALIAS, ANDROID_RELEASE_KEY_PASSWORD\n" +
                        "or create `keystore.properties` in the repository root (gitignored) with " +
                        "storeFile/storePassword/keyAlias/keyPassword.\n" +
                        "Refusing to ship a release signed with the debug key.",
                )
            }
        }
    }
    tasks.configureEach {
        if (name.contains("Release") && (name.startsWith("assemble") || name.startsWith("bundle"))) {
            doFirst {
                throw GradleException(
                    "Release signing is not configured. Use the existing Yomik release keystore " +
                        "through the ANDROID_RELEASE_* environment variables or a gitignored " +
                        "`keystore.properties`; or build the debug variant. Refusing to ship a " +
                        "release signed with the debug key.",
                )
            }
        }
    }
}

/**
 * Reads the release keystore configuration, or `null` when it is not configured.
 *
 * 取值优先级（高 → 低）：
 * 1. CI/本机环境变量：`ANDROID_RELEASE_KEYSTORE_BASE64`（base64 的 yomik.jks）+
 *    `ANDROID_RELEASE_STORE_PASSWORD` / `ANDROID_RELEASE_KEY_ALIAS` /
 *    `ANDROID_RELEASE_KEY_PASSWORD`；或者 `ANDROID_RELEASE_KEYSTORE_PATH`
 *    指向磁盘上已有的 yomik.jks；
 * 2. `keystore.properties`（仓库根目录，已 gitignore）。
 *
 * 两种方式都**不会**把口令写进仓库：本文件里没有任何字面量密钥或口令。
 * base64 只解码到临时目录里的一次性文件，口令只存在于进程环境中。
 */
fun readReleaseKeystore(): ReleaseKeystore? {
    val envStorePassword = System.getenv("ANDROID_RELEASE_STORE_PASSWORD")?.takeIf { it.isNotEmpty() }
    val envStoreBase64 = System.getenv("ANDROID_RELEASE_KEYSTORE_BASE64")?.takeIf { it.isNotBlank() }
    val envStorePath = System.getenv("ANDROID_RELEASE_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
    if ((envStoreBase64 != null || envStorePath != null) && envStorePassword != null) {
        val file = if (envStoreBase64 != null) {
            val decoded = Base64.decode(envStoreBase64)
            val tempDir = System.getenv("RUNNER_TEMP")?.takeIf { it.isNotBlank() }
                ?.let { rootProject.file(it) }
                ?: layout.buildDirectory.dir("release-keystore").get().asFile.apply { mkdirs() }
            tempDir.resolve("yomik-release.jks").apply { writeBytes(decoded) }
        } else {
            rootProject.file(envStorePath!!)
        }
        if (!file.exists()) return null
        return ReleaseKeystore(
            storeFile = file,
            storePassword = envStorePassword,
            keyAlias = System.getenv("ANDROID_RELEASE_KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: "yomik",
            keyPassword = System.getenv("ANDROID_RELEASE_KEY_PASSWORD")?.takeIf { it.isNotEmpty() }
                ?: envStorePassword,
        )
    }

    if (!keystorePropertiesFile.exists()) return null
    val props = Properties().apply {
        FileInputStream(keystorePropertiesFile).use { load(it) }
    }
    val storePath = props.getProperty("storeFile") ?: return null
    return ReleaseKeystore(
        storeFile = rootProject.file(storePath),
        storePassword = props.getProperty("storePassword"),
        keyAlias = props.getProperty("keyAlias"),
        keyPassword = props.getProperty("keyPassword"),
    )
}

android {
    namespace = "eu.kanade.tachiyomi"

    defaultConfig {
        // Yomik 1.0.0 is a **new, independent application**. It deliberately does not
        // reuse the upstream package id: it installs side by side with any older build,
        // keeps its own private database/preferences and its own public storage folder,
        // and therefore never touches another app's data.
        applicationId = "app.yomik"

        // ============================================================
        // 版本号（**唯一需要手动维护的地方就是下面一行**）
        //
        //   0.0.6-1
        //   └── 正式版本名；末尾 "-1" 是构建号，也计入下面 versionCode 的最后两位。
        //
        // 以后**只改 `appVersionName` 这一行**即可；`versionCode` 由它自动推导。
        //
        // versionCode 推导规则：前导 x.y.z 与可选的 "-构建号" 压成一个整数，
        //   code = major * 1_000_000 + minor * 10_000 + patch * 100 + build
        //   0.0.1      →  100       0.0.2       →  200
        //   0.0.6-1    →  601       0.1.0       →  10_000
        // 没有 "-构建号" 时 build 为 0；带后缀时 build 作为最后两位，故
        // 0.0.4-1（401）严格大于上一正式版 0.0.3（300）。
        // 这样升级时 versionCode 会递增，不会回退。
        //
        // 注意：从 1.0.0 (1_000_000) 下调到 0.0.1 (100) 的那一轮，versionCode 会变小。
        // 这**不影响**覆盖安装（同签名同包名即可覆盖，Android 只拒绝 versionCode
        // 更低的**降级安装**，那是 `adb install -d` 的场景，与覆盖安装无关）。
        // 本次 0.0.5 → 0.0.6-1 正常递增（507 → 601）。
        // ============================================================
val appVersionName = "0.0.6"
        // 规则推导：0 * 1_000_000 + 0 * 10_000 + 6 * 100 + 0 = 600（0.0.6 无构建号后缀，build=0）。
        val appVersionCode = 600

        versionName = appVersionName
        versionCode = appVersionCode

        buildConfigField("String", "COMMIT_COUNT", "\"${getLatestCommitCount()}\"")
        buildConfigField("String", "COMMIT_SHA", "\"${getLatestCommitSha()}\"")
        buildConfigField("String", "BUILD_TIME", "\"${getBuildTime(useLatestCommitTime = false)}\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // ============================================================
    // 签名：Debug 与 Release 分离。
    //
    // 背景：调整前 debug/release 读的是**同一个** keystore，而它实质上是 Android SDK
    // 的标准 debug 证书，不能用作正式发布签名。
    //
    //   debug   -> Android 插件默认 debug 签名（日常开发/模拟器），任何环境变量都不改动它
    //   release -> 只认正式 keystore：yomik.jks / alias yomik
    //
    // 密码只来自 keystore.properties（gitignore）或 CI 环境变量，本文件无任何字面量密钥。
    // ============================================================
    signingConfigs {
        // An explicit, separate release config. CI and local builds both resolve the existing
        // Yomik release keystore through `readReleaseKeystore()`.
        create("release") {
            val configured = readReleaseKeystore()
            if (configured != null && configured.storeFile.exists()) {
                storeFile = configured.storeFile
                storePassword = configured.storePassword
                keyAlias = configured.keyAlias
                keyPassword = configured.keyPassword
            }
            // When neither source exists the config stays empty; the release variant is then left
            // unsigned only if the build does not require it. See `requireReleaseSigning` below.
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        val debug = getByName("debug") {
            applicationIdSuffix = ".dev"
            isPseudoLocalesEnabled = true
        }
        val release = getByName("release") {
            // Yomik ships as a normal release build with no applicationIdSuffix, so the
            // installed package id is exactly `app.yomik`.
            //
            // Release is the only variant handed out: a debug build (debuggable + no R8) is
            // measurably slower (measured on a Redmi K60 / 120Hz: first-2s scroll jank 16.67%
            // and p99 250ms in debug vs 0.96% and p99 17ms in release for the same code).
            isMinifyEnabled = true
            isShrinkResources = true

            // P0-6: never fall back to the debug certificate for a release build.
            requireReleaseSigning(signingConfigs.getByName("release").storeFile)
            signingConfig = signingConfigs.getByName("release")

            isProfileable = true

            proguardFiles("proguard-android-optimize.txt", "proguard-rules.pro")

            buildConfigField("String", "BUILD_TIME", "\"${getBuildTime(useLatestCommitTime = true)}\"")
        }

        val commonMatchingFallbacks = listOf(release.name)

        create("foss") {
            initWith(release)

            applicationIdSuffix = ".foss"
            // Same code and signing certificate as release, but Android treats the different
            // applicationId as a separate app. Keep the variant visible in About/App info.
            versionNameSuffix = "-foss"

            matchingFallbacks.addAll(commonMatchingFallbacks)
        }
        create("preview") {
            initWith(release)

            applicationIdSuffix = ".debug"

            matchingFallbacks.addAll(commonMatchingFallbacks)

            buildConfigField("String", "BUILD_TIME", "\"${getBuildTime(useLatestCommitTime = false)}\"")
        }
        create("benchmark") {
            initWith(release)

            applicationIdSuffix = ".benchmark"

            matchingFallbacks.addAll(commonMatchingFallbacks)
        }
    }

    sourceSets {
        // 第三方法律声明集中放在仓库根 meta/，但 OpenCC 的许可证/声明仍须随 APK 打包到
        // opencc/ 原有路径（运行时字典仍在 src/main/resources/opencc）。
        getByName("main").resources.srcDir(rootProject.file("meta/apk-resources"))
        getByName("preview").res.directories.add("src/debug/res")
        getByName("benchmark").res.directories.add("src/debug/res")
    }

    splits {
        abi {
            isEnable = true
            isUniversalApk = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
        }
    }

    packaging {
        jniLibs {
            keepDebugSymbols += listOf(
                "libandroidx.graphics.path",
                "libarchive-jni",
                "libconscrypt_jni",
                "libimagedecoder",
                "libsqlite3x",
            )
                .map { "**/$it.so" }
        }
        resources {
            excludes += setOf(
                "kotlin-tooling-metadata.json",
                "LICENSE.txt",
                "META-INF/**/*.properties",
                "META-INF/**/LICENSE.txt",
                "META-INF/*.properties",
                "META-INF/*.version",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/NOTICE",
                "META-INF/README.md",
            )
        }
    }

    dependenciesInfo {
        includeInApk = Config.includeDependencyInfo
        includeInBundle = Config.includeDependencyInfo
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
        aidl = true
    }

    lint {
        // P0-6: release lint must actually gate the build. `checkReleaseBuilds` is on so release
        // variants are analysed, and `abortOnError` is on so a new fatal issue cannot ship silently.
        // Baseline is used to accept the issues that pre-date this change instead of disabling the
        // check wholesale.
        abortOnError = true
        checkReleaseBuilds = true
        baseline = file("lint-baseline.xml")
        // Fatal-only by default; raise per issue when the baseline is burned down.
        warningsAsErrors = false
    }
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.animation.ExperimentalAnimationApi",
            "-opt-in=androidx.compose.animation.graphics.ExperimentalAnimationGraphicsApi",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
            "-opt-in=androidx.compose.ui.ExperimentalComposeUiApi",
            "-opt-in=coil3.annotation.ExperimentalCoilApi",
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            "-opt-in=kotlinx.coroutines.FlowPreview",
            "-opt-in=kotlinx.coroutines.InternalCoroutinesApi",
            "-opt-in=kotlinx.serialization.ExperimentalSerializationApi",
        )
    }
}

baselineProfile {
    baselineProfileOutputDir = "baselineProfiles"
    mergeIntoMain = true
}

dependencies {
    baselineProfile(projects.baselineProfile)

    implementation(projects.i18n)
    implementation(projects.core.archive)
    implementation(projects.core.common)
    implementation(projects.core.viewmodel)
    implementation(projects.coreMetadata)
    implementation(projects.sourceApi)
    implementation(projects.sourceLocal)
    implementation(projects.data)
    implementation(projects.domain)
    implementation(projects.presentationCore)
    implementation(projects.presentationWidget)

    // Compose
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.materialIcons)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.animationGraphics)
    debugImplementation(libs.androidx.compose.uiTooling)
    implementation(libs.androidx.compose.uiToolingPreview)
    implementation(libs.androidx.compose.uiUtil)

    implementation(libs.androidx.interpolator)

    implementation(libs.androidx.paging.runtime)
    implementation(libs.androidx.paging.compose)

    implementation(libs.androidx.sqlite.bundled)

    // P2-31 实测结论：**kotlin-reflect 不能删**。
    //
    // 静态检查看起来它完全没用（全仓 0 处 `import kotlin.reflect` / `typeOf(` /
    // `memberProperties`；唯一的 `KClass` 来自 SQLDelight 生成代码与
    // `::class.qualifiedName`，由 stdlib 提供）。但真的删掉后
    // `:app:minifyReleaseWithR8` 直接失败：
    //
    //   ERROR: R8: Attribute InnerClasses requires EnclosingMethod attribute.
    //   Check -keepattributes directive.
    //
    // 根因是 `proguard-rules.pro` 的 `-keepattributes *Annotation*, InnerClasses`
    // （kotlinx.serialization 需要）与 kotlin-reflect 提供的 EnclosingMethod 元数据
    // 之间的耦合：没有 kotlin-reflect 时 R8 找不到 EnclosingMethod，而 InnerClasses
    // 被强制保留，于是硬报错。已实测：单独恢复本依赖 → BUILD SUCCESSFUL。
    //
    // 所以这里保留依赖，只把"它为什么在"写清楚。要真正去掉它，必须同时改
    // keepattributes 规则并全量回归序列化——超出本批范围，**未做**。
    implementation(libs.kotlin.reflect)

    implementation(libs.bundles.kotlinx.coroutines)

    implementation(libs.sqldelight.async)

    implementation(libs.kotlinx.datetime)

    // AndroidX libraries
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.appCompat)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.constraintLayout)
    implementation(libs.androidx.core)
    implementation(libs.androidx.coreSplashScreen)
    implementation(libs.androidx.recyclerView)
    implementation(libs.androidx.viewPager)
    implementation(libs.androidx.profileInstaller)

    implementation(libs.bundles.androidx.lifecycle)

    // Job scheduling
    implementation(libs.androidx.work)

    // RxJava
    implementation(libs.rxJava)

    // Networking
    implementation(libs.bundles.okhttp)
    implementation(libs.okio)
    implementation(libs.conscrypt) // TLS 1.3 support for Android < 10

    // Data serialization (JSON, protobuf, xml)
    implementation(libs.bundles.serialization)

    // HTML parser
    implementation(libs.jsoup)

    // Disk
    implementation(libs.diskLruCache)
    implementation(libs.unifile)

    // Preferences
    implementation(libs.androidx.preference)

    // Dependency injection
    implementation(libs.injekt)

    // Image loading
    implementation(libs.bundles.coil)
    implementation(libs.subsamplingScaleImageView) {
        exclude(module = "image-decoder")
    }
    implementation(libs.image.decoder)

    // UI libraries
    implementation(libs.material)
    implementation(libs.photoView)
    implementation(libs.directionalViewPager) {
        exclude(group = "androidx.viewpager", module = "viewpager")
    }
    // P2-28: 开源许可证页需要它（LicensesScreen 直接构造 Libs 并渲染清单）
    implementation(libs.aboutLibraries.compose)
    implementation(libs.bundles.voyager)
    implementation(libs.composeMaterialMotion)
    implementation(libs.swipe)
    implementation(libs.composeWebview)
    implementation(libs.composeGrid)
    implementation(libs.reorderable)
    implementation(libs.bundles.markdown)
    implementation(libs.materialKolor)

    // Logging
    implementation(libs.logcat)

    // String similarity
    implementation(libs.stringSimilarity)

    // Pinyin (body annotation, lookup bubble and search) uses our own engine backed by
    // Unicode Unihan (Unicode License v3) + MIT phrase-pinyin-data/pinyin.txt + OpenCC
    // rather than the former GPL-licensed JPinyin / pinyin4j artifacts.

    // Tests
    testImplementation(libs.bundles.test)
    testRuntimeOnly(libs.junit.platform.launcher)

    // For detecting memory leaks; see https://square.github.io/leakcanary/
    // debugImplementation(libs.leakCanary.android)
    implementation(libs.leakCanary.plumber)

    testImplementation(libs.kotlinx.coroutines.test)

    // 仪器化测试（真机/模拟器上验证远程漫画会话恢复）：仅 debug 变体构建，
    // 不影响发布 APK。
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}

// 变体名集合：配置阶段由 onVariants 填充（如 "Debug" 或 "StandardDebug"）。
// 用于精确识别“真正产出 APK/AAB 的任务”（assemble<Variant> / bundle<Variant>），
// 排除 assembleDebugUnitTest / bundleDebugClassesToRuntimeJar 等中间打包任务。
val builtVariantNames = mutableSetOf<String>()

androidComponents {
    // ============================================================
    // 桌面长按快捷方式（App Shortcuts）已改为**动态注册**。
    //
    // 原实现：这里用 `ReplaceShortcutsPlaceholderTask` 把 `src/main/shortcuts.xml` 里的
    // `${applicationId}` 替换后生成 `res/xml/shortcuts.xml`，交给 Launcher 读取（静态快捷方式）。
    //
    // 为什么废弃：静态 `shortcuts.xml` 的 `<intent>` **无法携带 flags**，而本轮三个入口
    // （继续阅读 / 漫画书架 / 小说书架）都必须带 `FLAG_ACTIVITY_CLEAR_TOP`。否则会出现实测缺陷：
    // 应用已在后台且 `ReaderActivity` 位于 `MainActivity` 之上时，Launcher 用
    // `NEW_TASK|RESET_TASK_IF_NEEDED` 拉起新 `MainActivity`，而它在 `onCreate` 里因
    // `!isTaskRoot` 立刻 `finish()`，`onNewIntent` 永远不会执行 → 快捷方式完全没反应。
    //
    // 现在改为 `AppShortcuts.register(this)`（在 `MainActivity.onCreate` 里幂等调用），
    // 用 `ShortcutManagerCompat.setDynamicShortcuts()` 注册，intent 可直接 `addFlags(CLEAR_TOP)`。
    // 因此 `src/main/shortcuts.xml` 已删除，生成任务也一并移除（否则它引用的文件不存在）。
    // ============================================================
    onVariants(selector().withFlavor("default" to "standard")) {
        // Only excluding in standard flavor because this breaks
        // Layout Inspector's Compose tree
        it.packaging.resources.excludes.add("META-INF/*.version")
    }
}
