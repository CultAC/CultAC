import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

plugins { java; cult.`format-conventions`; id("com.gradleup.shadow") }
repositories {
    if (providers.gradleProperty("mavenLocalOverride").getOrElse("false").toBoolean()) mavenLocal()
    maven("https://maven.grim.ac/public/releases")
    maven("https://maven.grim.ac/public/snapshots")
    maven("https://repo.grim.ac/snapshots")
    maven("https://nexus.scarsz.me/content/repositories/releases")
    maven("https://maven.fabricmc.net/") { content { includeGroupByRegex("net\\.fabricmc.*") } }
    mavenCentral()
}
java.toolchain.languageVersion.set(JavaLanguageVersion.of(25))
tasks.withType<JavaCompile>().configureEach { options.release.set(21) }
dependencies {
    compileOnly(vanillaServerClasspath(providers.gradleProperty("vanillaHostVersion").get()))
    compileOnly("net.fabricmc:fabric-loader:${providers.gradleProperty("fabricLoaderVersion").get()}") { isTransitive = false }
    compileOnly("net.fabricmc.fabric-api:fabric-api:${providers.gradleProperty("fabricApiVersion").get()}") { isTransitive = true }
    implementation(project(":reload-host"))
    implementation(libs.cult.internal.shims)
    // Fabric servers ship no Adventure; the engine links against the bootstrap's relocated copy.
    implementation(libs.adventure.text.minimessage)
    implementation("net.kyori:adventure-text-serializer-gson:4.23.0")
    implementation("net.kyori:adventure-text-serializer-legacy:4.23.0")
    implementation("net.kyori:adventure-text-serializer-plain:4.23.0")
    compileOnly(libs.netty)
}
evaluationDependsOn(":fabric-platform")
val engine = project(":fabric-platform").tasks.named<ShadowJar>("shadowJar")
tasks.processResources {
    val version = rootProject.version.toString()
    val loaderVersion = providers.gradleProperty("cultLoaderVersion").get()
    inputs.property("version", version)
    inputs.property("loaderVersion", loaderVersion)
    inputs.property("modVersion", version.replace('_', '-'))
    // Fabric's loader parses versions as SemVer, where a branch name's underscore is invalid.
    filesMatching("fabric.mod.json") { expand("version" to version.replace('_', '-')) }
    filesMatching("cult-host.json") { expand("version" to version, "loaderVersion" to loaderVersion) }
}
tasks.shadowJar {
    dependsOn(engine)
    from(engine.flatMap { it.archiveFile }) { into("cult-runtime"); rename { "default.jar" } }
    archiveFileName.set("CultAC-fabric.jar")
    // The game ships these; the server's class loader serves one copy to every mod.
    dependencies {
        exclude(dependency("com.google.guava:guava:.*"))
        exclude(dependency("com.google.guava:failureaccess:.*"))
        exclude(dependency("com.google.code.gson:gson:.*"))
        exclude(dependency("org.slf4j:slf4j-api:.*"))
        exclude(dependency("it.unimi.dsi:fastutil:.*"))
        exclude(dependency("org.joml:joml:.*"))
        exclude(dependency("io.netty:.*:.*"))
    }
    relocate("net.kyori", "ac.cult.reload.libs.kyori")
    relocate("org.yaml.snakeyaml", "ac.cult.reload.libs.snakeyaml")
    // Mods share one class loader, and some probe org.bukkit.entity.Player to detect Bukkit.
    relocate("org.bukkit.entity.Player", "ac.cult.loader.fabric.shim.bukkit.Player")
    mergeServiceFiles()
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    exclude("META-INF/services/javax.annotation.processing.Processor")
    bundleLicenseTexts()
}
tasks.assemble { dependsOn(tasks.shadowJar) }
