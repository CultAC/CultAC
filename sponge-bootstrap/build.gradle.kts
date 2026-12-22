import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

plugins { java; cult.`format-conventions`; id("com.gradleup.shadow") }
repositories {
    if (providers.gradleProperty("mavenLocalOverride").getOrElse("false").toBoolean()) mavenLocal()
    maven("https://maven.grim.ac/public/releases")
    maven("https://maven.grim.ac/public/snapshots")
    maven("https://repo.grim.ac/snapshots")
    maven("https://nexus.scarsz.me/content/repositories/releases")
    maven("https://repo.spongepowered.org/repository/maven-public/") { content { includeGroupByRegex("org\\.spongepowered.*") } }
    mavenCentral()
}
java.toolchain.languageVersion.set(JavaLanguageVersion.of(25))
tasks.withType<JavaCompile>().configureEach { options.release.set(21) }
configurations.configureEach {
    attributes.attribute(org.gradle.api.attributes.java.TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
}
dependencies {
    compileOnly(vanillaServerClasspath(providers.gradleProperty("vanillaHostVersion").get()))
    compileOnly("org.spongepowered:spongeapi:${providers.gradleProperty("spongeApiVersion").get()}")
    implementation(project(":reload-host"))
    implementation(libs.cult.internal.shims)
    compileOnly(libs.netty)
}
evaluationDependsOn(":sponge-platform")
val engine = project(":sponge-platform").tasks.named<ShadowJar>("shadowJar")
tasks.processResources {
    val version = rootProject.version.toString()
    val loaderVersion = providers.gradleProperty("cultLoaderVersion").get()
    inputs.property("version", version)
    inputs.property("loaderVersion", loaderVersion)
    val spongeApi = providers.gradleProperty("spongeApiRange").get()
    inputs.property("spongeApi", spongeApi)
    filesMatching("META-INF/sponge_plugins.json") { expand("version" to version, "spongeApi" to spongeApi) }
    filesMatching("cult-host.json") { expand("version" to version, "loaderVersion" to loaderVersion) }
}
tasks.shadowJar {
    dependsOn(engine)
    from(engine.flatMap { it.archiveFile }) { into("cult-runtime"); rename { "default.jar" } }
    archiveFileName.set("CultAC-sponge.jar")
    // The game and Sponge ship these, Adventure included.
    dependencies {
        exclude(dependency("com.google.guava:guava:.*"))
        exclude(dependency("com.google.guava:failureaccess:.*"))
        exclude(dependency("com.google.code.gson:gson:.*"))
        exclude(dependency("org.slf4j:slf4j-api:.*"))
        exclude(dependency("it.unimi.dsi:fastutil:.*"))
        exclude(dependency("org.joml:joml:.*"))
        exclude(dependency("io.netty:.*:.*"))
        exclude(dependency("net.kyori:.*:.*"))
    }
    relocate("org.yaml.snakeyaml", "ac.cult.reload.libs.snakeyaml")
    // Plugins share one class loader, and some probe org.bukkit.entity.Player to detect Bukkit.
    relocate("org.bukkit.entity.Player", "ac.cult.loader.sponge.shim.bukkit.Player")
    // Sponge loads plugins as modules: a package another layer already exports cannot appear here too.
    exclude("com/google/errorprone/**", "com/google/j2objc/**", "com/lmax/**", "org/jspecify/**")
    mergeServiceFiles()
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    exclude("META-INF/services/javax.annotation.processing.Processor")
    bundleLicenseTexts()
}
tasks.assemble { dependsOn(tasks.shadowJar) }
