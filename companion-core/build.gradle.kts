plugins {
    `java-library`
    cult.`format-conventions`
}

repositories { mavenCentral() }

java.toolchain.languageVersion.set(JavaLanguageVersion.of(25))
tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
}

// The backend end of the companion bridge, shared by the Paper companion and the vanilla-server (Fabric, Sponge) one.
dependencies {
    api(project(":bridge-protocol"))
    compileOnly("io.netty:netty-buffer:4.2.18.Final")
    compileOnly("org.jetbrains:annotations:26.0.2")
}

for (variant in listOf("apiElements", "runtimeElements")) {
    configurations.named(variant) {
        attributes.attribute(org.gradle.api.attributes.java.TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 21)
    }
}
