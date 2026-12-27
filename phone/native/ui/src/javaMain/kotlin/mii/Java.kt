package mii

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The parts that Android shares with the Java that the tests run on. */
abstract class JavaPlatform : Platform {
    override fun pbkdf2(password: String, salt: String, rounds: Int): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(password.toCharArray(), salt.encodeToByteArray(), rounds, 256)).encoded

    override fun seal(text: ByteArray, secret: String): ByteArray {
        val key = MessageDigest.getInstance("SHA-256").digest(secret.encodeToByteArray())
        val lock = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES")) }
        return lock.iv + lock.doFinal(text)
    }

    override suspend fun post(url: String, headers: Map<String, String>, body: String): Reply? = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            connection.doOutput = true
            for ((name, value) in headers) connection.setRequestProperty(name, value)
            connection.outputStream.use { it.write(body.encodeToByteArray()) }
            val status = connection.responseCode
            val stream = if (status < 400) connection.inputStream else connection.errorStream
            Reply(status, stream?.use { it.readBytes().decodeToString() } ?: "")
        } catch (e: IOException) {
            null
        } finally {
            connection.disconnect()
        }
    }
}
