// 插件解析仓库：仅使用 Google、Maven Central 与 Gradle 官方插件门户。
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
// 依赖解析策略：禁止子模块自行声明仓库，统一在此处集中管理。
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        exclusiveContent {
            forRepository { maven(rootDir.resolve("flutter_module/build/host/outputs/repo")) }
            filter { includeGroup("com.ai.aries.aries_ui") }
        }
        val flutterStorage = providers.environmentVariable("FLUTTER_STORAGE_BASE_URL")
            .orElse("https://storage.googleapis.com").get().trimEnd('/')
        exclusiveContent {
            forRepository { maven("$flutterStorage/download.flutter.io") }
            filter { includeGroup("io.flutter") }
        }
    }
}

// 工程模块图：app 主模块 + core 共享层 + feature 功能层。
rootProject.name = "Phone Agent"
include(":app")
include(":core:common")
include(":core:designsystem")
include(":core:prompt")
include(":core:shizuku")
include(":feature:settings")
include(":feature:updates")
