import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

plugins { cult.`base-conventions`; id("com.gradleup.shadow") }

repositories {
    if (providers.gradleProperty("mavenLocalOverride").getOrElse("false").toBoolean()) mavenLocal()
    maven("https://maven.grim.ac/public/releases")
    maven("https://maven.grim.ac/public/snapshots")
    maven("https://repo.grim.ac/snapshots")
    maven("https://nexus.scarsz.me/content/repositories/releases")
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.viaversion.com") { content { includeGroup("com.viaversion") } }
    maven("https://maven.fabricmc.net/") { content { includeGroup("net.fabricmc") } }
    mavenCentral()
}
java.toolchain.languageVersion.set(JavaLanguageVersion.of(25))
tasks.withType<JavaCompile>().configureEach { options.release.set(21) }
configurations.configureEach {
    attributes.attribute(org.gradle.api.attributes.java.TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
}
dependencies {
    compileOnly(vanillaServerClasspath(providers.gradleProperty("vanillaHostVersion").get()))
    compileOnly(project(":reload-host"))
    implementation(project(":vanilla-host"))
    compileOnly("net.fabricmc:fabric-loader:${providers.gradleProperty("fabricLoaderVersion").get()}") { isTransitive = false }
}

val runtimeDescriptor = tasks.register("runtimeDescriptor") {
    val descriptor = layout.buildDirectory.file("runtime-descriptor/cult-host.json")
    inputs.property("version", rootProject.version.toString())
    inputs.property("loader-version", providers.gradleProperty("cultLoaderVersion").get())
    outputs.file(descriptor)
    doLast {
        descriptor.get().asFile.apply { parentFile.mkdirs(); writeText("{\"version\":\"${rootProject.version}\",\"cult-loader-version\":\"${providers.gradleProperty("cultLoaderVersion").get()}\"}\n") }
    }
}
tasks.shadowJar {
    dependsOn(runtimeDescriptor)
    from(layout.buildDirectory.dir("runtime-descriptor"))
    archiveFileName.set("CultAC-fabric-runtime.jar")
    dependencies {
        exclude(dependency("ac.grim.grimac:.*:.*"))
        exclude(dependency("com.zaxxer:HikariCP:.*"))
        exclude(dependency("com.google.code.gson:gson:.*"))
        exclude(dependency("com.google.guava:guava:.*"))
        exclude(dependency("it.unimi.dsi:fastutil:.*"))
        exclude(dependency("org.joml:joml:.*"))
        exclude(dependency("org.xerial:sqlite-jdbc:.*"))
        exclude(dependency("org.mongodb:.*:.*"))
        exclude(project(":reload-api"))
        exclude(project(":reload-host"))
        exclude(project(":reload-services"))
        exclude(project(":reload-integrations"))
    }
    relocate("com.google.protobuf", "ac.cult.cultac.libs.protobuf")
    // The bootstrap carries Adventure 4 relocated: Geyser-Fabric nests Adventure 5 in the same class loader.
    relocate("net.kyori", "ac.cult.reload.libs.kyori")
    // Geyser-Fabric relocates the Bedrock protocol and RakNet the bridge reads.
    relocate("org.cloudburstmc.protocol", "org.geysermc.geyser.shaded.org.cloudburstmc.protocol")
    relocate("org.cloudburstmc.netty", "org.geysermc.geyser.shaded.org.cloudburstmc.netty")
    shadeNetworkClients()
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    exclude("META-INF/services/javax.annotation.processing.Processor")
    excludeCloudExtras()
    // RuntimeClassLoader delegates these packages to the host, so copies here never load.
    exclude("net/kyori/**/*.class", "ac/cult/reload/libs/kyori/**/*.class", "org/slf4j/**/*.class")
    mergeServiceFiles()
    manifest.attributes(mapOf(
        "Cult-Runtime-SPI" to "1",
        "Cult-Runtime-Platform" to "fabric",
        "Cult-Runtime-Java" to "21",
        "Cult-Runtime-Build" to rootProject.version.toString(),
        "Cult-Runtime-Entrypoint" to "ac.cult.cultac.platform.fabric.FabricRuntimeEntrypoint"
    ))
    doLast {
        pruneUnreferencedClasses(archiveFile.get().asFile, listOf("org/apache/commons/lang3/", SHADED_BOUNCYCASTLE))
        check(ProcessBuilder("python3", rootProject.file("scripts/verify-no-bundled-minecraft.py").path,
            archiveFile.get().asFile.path).inheritIO().start().waitFor() == 0)
        verifyCloudRuntimeJar(archiveFile.get().asFile)
    }
}
tasks.assemble { dependsOn(tasks.shadowJar) }
