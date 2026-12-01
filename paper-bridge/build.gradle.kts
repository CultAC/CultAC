plugins {
    `java-library`
    cult.`format-conventions`
    id("io.papermc.paperweight.userdev")
}

repositories {
    maven("https://repo.papermc.io/repository/maven-public/")
    mavenCentral()
}

java.toolchain.languageVersion.set(JavaLanguageVersion.of(25))
tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
}

// Compile against Paper's Java 25 API while emitting Java 21 bytecode.
configurations.configureEach {
    attributes.attribute(
        org.gradle.api.attributes.java.TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE,
        25
    )
}

// The backend end of the companion bridge on Paper, shared by the companion plugin and the CultAC Paper runtime (which
// serves it to a CultAC Geyser extension in front of the server).
dependencies {
    paperweight.paperDevBundle(providers.gradleProperty("paperDevBundleVersion").get())
    api(project(":companion-core"))
}
