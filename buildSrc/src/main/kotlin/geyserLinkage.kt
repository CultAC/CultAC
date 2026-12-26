import linkage.PaperLinkageCheck
import org.gradle.api.Project
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.register
import java.io.File

/**
 * Registers checkGeyserLinkage: it fails on references from this module's classes into Geyser, MCProtocolLib or the
 * Bedrock protocol that do not link against the jars the geyserLinkageJars Gradle property lists. Geyser is
 * compile-only, so a member that the Geyser of another Java version renamed or dropped otherwise fails only on a live
 * server. The property is a path list: a Geyser platform jar, or a Geyser core jar with its api jars and the
 * MCProtocolLib and Bedrock protocol jars it runs on; the first jar that holds a class wins. Without the property the
 * task is skipped.
 *
 * Each group of [alternatives] lists one member as different Geyser versions declare it, by failure line; the jars
 * link one of them.
 */
fun Project.checkGeyserLinkage(alternatives: List<Set<String>> = emptyList()) {
    val jars = providers.gradleProperty("geyserLinkageJars")
    val main = extensions.getByType<SourceSetContainer>().named("main")
    tasks.register<PaperLinkageCheck>("checkGeyserLinkage") {
        group = "verification"
        description = "Fails on Geyser references that do not link against the jars in -PgeyserLinkageJars."
        onlyIf("-PgeyserLinkageJars is set") { jars.isPresent }
        classes.from(main.map { it.output.classesDirs }, main.map { it.output.dirs })
        if (jars.isPresent) baseline.from(jars.get().split(File.pathSeparator))
        packages.set(setOf("org/geysermc/", "org/cloudburstmc/"))
        // Floodgate is its own plugin, with its own jar.
        excluded.set(setOf("org/geysermc/floodgate/"))
        this.alternatives.set(alternatives)
    }
}
