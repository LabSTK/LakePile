package dev.labstk.lakepile.buildlogic.verification

import org.bouncycastle.openpgp.PGPCompressedData
import org.bouncycastle.openpgp.PGPException
import org.bouncycastle.openpgp.PGPPublicKey
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.PGPSignatureList
import org.bouncycastle.openpgp.PGPUtil
import org.bouncycastle.openpgp.bc.BcPGPObjectFactory
import org.bouncycastle.openpgp.operator.bc.BcPGPContentVerifierBuilderProvider
import java.io.IOException
import java.io.InputStream

/** A signature that is missing, malformed, made by an unexpected key, or wrong for the bytes. */
class SignatureCheckException(
    message: String,
) : RuntimeException(message)

/**
 * Checks a detached OpenPGP signature (the `.asc` file next to an artifact in a Maven
 * repository). The cryptography is BouncyCastle's; nothing here implements any.
 */
object SignatureCheck {
    private const val BUFFER_SIZE = 64 * 1024

    /** The id of the key that made [signature]. */
    fun issuerKeyId(signature: ByteArray): Long = read(signature).keyID

    /**
     * Verifies [signature] over [data] with one of [publicKeys] (an armored or binary key, as a
     * key server returns it) and returns the fingerprint of that key's primary key, in
     * upper-case hexadecimal. Every chunk read from [data] is also handed to [onBytes].
     */
    fun verify(
        signature: ByteArray,
        data: InputStream,
        publicKeys: ByteArray,
        onBytes: (ByteArray) -> Unit,
    ): String {
        val parsed = read(signature)
        val (key, primary) =
            findKey(publicKeys, parsed.keyID)
                ?: throw SignatureCheckException(
                    "the signature was made by key ${keyIdText(parsed.keyID)}, which is not among the keys given",
                )
        try {
            parsed.init(BcPGPContentVerifierBuilderProvider(), key)
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val count = data.read(buffer)
                if (count < 0) break
                parsed.update(buffer, 0, count)
                onBytes(buffer.copyOf(count))
            }
            if (!parsed.verify()) throw SignatureCheckException("the signature by key ${keyIdText(parsed.keyID)} does not match the bytes")
        } catch (e: PGPException) {
            throw SignatureCheckException("the signature by key ${keyIdText(parsed.keyID)} cannot be checked: ${e.message}")
        }
        return primary.fingerprint.joinToString("") { "%02X".format(it) }
    }

    fun keyIdText(keyId: Long): String = "%016X".format(keyId)

    private fun read(signature: ByteArray): PGPSignature {
        try {
            var next = BcPGPObjectFactory(PGPUtil.getDecoderStream(signature.inputStream())).nextObject()
            if (next is PGPCompressedData) next = BcPGPObjectFactory(next.dataStream).nextObject()
            val list = next as? PGPSignatureList ?: throw SignatureCheckException("this is not an OpenPGP signature")
            if (list.isEmpty) throw SignatureCheckException("this OpenPGP signature file holds no signature")
            return list[0]
        } catch (e: IOException) {
            throw SignatureCheckException("this is not an OpenPGP signature: ${e.message}")
        } catch (e: PGPException) {
            throw SignatureCheckException("this is not an OpenPGP signature: ${e.message}")
        }
    }

    /** The key with [keyId] and the primary key of the ring it is in. A bare key is its own primary key. */
    private fun findKey(
        publicKeys: ByteArray,
        keyId: Long,
    ): Pair<PGPPublicKey, PGPPublicKey>? {
        try {
            val objects = BcPGPObjectFactory(PGPUtil.getDecoderStream(publicKeys.inputStream()))
            while (true) {
                val next = objects.nextObject() ?: return null
                val ring = next as? PGPPublicKeyRing ?: continue
                val key = ring.getPublicKey(keyId) ?: continue
                return key to ring.publicKey
            }
        } catch (e: IOException) {
            throw SignatureCheckException("the public key cannot be read: ${e.message}")
        }
    }
}
