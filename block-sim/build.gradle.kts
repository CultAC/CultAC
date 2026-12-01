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
    description = "Cutover gate: fail if any audited $blockSimVersion method is still unmapped."
    val manifest = layout.projectDirectory.file("manifest/$blockSimVersion.tsv")
    inputs.file(manifest)
    doLast {
        val unmapped = manifest.asFile.readLines()
            .drop(1).filter { it.split('\t')[4] == "unmapped" }
        check(unmapped.isEmpty()) { "Incomplete block simulator: ${unmapped.size} source methods remain unmapped." }
    }
}
