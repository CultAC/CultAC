import versioning.BuildConfig
import java.io.File

plugins {
    `maven-publish`
    cult.`base-conventions`
    alias(libs.plugins.protobuf)
}

repositories {
    val localOverride = if (BuildConfig.mavenLocalOverride) mavenLocal() else null

    // Cult API
    val cultPublicReleases = maven("https://maven.grim.ac/public/releases") {
        mavenContent { releasesOnly() }
    }
    val cultPublicSnapshots = maven("https://maven.grim.ac/public/snapshots") {
        mavenContent { snapshotsOnly() }
    }
    val cultLegacySnapshots = maven("https://repo.grim.ac/snapshots")
    exclusiveContent {
        forRepositories(*listOfNotNull(localOverride, cultPublicReleases, cultPublicSnapshots, cultLegacySnapshots).toTypedArray())
        filter {
            includeGroup("ac.grim.grimac")
        }
    }

    // ViaVersion
    exclusive("https://repo.viaversion.com", { mavenContent { releasesOnly() } }) {
        includeGroup("com.viaversion")
    }

    // Configuralize
    exclusive("https://nexus.scarsz.me/content/repositories/releases", { mavenContent { releasesOnly() } }) {
        includeGroup("github.scarsz")
    }

    // Geyser ecosystem. Plain (non-exclusive) repositories: Geyser core drags in a
    // snapshots/releases mix of org.geysermc.*/org.cloudburstmc.*/com.nukkitx.* artifacts,
    // which exclusiveContent's first-match-wins group filtering cannot express.
    maven("https://repo.opencollab.dev/maven-releases/")
    maven("https://repo.opencollab.dev/maven-snapshots/")

    mavenCentral()
}

// Emit Java 21 classes; optional platform integrations may publish newer JVM variants.
configurations.matching { it.name.endsWith("CompileClasspath") || it.name.endsWith("RuntimeClasspath") || it.name in listOf("compileClasspath", "runtimeClasspath") }.configureEach {
    attributes.attribute(
        org.gradle.api.attributes.java.TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE,
        25
    )
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
}

// Geyser 2.13 changed the constructor of a class the Bedrock bridge extends, and a compiled super call links against
// one Geyser only. geyserVersions holds the class that calls both constructors and is packaged with main. It compiles
// against geyserSignatures, which declares both ahead of the pinned Geyser and is not packaged.
val geyserSignatures by sourceSets.creating {
    compileClasspath += configurations.compileClasspath.get()
}
val geyserVersions by sourceSets.creating {
    compileClasspath = geyserSignatures.output + configurations.compileClasspath.get()
}
sourceSets.main {
    compileClasspath += geyserVersions.output
    output.dir(mapOf("builtBy" to geyserVersions.classesTaskName), geyserVersions.java.classesDirectory)
}

val bedrockMovementCollisionOverridesResource = layout.projectDirectory.file(
    "src/main/resources/bedrock/cultac-bedrock-collision-overrides.json.gz"
)

// Keep the generator on its own Gradle wrapper; it uses a different plugin stack.
val mappingsGeneratorDirectory = rootProject.layout.projectDirectory.dir("mappings-generator")
val bedrockMovementCollisionCatalog = mappingsGeneratorDirectory.file(
    "build/generated/cultac-bedrock-collision-overrides.json.gz"
)
val generateBedrockMovementCollisionOverrides = tasks.register<Exec>("generateBedrockMovementCollisionOverrides") {
    group = "generation"
    description = "Regenerates the checked-in Bedrock collision catalog (Linux x86-64 only)."
    workingDir(mappingsGeneratorDirectory)
    commandLine("./gradlew", "generateCultacBedrockCollisionOverrides", "--no-daemon", "--console=plain")
    doFirst {
        if (System.getProperty("os.name") != "Linux" || System.getProperty("os.arch") !in setOf("amd64", "x86_64")) {
            throw GradleException(
                "Geometry regeneration requires Linux x86-64. Normal builds use the checked-in catalog; run `build` instead."
            )
        }
        if (!mappingsGeneratorDirectory.file("gradlew").asFile.isFile) {
            throw GradleException(
                "Collision regeneration requires a local generator checkout at mappings-generator. Normal builds use the checked-in catalog."
            )
        }
    }
    doLast {
        check(bedrockMovementCollisionCatalog.asFile.isFile) {
            "Mappings generator did not produce ${bedrockMovementCollisionCatalog.asFile}."
        }
        copy {
            from(bedrockMovementCollisionCatalog)
            into(bedrockMovementCollisionOverridesResource.asFile.parentFile)
        }
    }
}

