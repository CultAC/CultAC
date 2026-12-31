import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.FileCollection
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * The unobfuscated vanilla dedicated server of [version] and the libraries it bundles, for compiling a host boundary
 * against the game itself rather than a modified server. Downloaded from Mojang once into the root build's
 * `.gradle/vanilla-server/<version>/`, checked against the manifest's SHA-1, and never packaged.
 */
fun Project.vanillaServerClasspath(version: String): FileCollection {
    val root = rootProject.layout.projectDirectory.dir(".gradle/vanilla-server/$version").asFile
    // Offline Bukkit builds configure every platform but never resolve the vanilla host classpath.
    return files(providers.provider { vanillaServerJars(version, root) })
}

private fun vanillaServerJars(version: String, root: File): List<File> {
    val done = File(root, ".complete")
    if (!done.isFile) synchronized(VanillaServerLock) {
        if (!done.isFile) extractVanillaServer(version, root)
    }
    return root.walkTopDown().filter { it.isFile && it.name.endsWith(".jar") && it.name != "server.jar" }
        .sortedBy { it.path }.toList()
}

private object VanillaServerLock

private fun extractVanillaServer(version: String, root: File) {
    root.mkdirs()
    val manifest = readJson(URI("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"))
    val entry = manifest.getAsJsonArray("versions").map { it.asJsonObject }
        .firstOrNull { it.get("id").asString == version }
        ?: throw GradleException("Minecraft $version is not in Mojang's version manifest")
    val details = readJson(URI(entry.get("url").asString))
    val server = details.getAsJsonObject("downloads").getAsJsonObject("server")
    val jar = File(root, "server.jar")
    URI(server.get("url").asString).toURL().openStream().use { input -> jar.outputStream().use { input.copyTo(it) } }
    val sha1 = MessageDigest.getInstance("SHA-1").digest(jar.readBytes()).joinToString("") { "%02x".format(it) }
    if (sha1 != server.get("sha1").asString) throw GradleException("Minecraft $version server jar hash mismatch")
    ZipFile(jar).use { zip ->
        for (zipEntry in zip.entries()) {
            val name = zipEntry.name
            if (zipEntry.isDirectory || !name.endsWith(".jar")) continue
            if (!name.startsWith("META-INF/versions/") && !name.startsWith("META-INF/libraries/")) continue
            val target = File(root, name.removePrefix("META-INF/"))
            target.parentFile.mkdirs()
            zip.getInputStream(zipEntry).use { input -> target.outputStream().use { input.copyTo(it) } }
        }
    }
    File(root, ".complete").writeText(version)
}

private fun readJson(uri: URI): com.google.gson.JsonObject =
    uri.toURL().openStream().use { com.google.gson.JsonParser.parseReader(it.reader()).asJsonObject }
