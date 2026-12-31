plugins {
    id("com.diffplug.spotless")
}

// Spotless configuration shared by every module. Only sources owned by the module
// are formatted; Spotless rejects targets outside the project directory, such as
// shared validation fixtures that other projects add as source directories.
spotless {
    java {
        target("src/**/*.java")
        // yes... it is THAT palantir
        palantirJavaFormat("2.101.0")
    }

    kotlinGradle {
        endWithNewline()
        indentWithSpaces(4)
        trimTrailingWhitespace()
    }
}

// Spotless closes the formatter classloaders it caches from every project's `clean`, so with parallel
// execution a slow `clean` in one project breaks a formatting task already running in another
// (NoClassDefFoundError on some Guava class). Format only after every `clean` in the build has finished.
val cleanTasks = rootProject.allprojects.map { it.tasks.matching { task -> task.name == "clean" } }

tasks.withType<com.diffplug.gradle.spotless.SpotlessTask>().configureEach { mustRunAfter(cleanTasks) }

pluginManager.withPlugin("base") {
    // Ensure spotlessApply runs before build
    tasks.named("build") { dependsOn(tasks.named("spotlessApply")) }
}
