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

/**
 * Keys for the tests of the signature check. Each one is made on the spot and thrown away with
 * the test: it is not a real key and signs nothing real.
 */
internal object ThrowawayTestKeys {
    fun newKey(): PGPKeyPair {
        val generator = RSAKeyPairGenerator()
        generator.init(RSAKeyGenerationParameters(BigInteger.valueOf(0x10001), SecureRandom(), 2048, 12))
        return BcPGPKeyPair(PublicKeyPacket.VERSION_4, PublicKeyAlgorithmTags.RSA_GENERAL, generator.generateKeyPair(), Date())
    }

    /** A detached, armored signature over [data], as the `.asc` file next to an artifact holds it. */
    fun sign(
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

    /** The public half of [key], armored, as a key server returns it. */
    fun armored(key: PGPKeyPair): ByteArray {
        val bytes = ByteArrayOutputStream()
        ArmoredOutputStream(bytes).use { key.publicKey.encode(it) }
        return bytes.toByteArray()
    }

    fun fingerprint(key: PGPKeyPair): String = key.publicKey.fingerprint.joinToString("") { "%02X".format(it) }
}
