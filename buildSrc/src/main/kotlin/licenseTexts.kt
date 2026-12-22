import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import java.io.File
import java.util.zip.ZipFile

/** Puts the repository's LICENSE and NOTICE at the top level of the jar; the build fails unless both are in it unaltered. */
fun ShadowJar.bundleLicenseTexts() {
    val texts = listOf("LICENSE", "NOTICE").map { project.rootProject.file(it) }
    from(texts)
    doLast { verifyLicenseTexts((this as ShadowJar).archiveFile.get().asFile, texts) }
}

private fun verifyLicenseTexts(jar: File, texts: List<File>) {
    ZipFile(jar).use { archive ->
        for (text in texts) {
            val entries = archive.entries().asSequence().filter { it.name == text.name }.toList()
            check(entries.size == 1) { "${jar.name} must hold one top-level ${text.name}, found ${entries.size}" }
            check(archive.getInputStream(entries.single()).use { it.readBytes() }.contentEquals(text.readBytes())) {
                "${text.name} in ${jar.name} differs from the repository's"
            }
        }
    }
}
