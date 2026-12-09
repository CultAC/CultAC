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
    maven("https://repo.opencollab.dev/main/")
    maven("https://repo.opencollab.dev/maven-snapshots/")
    maven("https://repo.opencollab.dev/maven-releases/")
    mavenCentral()
}
java.toolchain.languageVersion.set(JavaLanguageVersion.of(25))
tasks.withType<JavaCompile>().configureEach { options.release.set(21) }
configurations.configureEach {
    attributes.attribute(org.gradle.api.attributes.java.TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
}
dependencies {
    compileOnly(project(":reload-host"))
    implementation(project(":common"))
    implementation(project(":protocol-netty"))
    implementation(project(":proxy-bridge"))
    // The bundled cloud command framework carries these runtime-visible annotations; without them its reflection asks
    // Geyser for the class, which Geyser warns about.
    implementation("org.apiguardian:apiguardian-api:1.1.2")
    compileOnly(libs.geyser.core)
    compileOnly("org.geysermc.geyser:api:${libs.versions.geyser.core.get()}") { isTransitive = false }
    compileOnly(libs.geyser.base.api) { isTransitive = false }
    compileOnly("org.geysermc.event:events:1.1-SNAPSHOT") { isTransitive = false }
    compileOnly("org.checkerframework:checker-qual:3.49.5")
    compileOnly("io.netty:netty-transport:4.2.16.Final")
    compileOnly("io.netty:netty-codec-base:4.2.16.Final")
    compileOnly("net.kyori:adventure-text-serializer-legacy:4.23.0")
    compileOnly("net.kyori:adventure-text-serializer-plain:4.23.0")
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
    archiveFileName.set("CultAC-geyser-runtime.jar")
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
    // The bootstrap carries Adventure 4 relocated: Geyser ships its own Adventure generation.
    relocate("net.kyori", "ac.cult.reload.libs.kyori")
    shadeNetworkClients()
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    exclude("META-INF/services/javax.annotation.processing.Processor")
    excludeCloudExtras()
    // RuntimeClassLoader delegates these packages to the host, so copies here never load.
    exclude("net/kyori/**/*.class", "ac/cult/reload/libs/kyori/**/*.class", "org/slf4j/**/*.class")
    mergeServiceFiles()
    manifest.attributes(mapOf(
        "Cult-Runtime-SPI" to "1",
        "Cult-Runtime-Platform" to "geyser",
        "Cult-Runtime-Java" to "21",
        "Cult-Runtime-Build" to rootProject.version.toString(),
        "Cult-Runtime-Entrypoint" to "ac.cult.cultac.platform.geyser.GeyserRuntimeEntrypoint"
    ))
    doLast {
        pruneUnreferencedClasses(archiveFile.get().asFile, listOf("org/apache/commons/lang3/", SHADED_BOUNCYCASTLE))
        check(ProcessBuilder("python3", rootProject.file("scripts/verify-no-bundled-minecraft.py").path,
            archiveFile.get().asFile.path).inheritIO().start().waitFor() == 0)
        verifyCloudRuntimeJar(archiveFile.get().asFile)
    }
}
tasks.assemble { dependsOn(tasks.shadowJar) }

// Run with -PgeyserLinkageJars=<jars> to check this module against another Geyser build.
checkGeyserLinkage()
