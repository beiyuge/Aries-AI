import java.util.Properties

// 顶层构建文件：声明所有子项目/模块共用的 Gradle 插件，但不在根项目中应用。
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
}

// The Actions cache stores Gradle modules, not Robolectric's private downloads.
// Resolve only the SDKs exercised by each module. Local runs retain their existing Maven cache.
val cacheTestSdks = providers.gradleProperty("aries.cacheTestSdks")
    .orElse(providers.environmentVariable("GITHUB_ACTIONS")).orNull.toBoolean()
val testSdkVersions = mapOf( // Robolectric 4.16.1, instrumented Android API 30, 31, 34 and 35.
    30 to "11-robolectric-6757853-i7",
    31 to "12-robolectric-7732740-i7",
    34 to "14-robolectric-10818077-i7",
    35 to "15-robolectric-13954326-i7",
)

// 统一 lint 门禁策略：存量告警固化到各模块 lint-baseline.xml，
// 之后新增的任何 warning 按 error 处理，避免 676 条历史告警稀释新问题。
subprojects {
    val testApis = when (path) {
        ":app" -> listOf(30, 34, 35)
        ":core:designsystem" -> listOf(30, 31, 34)
        else -> emptyList()
    }
    if (cacheTestSdks && testApis.isNotEmpty()) {
        // Isolate versions so Gradle cannot collapse different SDKs into the newest one.
        val images = testApis.associate { api ->
            val id = "org.robolectric:android-all-instrumented:${testSdkVersions.getValue(api)}"
            id to configurations.detachedConfiguration(dependencies.create("$id@jar")).apply {
                isTransitive = false
            }
        }
        tasks.withType<Test>().configureEach {
            inputs.files(images.values).withPropertyName("robolectricSdks").withPathSensitivity(PathSensitivity.NAME_ONLY)
            doFirst {
                // Point Robolectric at the cached jars without copying hundreds of megabytes.
                val index = temporaryDir.resolve("robolectric-deps.properties")
                val paths = Properties()
                images.forEach { (id, image) -> paths.setProperty(id, image.singleFile.absolutePath) }
                index.outputStream().use { paths.store(it, null) }
                systemProperty("robolectric-deps.properties", index.absolutePath)
            }
        }
    }

    plugins.withId("com.android.application") {
        extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
            lint {
                baseline = file("lint-baseline.xml")
                warningsAsErrors = true
                abortOnError = true
                // 依赖版本升级提示不进 lint 门禁：由 Renovate/Dependabot 等专门流程管理，
                // 避免每次依赖升级都要重生成 baseline（可移植性差、噪声大）。
                disable += "GradleDependency"
                disable += "NewerVersionAvailable"
                disable += "AndroidGradlePluginVersion"
            }
        }
    }
    plugins.withId("com.android.library") {
        extensions.configure<com.android.build.api.dsl.LibraryExtension> {
            lint {
                baseline = file("lint-baseline.xml")
                warningsAsErrors = true
                abortOnError = true
                // 与 application 模块保持同一策略，理由见上。
                disable += "GradleDependency"
                disable += "NewerVersionAvailable"
                disable += "AndroidGradlePluginVersion"
            }
        }
    }
}
