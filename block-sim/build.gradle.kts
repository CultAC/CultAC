plugins { `java-library` }

group = rootProject.group
version = rootProject.version

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
    withSourcesJar()
}

// Compile with JDK 25 but retain Java 21-compatible APIs and class files.
tasks.withType<JavaCompile>().configureEach { options.release.set(21) }

repositories { mavenCentral() }

dependencies {
    implementation("com.google.code.gson:gson:2.13.2")
    implementation("org.apache.commons:commons-lang3:3.20.0")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

// The model version of the bundled tables and of the audited client sources.
val blockSimVersion = "26.4"

tasks.register("verifyCompleteManifest") {
    group = "verification"
    description = "Cutover gate: fail if an audited $blockSimVersion method is unmapped or reviewed for another body."
    val manifest = layout.projectDirectory.file("manifest/$blockSimVersion.tsv")
    val surface = layout.projectDirectory.file("manifest/$blockSimVersion-surface.tsv")
    inputs.files(manifest, surface)
    doLast {
        val reviewed = manifest.asFile.readLines().drop(1).map { it.split('\t') }
        val unmapped = reviewed.filter { it[4] == "unmapped" }
        check(unmapped.isEmpty()) { "Incomplete block simulator: ${unmapped.size} source methods remain unmapped." }
        // The scanned surface holds each audited method's class, name, signature and body hash, in scan order.
        val scanned = surface.asFile.readLines().drop(1).map { it.split('\t').take(4) }
        check(reviewed.map { it.take(4) } == scanned) {
            "Stale block simulator manifest: its methods or body hashes differ from the scanned $blockSimVersion surface."
        }
    }
}
