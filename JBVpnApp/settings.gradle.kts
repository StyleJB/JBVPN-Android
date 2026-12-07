pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Локальные ядра (напр. libopenvpn3.aar), если будут добавлены в app/libs
        flatDir { dirs(File(rootDir, "app/libs")) }
    }
}

rootProject.name = "JBVpnApp"
include(":app")