tasks.processResources {
    // An explicit required input prevents accidentally shipping a jar without geometry.
    inputs.file(bedrockMovementCollisionOverridesResource).withPropertyName("bedrockCollisionCatalog")
    // Allows an explicit regeneration and build in one invocation without making
    // regeneration part of the normal build graph.
    mustRunAfter(generateBedrockMovementCollisionOverrides)
}

dependencies {
    api(project(":reload-services"))
    compileOnly(project(":reload-api"))
    compileOnly(project(":reload-host"))
    compileOnly(project(":reload-integrations"))
    testImplementation(project(":reload-integrations"))
    testImplementation(project(":reload-api"))
    testImplementation(project(":reload-host"))
    api(project(":block-sim"))
    api(project(":protocol"))
    api(project(":bridge-protocol"))

    api(libs.cloud.core)
    api(libs.cloud.processors.requirements)
    api(libs.configuralize) {
        artifact {
            classifier = "slim"
        }
        exclude(group = "org.yaml", module = "snakeyaml")
    }
    // Bump snakeyaml (transitive dep of configuralize) 1.29 -> 2.2+ for geyser-fabric
    api(libs.snakeyaml)
    // The intake messages (src/main/proto); the plugin jars relocate the runtime.
    implementation(libs.protobuf.javalite)
    // Intake compression; the plugin jars keep its package, which its JNI symbols name.
    implementation(libs.zstd.jni)
    // The network transports' clients; the plugin jars relocate them.
    implementation(libs.jedis)
    implementation(libs.jnats)
    api(libs.fastutil)
    api("com.google.code.gson:gson:2.13.2")
    api("com.google.guava:guava:33.5.0-jre")
    api("org.joml:joml:1.10.9")
    compileOnly("org.checkerframework:checker-qual:3.49.5")
    api(libs.adventure.text.minimessage)
    // The platforms provide it; alerts cross the network as its JSON.
    compileOnly(libs.adventure.text.serializer.gson)
    api(libs.jetbrains.annotations)
    api(libs.hikaricp)
    api(libs.cult.api)
    api(libs.cult.internal)
    compileOnly(libs.cult.internal.shims)
    compileOnly(libs.mongoDriverSync)

    compileOnly(libs.geyser.base.api) {
        isTransitive = false // messes with guava otherwise
    }
    compileOnly(libs.geyser.core)

    compileOnly(libs.floodgate.api) { isTransitive = false }
    compileOnly(libs.viaversion)
    compileOnly(libs.viabackwards)
    compileOnly(libs.netty)
    compileOnly(libs.luckperms)

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testImplementation(project(":protocol-netty"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testRuntimeOnly(libs.cult.internal.shims)


    testImplementation("junit:junit:4.13.2")
    testRuntimeOnly("org.junit.vintage:junit-vintage-engine:5.11.4")
    testImplementation("org.mockito:mockito-core:5.22.0")
    // Under the default inline mock maker a test JVM stops part-way and silently skips the rest of its classes.
    testRuntimeOnly("org.mockito:mockito-subclass:5.22.0")
    testImplementation("org.objenesis:objenesis:3.3")
    testImplementation("com.google.code.gson:gson:2.13.2")
    testImplementation("com.google.guava:guava:31.1-jre")
    testImplementation(libs.netty)
    testImplementation(libs.cult.api)
    testImplementation(libs.adventure.text.serializer.gson)
    testCompileOnly(libs.geyser.core)
    testRuntimeOnly(libs.geyser.core)
    // CultPlayer declares a ViaVersion PacketTracker field (compileOnly in main); tests
    // reflect over CultPlayer's declared fields, which loads every field type.
    testCompileOnly(libs.viaversion)
    testRuntimeOnly(libs.viaversion)
}

// intake.proto imports nothing, so protoc's import paths take no dependencies.
configurations.matching { it.name.endsWith("ProtoPath") }.configureEach {
    setExtendsFrom(emptyList())
}

protobuf {
    protoc {
        artifact = libs.protobuf.protoc.get().toString()
    }
    generateProtoTasks {
        all().configureEach {
            builtins {
                named("java") {
                    option("lite")
                }
            }
        }
    }
}

tasks.withType<Test>().configureEach {
    // Pure fixtures retain their original platform semantics without loading Paper.
    systemProperty("CultPlatformOverride", "BUKKIT")
    val replayRoot = rootProject.file(providers.gradleProperty("bedrockReplayRoot")
        .getOrElse("bedrock-smoketest-scenarios"))
    systemProperty("bedrockReplayRoot", replayRoot.absolutePath)
    inputs.files(fileTree(replayRoot))
}

tasks.test {
    dependsOn(":protocol-netty:classes", ":velocity-platform:classes")
    systemProperty("cult.pureClassDirectories", listOf("common", "protocol", "protocol-netty", "velocity-platform")
        .joinToString(File.pathSeparator) { rootProject.file("$it/build/classes/java/main").absolutePath })
    useJUnitPlatform()
    // The combined transport/replay fixtures share the offline worker heap.
    maxHeapSize = "2g"
    // One JVM for the whole suite runs out of compressed class space part-way and silently skips the rest.
    forkEvery = 200
    // Run with -PtestForks=<n> to share the classes among n JVMs, each with a heap of its own.
    maxParallelForks = providers.gradleProperty("testForks").map(String::toInt).getOrElse(1)
    jvmArgs("--add-opens", "java.base/java.lang=ALL-UNNAMED")
    System.getProperty("exportBedrockFixtures")?.let {
        systemProperty("exportBedrockFixtures", it)
    }
    System.getProperty("cultac.updatePlayerTextGoldens")?.let {
        systemProperty("cultac.updatePlayerTextGoldens", it)
    }
    // What ConfigFolderParityTest compares this build with; it says how to use them.
    for (name in listOf("cultac.earlierBuild", "cultac.configFolders")) {
        System.getProperty(name)?.let { systemProperty(name, it) }
    }
    include("**/*Test.class")
    exclude("**/*$*")
}

tasks.register<Test>("offlineBedrockReplayTest") {
    group = "verification"
    description = "Runs the fast offline Bedrock replay harness tests without launching Paper, Geyser, or Floodgate."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform()
    maxHeapSize = "2g"
    jvmArgs("--add-opens", "java.base/java.lang=ALL-UNNAMED")
    System.getProperty("exportBedrockFixtures")?.let {
        systemProperty("exportBedrockFixtures", it)
    }
    include("**/bedrock/replay/offline/**/*Test.class")
    exclude("**/*$*")
}

publishing.publications.create<MavenPublication>("maven") {
    from(components["java"])
}

sourceSets.test { java.srcDir(rootProject.file("protocol/src/fixtures/java")) }

// Consumers run the shared engine on Java 21.
for (variant in listOf("apiElements", "runtimeElements")) {
    configurations.named(variant) {
        attributes.attribute(org.gradle.api.attributes.java.TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 21)
    }
}

// Run with -PgeyserLinkageJars=<jars> to check this module against another Geyser build.
checkGeyserLinkage(
    alternatives = listOf(
        // GeyserUpstream: the constructor before and since Geyser 2.13.
        setOf(
            "ac.cult.cultac.bedrock.bridge.GeyserUpstream.<init> -> org/geysermc/geyser/session/UpstreamSession.<init>"
                + " (Lorg/cloudburstmc/protocol/bedrock/BedrockServerSession;)V",
            "ac.cult.cultac.bedrock.bridge.GeyserUpstream.<init> -> org/geysermc/geyser/session/UpstreamSession.<init>"
                + " (Lorg/geysermc/geyser/session/GeyserSession;Lorg/cloudburstmc/protocol/bedrock/BedrockServerSession;)V",
        ),
    ),
)
