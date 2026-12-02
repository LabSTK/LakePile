package dev.labstk.lakepile.buildlogic.verification

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.logging.Logger
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import java.io.File
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import javax.inject.Inject

/**
 * Brings `gradle/verification-metadata.xml` up to date, complete for every host.
 *
 * 1. Gradle's own writer runs for this host (`--write-verification-metadata sha256`), in a
 *    build of its own, with the tasks that resolve everything the build uses.
 * 2. For every artifact in the result that exists once per host (the Kotlin/Native toolchain
 *    above all), the same artifact for the other hosts is fetched from the same repository, its
 *    publisher's signature is checked, and its checksum is added.
 *
 * The other hosts' artifacts are read as a stream and hashed; they are not kept. Gradle only
 * ever adds entries, so runs on different machines merge.
 */
@DisableCachingByDefault(because = "It reads from the network and rewrites files of the repository")
abstract class UpdateVerificationMetadataTask
    @Inject
    constructor(
        private val execOperations: ExecOperations,
    ) : DefaultTask() {
        @get:Internal
        abstract val repositoryDirectory: DirectoryProperty

        @get:Internal
        abstract val metadataFile: RegularFileProperty

        @get:Internal
        abstract val signersFile: RegularFileProperty

        /** The tasks the writer's build runs, so that everything resolved while tasks execute is seen too. */
        @get:Input
        abstract val writerTasks: ListProperty<String>

        /** Base addresses of the Maven repositories the build resolves from, each ending in a slash. */
        @get:Input
        abstract val repositories: ListProperty<String>

        /** Addresses a public key can be fetched from, with `%s` where the 16-digit key id goes. */
        @get:Input
        abstract val keyServers: ListProperty<String>

        /** Skips step 1. For a machine where the file is current for the host and only the other hosts are missing. */
        @get:Input
        abstract val otherHostsOnly: Property<Boolean>

        @TaskAction
        fun update() {
            if (!otherHostsOnly.get()) writeForThisHost()
            OtherHosts(metadataFile.get().asFile, signersFile.get().asFile, repositories.get(), keyServers.get(), logger).add()
        }

        private fun writeForThisHost() {
            val windows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
            val wrapper = if (windows) listOf("cmd", "/c", "gradlew.bat") else listOf("./gradlew")
            logger.lifecycle("Step 1: Gradle's writer for this host (a build of its own: ${writerTasks.get().joinToString(" ")})")
            execOperations.exec {
                workingDir = repositoryDirectory.get().asFile
                commandLine(wrapper + listOf("--write-verification-metadata", "sha256") + writerTasks.get())
            }
        }
    }

