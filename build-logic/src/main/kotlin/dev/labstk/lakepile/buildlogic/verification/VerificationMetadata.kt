package dev.labstk.lakepile.buildlogic.verification

/** One artifact entry of `gradle/verification-metadata.xml`. */
data class PinnedArtifact(
    val group: String,
    val name: String,
    val version: String,
    val fileName: String,
    val sha256: String?,
)

/**
 * The text of `gradle/verification-metadata.xml`, read and extended without reformatting it, so
 * that an entry added here looks exactly like one written by Gradle and the file's history
 * stays readable.
 */
class VerificationMetadata(
    val text: String,
) {
    fun artifacts(): List<PinnedArtifact> =
        component.findAll(text).toList().flatMap { match ->
            val (group, name, version, body) = match.destructured
            artifact.findAll(body).map { entry ->
                PinnedArtifact(group, name, version, entry.groupValues[1], sha256.find(entry.value)?.groupValues?.get(1))
            }
        }

    /** Adds an artifact to its component, keeping the entries in name order. Does nothing when it is already listed. */
    fun withArtifact(
        group: String,
        name: String,
        version: String,
        fileName: String,
        sha256: String,
        origin: String,
    ): VerificationMetadata {
        val match =
            component.findAll(text).firstOrNull {
                it.groupValues[1] == group && it.groupValues[2] == name && it.groupValues[3] == version
            } ?: throw IllegalArgumentException("the verification metadata has no component $group:$name:$version")
        val body = match.groups[4]!!
        val entries = artifact.findAll(body.value).map { it.groupValues[1] to it.value }.toList()
        if (entries.any { it.first == fileName }) return this

        val entry =
            "         <artifact name=\"$fileName\">\n" +
                "            <sha256 value=\"$sha256\" origin=\"${origin.replace("\"", "'")}\"/>\n" +
                "         </artifact>\n"
        val sorted = (entries + (fileName to entry)).sortedBy { it.first }.joinToString("") { it.second }
        return VerificationMetadata(text.replaceRange(body.range, sorted))
    }

    private companion object {
        val component =
            Regex("""<component group="([^"]+)" name="([^"]+)" version="([^"]+)">\n((?:.*\n)*?) *</component>""")
        val artifact = Regex(""" *<artifact name="([^"]+)">\n(?:.*\n)*? *</artifact>\n""")
        val sha256 = Regex("""<sha256 value="([0-9a-f]+)"""")
    }
}

/**
 * Artifacts that are published once per host: the same component and version, with the host in
 * the classifier. A build on one host resolves only its own, so Gradle's writer pins only that
 * one, and the others have to be added for the build to pass on the other hosts.
 */
object HostArtifacts {
    /** Classifier vocabularies. An artifact whose classifier is in one has siblings for the others in it. */
    private val classifierFamilies =
        listOf(
            // The Kotlin/Native toolchain.
            listOf("macos-aarch64", "macos-x86_64", "linux-x86_64", "windows-x86_64"),
            // Tools classified in the style of the os-maven-plugin.
            listOf("osx-aarch_64", "osx-x86_64", "linux-aarch_64", "linux-x86_64", "windows-x86_64"),
            // Tools of the Android Gradle Plugin.
            listOf("osx", "linux", "windows"),
        )

    /** An archive is not packed the same way for every host. */
    private val archiveExtensions = listOf("tar.gz", "zip")

    /**
     * The file names that [fileName] may have for the other hosts; empty when it has no host
     * classifier. Not every candidate exists: the repository decides.
     */
    fun siblingFileNames(
        name: String,
        version: String,
        fileName: String,
    ): List<String> {
        val prefix = "$name-$version-"
        if (!fileName.startsWith(prefix)) return emptyList()
        val rest = fileName.removePrefix(prefix)
        val classifier = rest.substringBefore('.')
        val extension = rest.substringAfter('.', "")
        val others = classifierFamilies.filter { classifier in it }.flatten().distinct() - classifier
        val extensions = if (extension in archiveExtensions) archiveExtensions else listOf(extension)
        return others.flatMap { other -> extensions.map { "$prefix$other.$it" } }
    }
}

/**
 * `gradle/verification-signers.txt`: for each artifact fetched for other hosts, the fingerprint
 * of the key its publisher signed it with. The first signature seen sets the line; from then on
 * a signature by any other key is refused, so a later version cannot arrive under a new key
 * unnoticed. One line per artifact: `<group>:<name> <fingerprint>`.
 */
class SignerPins(
    val text: String,
) {
    fun fingerprintFor(
        group: String,
        name: String,
    ): String? =
        text
            .lines()
            .map { it.substringBefore('#').trim().split(Regex("\\s+")) }
            .firstOrNull { it.size == 2 && it[0] == "$group:$name" }
            ?.get(1)

    fun with(
        group: String,
        name: String,
        fingerprint: String,
    ): SignerPins = SignerPins(text.trimEnd('\n') + "\n$group:$name $fingerprint\n")

    companion object {
        fun parse(text: String): SignerPins = SignerPins(text)
    }
}
