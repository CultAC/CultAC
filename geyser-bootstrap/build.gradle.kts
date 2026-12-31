import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

plugins { java; cult.`format-conventions`; id("com.gradleup.shadow") }
repositories {
    if (providers.gradleProperty("mavenLocalOverride").getOrElse("false").toBoolean()) mavenLocal()
    maven("https://maven.grim.ac/public/releases")
    maven("https://maven.grim.ac/public/snapshots")
    maven("https://repo.grim.ac/snapshots")
    maven("https://nexus.scarsz.me/content/repositories/releases")
    maven("https://repo.opencollab.dev/main/")
    maven("https://repo.opencollab.dev/maven-snapshots/")
    maven("https://repo.opencollab.dev/maven-releases/")
    mavenCentral()
}
java.toolchain.languageVersion.set(JavaLanguageVersion.of(25))
tasks.withType<JavaCompile>().configureEach { options.release.set(21) }
dependencies {
    compileOnly(libs.geyser.core)
    compileOnly("org.geysermc.geyser:api:${libs.versions.geyser.core.get()}") { isTransitive = false }
    compileOnly(libs.geyser.base.api) { isTransitive = false }
    compileOnly("org.geysermc.event:events:1.1-SNAPSHOT") { isTransitive = false }
    compileOnly("org.checkerframework:checker-qual:3.49.5")
    compileOnly("io.netty:netty-transport:4.2.16.Final")
    compileOnly("io.netty:netty-codec-base:4.2.16.Final")
    // Fabric Loader provides ASM on Geyser-Fabric, the only host whose relocations the runtime is rewritten for.
    compileOnly("org.ow2.asm:asm-commons:9.8")
    implementation(project(":reload-host"))
    implementation(libs.cult.internal.shims)
    // Geyser ships its own Adventure generation; the engine links against the bootstrap's relocated copy.
    implementation(libs.adventure.text.minimessage)
    implementation("net.kyori:adventure-text-serializer-gson:4.23.0")
    implementation("net.kyori:adventure-text-serializer-legacy:4.23.0")
    implementation("net.kyori:adventure-text-serializer-plain:4.23.0")
    testImplementation("io.netty:netty-transport:4.2.16.Final")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}
tasks.test { useJUnitPlatform() }
evaluationDependsOn(":geyser-platform")
val engine = project(":geyser-platform").tasks.named<ShadowJar>("shadowJar")
tasks.processResources {
    val version = rootProject.version.toString()
    val loaderVersion = providers.gradleProperty("cultLoaderVersion").get()
    inputs.property("version", version)
    inputs.property("loaderVersion", loaderVersion)
    filesMatching(listOf("extension.yml", "cult-host.json")) {
        expand("version" to version, "loaderVersion" to loaderVersion)
    }
}
tasks.shadowJar {
    dependsOn(engine)
    from(engine.flatMap { it.archiveFile }) { into("cult-runtime"); rename { "default.jar" } }
    archiveFileName.set("CultAC-geyser-extension.jar")
    // Geyser ships these and its extension class loader asks Geyser first.
    dependencies {
        exclude(dependency("com.google.guava:guava:.*"))
        exclude(dependency("com.google.guava:failureaccess:.*"))
        exclude(dependency("com.google.code.gson:gson:.*"))
        exclude(dependency("org.slf4j:slf4j-api:.*"))
        exclude(dependency("org.yaml:snakeyaml:.*"))
        exclude(dependency("io.netty:.*:.*"))
    }
    relocate("net.kyori", "ac.cult.reload.libs.kyori")
    relocate("org.bukkit.entity.Player", "ac.cult.loader.geyser.shim.bukkit.Player")
    mergeServiceFiles()
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    exclude("META-INF/services/javax.annotation.processing.Processor")
    bundleLicenseTexts()
}
tasks.assemble { dependsOn(tasks.shadowJar) }

// Run with -PgeyserLinkageJars=<jars> to check this module against another Geyser build.
checkGeyserLinkage()