/** Step 2 of [UpdateVerificationMetadataTask]. It lives outside the task because it holds an HTTP client. */
private class OtherHosts(
    private val metadataFile: File,
    private val signersFile: File,
    private val repositories: List<String>,
    private val keyServers: List<String>,
    private val logger: Logger,
) {
    private val http: HttpClient =
        HttpClient
            .newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS))
            .build()

    private val publicKeys = HashMap<Long, ByteArray>()

    fun add() {
        val file = metadataFile
        var metadata = VerificationMetadata(file.readText())
        var pins = SignerPins.parse(signersFile.readText())
        val listed = metadata.artifacts()
        val listedNames = listed.map { it.fileName }.toSet()
        var added = 0

        logger.lifecycle("Step 2: the artifacts of the other hosts")
        for (artifact in listed) {
            val candidates =
                HostArtifacts
                    .siblingFileNames(
                        artifact.name,
                        artifact.version,
                        artifact.fileName,
                    ).filter { it !in listedNames }
            if (candidates.isEmpty()) continue
            val directory = "${artifact.group.replace('.', '/')}/${artifact.name}/${artifact.version}/"
            val repository = repositories.firstOrNull { exists(it + directory + artifact.fileName) }
            if (repository == null) {
                logger.warn("  ${artifact.fileName}: found in none of the repositories, so its siblings for other hosts were not added")
                continue
            }
            val hostSignature = fetchOrNull(repository + directory + artifact.fileName + ".asc")
            for (candidate in candidates) {
                val address = repository + directory + candidate
                if (!exists(address)) continue // not published for that host, or not with that extension
                val (sha256, origin) = fetchAndCheck(artifact, candidate, address, hostSignature, pins) { pins = it }
                metadata = metadata.withArtifact(artifact.group, artifact.name, artifact.version, candidate, sha256, origin)
                file.writeText(metadata.text)
                signersFile.writeText(pins.text)
                added++
            }
        }
        logger.lifecycle("Step 2 done: $added artifacts of other hosts added to ${file.name}")
    }

    /** Fetches one artifact, checks its signature if its publisher signs, and returns its checksum and an origin note. */
    private fun fetchAndCheck(
        hostArtifact: PinnedArtifact,
        fileName: String,
        address: String,
        hostSignature: ByteArray?,
        pins: SignerPins,
        updatePins: (SignerPins) -> Unit,
    ): Pair<String, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        val signature = fetchOrNull("$address.asc")
        val response = send(address, HttpResponse.BodyHandlers.ofInputStream())
        if (response.statusCode() != HTTP_OK) throw GradleException("$address answered ${response.statusCode()}")
        val megabytes = response.headers().firstValueAsLong("Content-Length").orElse(0) / BYTES_PER_MEGABYTE
        logger.lifecycle("  $fileName: reading $megabytes MB to hash it")

        if (signature == null) {
            response.body().use { it.forEachChunk(digest::update) }
            logger.warn("  $fileName: its publisher does not sign it, so only its checksum is recorded")
            return hex(digest.digest()) to "Added by updateVerificationMetadata for another host. Its publisher does not sign it."
        }

        try {
            val keyId = SignatureCheck.issuerKeyId(signature)
            if (hostSignature != null && SignatureCheck.issuerKeyId(hostSignature) != keyId) {
                throw SignatureCheckException("it is signed by another key than ${hostArtifact.fileName}, the artifact for this host")
            }
            val fingerprint = response.body().use { SignatureCheck.verify(signature, it, publicKey(keyId), digest::update) }
            val expected = pins.fingerprintFor(hostArtifact.group, hostArtifact.name)
            if (expected == null) {
                updatePins(pins.with(hostArtifact.group, hostArtifact.name, fingerprint))
                logger.lifecycle(
                    "  ${hostArtifact.group}:${hostArtifact.name}: first signature seen. " +
                        "Its key $fingerprint is expected from now on (${signersFile.name})",
                )
            } else if (!expected.equals(fingerprint, ignoreCase = true)) {
                throw SignatureCheckException(
                    "it is signed by key $fingerprint, but ${signersFile.name} expects $expected for this artifact. " +
                        "If the publisher really changed its key, check that with the publisher and then correct the line",
                )
            }
            return hex(digest.digest()) to "Added by updateVerificationMetadata for another host. Signature by $fingerprint verified."
        } catch (e: SignatureCheckException) {
            throw GradleException("$fileName was NOT added: ${e.message}", e)
        }
    }

    private fun publicKey(keyId: Long): ByteArray =
        publicKeys.getOrPut(keyId) {
            val id = SignatureCheck.keyIdText(keyId)
            keyServers.firstNotNullOfOrNull { server ->
                runCatching { fetchOrNull(server.format(id)) }.getOrNull()?.takeIf { it.isNotEmpty() }
            } ?: throw SignatureCheckException("the public key $id could not be fetched from any key server (${keyServers.size} tried)")
        }

    private fun exists(address: String): Boolean {
        val request = request(address).method("HEAD", HttpRequest.BodyPublishers.noBody()).build()
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == HTTP_OK
    }

    private fun fetchOrNull(address: String): ByteArray? {
        val response = send(address, HttpResponse.BodyHandlers.ofByteArray())
        return if (response.statusCode() == HTTP_OK) response.body() else null
    }

    private fun <T> send(
        address: String,
        handler: HttpResponse.BodyHandler<T>,
    ): HttpResponse<T> = http.send(request(address).GET().build(), handler)

    private fun request(address: String): HttpRequest.Builder =
        HttpRequest
            .newBuilder(
                URI.create(address),
            ).header("User-Agent", "LakePile-build")
            .timeout(Duration.ofMinutes(REQUEST_TIMEOUT_MINUTES))

    private fun InputStream.forEachChunk(action: (ByteArray) -> Unit) {
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            action(buffer.copyOf(count))
        }
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private companion object {
        const val HTTP_OK = 200
        const val BUFFER_SIZE = 64 * 1024
        const val BYTES_PER_MEGABYTE = 1024 * 1024
        const val CONNECT_TIMEOUT_SECONDS = 30L
        const val REQUEST_TIMEOUT_MINUTES = 30L
    }
}
