package dev.labstk.lakepile.buildlogic.verification

import org.gradle.api.GradleException
import org.gradle.api.logging.Logger
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration

/** An address that could not be read: the server did not answer, or answered with an error. */
internal class TransportException(
    message: String,
) : RuntimeException(message)

/** Where step 2 of [UpdateVerificationMetadataTask] reads from. The task reads over HTTPS; its tests do not. */
internal interface ArtifactTransport {
    /** True when there is something at [address]. */
    fun exists(address: String): Boolean

    /**
     * The bytes at [address], or null when the server says that nothing is there. Every other
     * outcome throws [TransportException]: "it is not there" and "I could not find out" are
     * different answers, and only the first one may be taken for "its publisher does not sign".
     */
    fun fetch(address: String): ByteArray?

    /** Hands the bytes at [address] to [block] as a stream, with their number, or 0 when it is not known. */
    fun <T> read(
        address: String,
        block: (InputStream, Long) -> T,
    ): T
}

/**
 * Step 2 of [UpdateVerificationMetadataTask]: adds the checksums of the artifacts of the other
 * hosts to [metadataFile], after checking each one's signature.
 *
 * An artifact is added only when nothing about it is in doubt. It is refused, and the step stops
 * with nothing written down for it, when
 *
 * - [signersFile] records a signer for it and it has no signature;
 * - a signature (its own, or the one of this host's artifact) cannot be fetched;
 * - its signature is malformed, does not match its bytes, or was made by a key that no key
 *   server returns;
 * - it is signed by another key than this host's artifact, or than the key [signersFile] records.
 *
 * An artifact that has no signature and no recorded signer is added with its checksum alone,
 * and a warning: there are publishers that do not sign.
 */
internal class OtherHostArtifacts(
    private val metadataFile: File,
    private val signersFile: File,
    private val repositories: List<String>,
    private val keyServers: List<String>,
    private val transport: ArtifactTransport,
    private val logger: Logger,
) {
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
            val repository = repositories.firstOrNull { transport.exists(it + directory + artifact.fileName) }
            if (repository == null) {
                logger.warn("  ${artifact.fileName}: found in none of the repositories, so its siblings for other hosts were not added")
                continue
            }
            val present = candidates.filter { transport.exists(repository + directory + it) } // the others are not published
            if (present.isEmpty()) continue
            val hostSignature = signatureOf(artifact.fileName, repository + directory + artifact.fileName, refused = present.first())
            for (candidate in present) {
                val address = repository + directory + candidate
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
        val expected = pins.fingerprintFor(hostArtifact.group, hostArtifact.name)
        val signature = signatureOf(fileName, address, refused = fileName)

        if (signature == null) {
            if (expected != null) {
                throw GradleException(
                    "$fileName was NOT added: it has no signature, but ${signersFile.name} records key $expected as the signer of " +
                        "${hostArtifact.group}:${hostArtifact.name}. If the publisher really stopped signing, check that with " +
                        "the publisher and then remove the line",
                )
            }
            transport.read(address) { stream, size ->
                logger.lifecycle("  $fileName: reading ${size / BYTES_PER_MEGABYTE} MB to hash it")
                stream.forEachChunk(digest::update)
            }
            logger.warn("  $fileName: its publisher does not sign it, so only its checksum is recorded")
            return hex(digest.digest()) to "Added by updateVerificationMetadata for another host. Its publisher does not sign it."
        }

        try {
            val keyId = SignatureCheck.issuerKeyId(signature)
            if (hostSignature != null && SignatureCheck.issuerKeyId(hostSignature) != keyId) {
                throw SignatureCheckException("it is signed by another key than ${hostArtifact.fileName}, the artifact for this host")
            }
            val key = publicKey(keyId)
            val fingerprint =
                transport.read(address) { stream, size ->
                    logger.lifecycle("  $fileName: reading ${size / BYTES_PER_MEGABYTE} MB to check its signature and hash it")
                    SignatureCheck.verify(signature, stream, key, digest::update)
                }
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
                runCatching { transport.fetch(server.format(id)) }.getOrNull()?.takeIf { it.isNotEmpty() }
            } ?: throw SignatureCheckException("the public key $id could not be fetched from any key server (${keyServers.size} tried)")
        }

    /**
     * The signature next to the artifact at [address], or null when the repository says there is
     * none. When it cannot be fetched, nothing is known about the artifact's signer, and the
     * artifact named [refused] is not added.
     */
    private fun signatureOf(
        fileName: String,
        address: String,
        refused: String,
    ): ByteArray? =
        try {
            transport.fetch("$address.asc")
        } catch (e: TransportException) {
            throw GradleException(
                "$refused was NOT added: the signature of $fileName could not be fetched (${e.message}). Try again later",
                e,
            )
        }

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
        const val BUFFER_SIZE = 64 * 1024
        const val BYTES_PER_MEGABYTE = 1024 * 1024
    }
}

/** [ArtifactTransport] over HTTPS, for the repositories and the key servers. */
internal class HttpTransport : ArtifactTransport {
    private val http: HttpClient =
        HttpClient
            .newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS))
            .build()

    override fun exists(address: String): Boolean {
        val request = request(address).method("HEAD", HttpRequest.BodyPublishers.noBody()).build()
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == HTTP_OK
    }

    override fun fetch(address: String): ByteArray? {
        val response = send(address, HttpResponse.BodyHandlers.ofByteArray())
        return when (response.statusCode()) {
            HTTP_OK -> response.body()
            HTTP_NOT_FOUND -> null
            else -> throw TransportException("$address answered ${response.statusCode()}")
        }
    }

    override fun <T> read(
        address: String,
        block: (InputStream, Long) -> T,
    ): T {
        val response = send(address, HttpResponse.BodyHandlers.ofInputStream())
        return response.body().use { stream ->
            if (response.statusCode() != HTTP_OK) throw TransportException("$address answered ${response.statusCode()}")
            block(stream, response.headers().firstValueAsLong("Content-Length").orElse(0))
        }
    }

    private fun <T> send(
        address: String,
        handler: HttpResponse.BodyHandler<T>,
    ): HttpResponse<T> =
        try {
            http.send(request(address).GET().build(), handler)
        } catch (e: IOException) {
            throw TransportException("$address could not be read: ${e.message ?: e.javaClass.simpleName}")
        }

    private fun request(address: String): HttpRequest.Builder =
        HttpRequest
            .newBuilder(
                URI.create(address),
            ).header("User-Agent", "LakePile-build")
            .timeout(Duration.ofMinutes(REQUEST_TIMEOUT_MINUTES))

    private companion object {
        const val HTTP_OK = 200
        const val HTTP_NOT_FOUND = 404
        const val CONNECT_TIMEOUT_SECONDS = 30L
        const val REQUEST_TIMEOUT_MINUTES = 30L
    }
}
