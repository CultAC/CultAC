plugins {
    cult.`base-conventions`
    `java-test-fixtures`
}

repositories {
    if (providers.gradleProperty("mavenLocalOverride").getOrElse("false").toBoolean()) mavenLocal()
    maven("https://maven.grim.ac/public/releases")
    maven("https://maven.grim.ac/public/snapshots")
    maven("https://repo.grim.ac/snapshots")
    maven("https://nexus.scarsz.me/content/repositories/releases")
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.viaversion.com") { content { includeGroup("com.viaversion") } }
    mavenCentral()
}
java.toolchain.languageVersion.set(JavaLanguageVersion.of(25))
tasks.withType<JavaCompile>().configureEach { options.release.set(21) }
configurations.configureEach {
    attributes.attribute(org.gradle.api.attributes.java.TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
}
// The upstream end of the companion bridge, shared by the Velocity plugin and the Geyser extension.
dependencies {
    implementation(project(":common"))
    compileOnly(project(":reload-api"))
    compileOnly(libs.cult.internal.shims)
    testImplementation(libs.cult.internal.shims)
    compileOnly("io.netty:netty-handler:4.2.18.Final")
    // Hosts supply Adventure: Velocity its own, the Geyser extension a relocated copy.
    compileOnly("net.kyori:adventure-text-serializer-gson:4.23.0")
    compileOnly("net.kyori:adventure-text-serializer-plain:4.23.0")
    testImplementation("net.kyori:adventure-text-serializer-gson:4.23.0")
    testImplementation("net.kyori:adventure-text-serializer-plain:4.23.0")
    testFixturesImplementation(project(":common"))
    testImplementation(project(":common"))
    testImplementation(project(":reload-api"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testImplementation("org.mockito:mockito-core:5.22.0")
    testImplementation("io.netty:netty-handler:4.2.18.Final")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
    // The engine classes the tests mock link against a host's Adventure and ViaVersion; Velocity's API supplies the first.
    testRuntimeOnly("com.velocitypowered:velocity-api:3.4.0")
    testRuntimeOnly(libs.viaversion)
}
tasks.test { useJUnitPlatform() }
for (variant in listOf("apiElements", "runtimeElements")) {
    configurations.named(variant) {
        attributes.attribute(org.gradle.api.attributes.java.TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 21)
    }
}
