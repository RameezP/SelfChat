package selfchat

import android.util.Base64
import org.json.JSONObject
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The same encryption as config.js on the laptop. Layout: 12-byte IV, 16-byte tag, data. */
object Crypto {
    private const val IV = 12
    private const val TAG = 16
    private val random = SecureRandom()

    fun seal(key: ByteArray, label: String, value: JSONObject) = sealBytes(key, label, value.toString().toByteArray())

    fun unseal(key: ByteArray, label: String, data: ByteArray) = JSONObject(String(unsealBytes(key, label, data)))

    fun sealBytes(key: ByteArray, label: String, data: ByteArray): ByteArray {
        val iv = ByteArray(IV).also(random::nextBytes)
        val out = cipher(Cipher.ENCRYPT_MODE, key, iv, label).doFinal(data)
        // Java puts the tag last, Node puts it first.
        val split = out.size - TAG
        return iv + out.copyOfRange(split, out.size) + out.copyOfRange(0, split)
    }

    fun unsealBytes(key: ByteArray, label: String, data: ByteArray): ByteArray {
        require(data.size >= IV + TAG) { "Message too short" }
        val iv = data.copyOfRange(0, IV)
        val tag = data.copyOfRange(IV, IV + TAG)
        val body = data.copyOfRange(IV + TAG, data.size)
        return cipher(Cipher.DECRYPT_MODE, key, iv, label).doFinal(body + tag)
    }

    private fun cipher(mode: Int, key: ByteArray, iv: ByteArray, label: String) =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG * 8, iv))
            updateAAD(label.toByteArray())
        }

    fun newKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC")
        .apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    /** The one-time key both sides can work out while pairing. */
    fun pairingKey(mine: KeyPair, theirs: ByteArray, code: String): ByteArray {
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(theirs))
        val secret = KeyAgreement.getInstance("ECDH").apply {
            init(mine.private)
            doPhase(publicKey, true)
        }.generateSecret()
        return MessageDigest.getInstance("SHA-256").digest(secret + code.toByteArray())
    }

    fun newCode() = "%06d".format(random.nextInt(1_000_000))
    fun toBase64(data: ByteArray): String = Base64.encodeToString(data, Base64.NO_WRAP)
    fun fromBase64(text: String): ByteArray = Base64.decode(text, Base64.DEFAULT)
}
