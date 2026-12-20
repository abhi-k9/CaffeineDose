import javax.inject.Inject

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

/**
 * Minimum versions for transitive build tools. Gradle selects a newer version when requested.
 * Remove a constraint when both the Android plugin and the separate lint classpath have caught up.
 */
val patchedBuildDependencies = listOf(
    "org.bouncycastle:bcprov-jdk18on:1.87",
    "org.bouncycastle:bcpkix-jdk18on:1.87",
    "org.jdom:jdom2:2.0.6.1",
    "org.apache.httpcomponents:httpclient:4.5.14",
    "org.apache.commons:commons-lang3:3.22.0",
    "org.bitbucket.b_c:jose4j:0.9.7",
    "com.google.guava:guava:33.8.0-jre",
)

/** Constrains the dependencies of the module it applies to, and so the whole graph, to [constraints]. */
abstract class ConstrainDependencies @Inject constructor(private val constraints: List<String>) : ComponentMetadataRule {
    override fun execute(context: ComponentMetadataContext) = context.details.allVariants {
        withDependencyConstraints { constraints.forEach { add(it) } }
    }
}

// The Android Gradle Plugin, on the build script classpath.
gradle.rootProject {
    buildscript.dependencies.constraints { patchedBuildDependencies.forEach { add("classpath", it) } }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    // Lint, which the Android Gradle Plugin resolves on its own, out of reach of plain dependency constraints.
    components {
        withModule<ConstrainDependencies>("com.android.tools.lint:lint-gradle") { params(patchedBuildDependencies) }
    }
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "CaffeineDose"
include(":app", ":core")
