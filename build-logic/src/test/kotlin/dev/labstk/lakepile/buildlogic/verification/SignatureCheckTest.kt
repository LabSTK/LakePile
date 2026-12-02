package dev.labstk.lakepile.buildlogic.verification

import org.bouncycastle.bcpg.ArmoredOutputStream
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.bcpg.PublicKeyAlgorithmTags
import org.bouncycastle.bcpg.PublicKeyPacket
import org.bouncycastle.crypto.generators.RSAKeyPairGenerator
import org.bouncycastle.crypto.params.RSAKeyGenerationParameters
import org.bouncycastle.openpgp.PGPKeyPair
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.PGPSignatureGenerator
import org.bouncycastle.openpgp.operator.bc.BcPGPContentSignerBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPKeyPair
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.SecureRandom
import java.util.Date
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Protects the signature check on artifacts fetched for other hosts: a valid signature is
 * accepted and names its key, and changed bytes or another key are refused.
 *
 * The keys here are made on the spot for the test and thrown away. They sign nothing real.
 */
class SignatureCheckTest {
    private val throwawayTestKey = newThrowawayTestKey()
    private val otherThrowawayTestKey = newThrowawayTestKey()
    private val artifact = "the bytes of an artifact".toByteArray()

    @Test
    fun `a valid signature is accepted and names the key that made it`() {
        val signature = sign(artifact, throwawayTestKey)
        val key = armored(throwawayTestKey)

        assertEquals(SignatureCheck.issuerKeyId(signature), throwawayTestKey.keyID)
        val fingerprint = SignatureCheck.verify(signature, artifact.inputStream(), key) { }
        assertEquals(throwawayTestKey.publicKey.fingerprint.joinToString("") { "%02X".format(it) }, fingerprint)
    }

    @Test
    fun `the bytes pass through the check unchanged, so they can be hashed in the same pass`() {
        val seen = ByteArrayOutputStream()

        SignatureCheck.verify(
            sign(artifact, throwawayTestKey),
            artifact.inputStream(),
            armored(throwawayTestKey),
        ) { chunk -> seen.write(chunk) }

        assertTrue(artifact.contentEquals(seen.toByteArray()))
    }

    @Test
    fun `changed bytes are refused`() {
        val signature = sign(artifact, throwawayTestKey)
        val changed = artifact.copyOf().also { it[0] = (it[0] + 1).toByte() }

        assertFailsWith<SignatureCheckException> { SignatureCheck.verify(signature, changed.inputStream(), armored(throwawayTestKey)) { } }
    }

    @Test
    fun `a signature by another key is refused`() {
        val signature = sign(artifact, otherThrowawayTestKey)

        assertFailsWith<SignatureCheckException> { SignatureCheck.verify(signature, artifact.inputStream(), armored(throwawayTestKey)) { } }
    }

    @Test
    fun `something that is not a signature is refused`() {
        assertFailsWith<SignatureCheckException> { SignatureCheck.issuerKeyId("not a signature".toByteArray()) }
    }

    private fun newThrowawayTestKey(): PGPKeyPair {
        val generator = RSAKeyPairGenerator()
        generator.init(RSAKeyGenerationParameters(BigInteger.valueOf(0x10001), SecureRandom(), 2048, 12))
        return BcPGPKeyPair(PublicKeyPacket.VERSION_4, PublicKeyAlgorithmTags.RSA_GENERAL, generator.generateKeyPair(), Date())
    }

    private fun sign(
        data: ByteArray,
        key: PGPKeyPair,
    ): ByteArray {
        val generator = PGPSignatureGenerator(BcPGPContentSignerBuilder(key.publicKey.algorithm, HashAlgorithmTags.SHA256), key.publicKey)
        generator.init(PGPSignature.BINARY_DOCUMENT, key.privateKey)
        generator.update(data)
        val bytes = ByteArrayOutputStream()
        ArmoredOutputStream(bytes).use { generator.generate().encode(it) }
        return bytes.toByteArray()
    }

    private fun armored(key: PGPKeyPair): ByteArray {
        val bytes = ByteArrayOutputStream()
        ArmoredOutputStream(bytes).use { key.publicKey.encode(it) }
        return bytes.toByteArray()
    }
}
