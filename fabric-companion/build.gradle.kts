plugins { java; cult.`format-conventions`; id("com.gradleup.shadow") }
repositories {
    maven("https://maven.fabricmc.net/") { content { includeGroupByRegex("net\\.fabricmc.*") } }
    mavenCentral()
}
java.toolchain.languageVersion.set(JavaLanguageVersion.of(25))
tasks.withType<JavaCompile>().configureEach { options.release.set(21) }
configurations.configureEach {
    attributes.attribute(org.gradle.api.attributes.java.TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
}
dependencies {
    compileOnly(vanillaServerClasspath(providers.gradleProperty("vanillaHostVersion").get()))
    compileOnly("net.fabricmc:fabric-loader:${providers.gradleProperty("fabricLoaderVersion").get()}") { isTransitive = false }
    compileOnly("net.fabricmc.fabric-api:fabric-api:${providers.gradleProperty("fabricApiVersion").get()}") { isTransitive = true }
    implementation(project(":vanilla-companion"))
}
tasks.processResources {
    val version = rootProject.version.toString().replace('_', '-')
    inputs.property("version", version)
    // Fabric's loader parses versions as SemVer, where a branch name's underscore is invalid.
    filesMatching("fabric.mod.json") { expand("version" to version) }
}
tasks.shadowJar {
    archiveFileName.set("CultAC-companion-fabric.jar")
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    bundleLicenseTexts()
}
tasks.assemble { dependsOn(tasks.shadowJar) }
