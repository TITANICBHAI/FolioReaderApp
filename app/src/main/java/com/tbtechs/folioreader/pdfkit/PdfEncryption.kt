package com.tbtechs.folioreader.pdfkit

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** What someone who opens a protected PDF with its password may still be stopped from doing. */
data class PdfLimits(val printing: Boolean = true, val copying: Boolean = true, val changing: Boolean = true) {
    /** The /P number of the file: each set bit allows something. */
    val permissions: Int
        get() {
            var bits = RESERVED or ACCESSIBILITY
            if (printing) bits = bits or PRINT or PRINT_FINE
            if (copying) bits = bits or COPY
            if (changing) bits = bits or MODIFY or ANNOTATE or FILL or ASSEMBLE
            return bits
        }

    private companion object {
        const val RESERVED = -0x0F40 // 0xFFFFF0C0: the bits the format says are always set
        const val PRINT = 1 shl 2
        const val MODIFY = 1 shl 3
        const val COPY = 1 shl 4
        const val ANNOTATE = 1 shl 5
        const val FILL = 1 shl 8
        const val ACCESSIBILITY = 1 shl 9
        const val ASSEMBLE = 1 shl 10
        const val PRINT_FINE = 1 shl 11
    }
}

/**
 * Password protection with 256 bit AES, as PDF 2.0 defines it (standard handler, revision 6). Readers since
 * Acrobat X open it. [PdfWriter] encrypts every string and stream with it.
 */
class PdfEncryption private constructor(
    private val fileKey: ByteArray,
    /** The /Encrypt dictionary of the file; itself never encrypted. */
    val dictionary: PdfDictionary,
    private val random: SecureRandom,
) {
    private val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
    private val key = SecretKeySpec(fileKey, "AES")

    /** [plain] as it goes into the file: a fresh starting block, then the encrypted bytes. */
    fun encrypt(plain: ByteArray): ByteArray {
        val start = ByteArray(16).also(random::nextBytes)
        cipher.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(start))
        return start + cipher.doFinal(plain)
    }

    fun randomBytes(count: Int): ByteArray = ByteArray(count).also(random::nextBytes)

    companion object {
        /**
         * [password] opens the file and is held to [limits]; [ownerPassword] would lift them. Passwords count
         * up to 127 bytes of their UTF-8 form.
         */
        fun create(
            password: String,
            ownerPassword: String,
            limits: PdfLimits,
            random: SecureRandom = SecureRandom(),
        ): PdfEncryption {
            fun bytes(count: Int) = ByteArray(count).also(random::nextBytes)

            val user = passwordBytes(password)
            val owner = passwordBytes(ownerPassword)
            val fileKey = bytes(32)

            val userSalts = bytes(16)
            val u = hash(user, userSalts.copyOfRange(0, 8), NONE) + userSalts
            val ue = wrap(hash(user, userSalts.copyOfRange(8, 16), NONE), fileKey)

            val ownerSalts = bytes(16)
            val o = hash(owner, ownerSalts.copyOfRange(0, 8), u) + ownerSalts
            val oe = wrap(hash(owner, ownerSalts.copyOfRange(8, 16), u), fileKey)

            val allowed = limits.permissions
            val block = ByteArray(16)
            for (i in 0 until 4) block[i] = (allowed ushr (8 * i)).toByte()
            for (i in 4 until 8) block[i] = -1
            block[8] = 'T'.code.toByte() // the metadata is encrypted too
            "adb".forEachIndexed { i, letter -> block[9 + i] = letter.code.toByte() }
            bytes(4).copyInto(block, 12)
            val check = Cipher.getInstance("AES/ECB/NoPadding").run {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(fileKey, "AES"))
                doFinal(block)
            }

            val filter = PdfDictionary()
            filter["Type"] = PdfName("CryptFilter")
            filter["CFM"] = PdfName("AESV3")
            filter["AuthEvent"] = PdfName("DocOpen")
            filter["Length"] = PdfNumber(32L)
            val filters = PdfDictionary()
            filters["StdCF"] = filter

            val dictionary = PdfDictionary()
            dictionary["Filter"] = PdfName("Standard")
            dictionary["V"] = PdfNumber(5L)
            dictionary["R"] = PdfNumber(6L)
            dictionary["Length"] = PdfNumber(256L)
            dictionary["CF"] = filters
            dictionary["StmF"] = PdfName("StdCF")
            dictionary["StrF"] = PdfName("StdCF")
            dictionary["P"] = PdfNumber(allowed.toLong())
            dictionary["U"] = PdfString(u, hex = true)
            dictionary["O"] = PdfString(o, hex = true)
            dictionary["UE"] = PdfString(ue, hex = true)
            dictionary["OE"] = PdfString(oe, hex = true)
            dictionary["Perms"] = PdfString(check, hex = true)
            dictionary["EncryptMetadata"] = PdfBoolean(true)
            return PdfEncryption(fileKey, dictionary, random)
        }

        private val NONE = ByteArray(0)

        private fun passwordBytes(password: String): ByteArray {
            val all = password.toByteArray(Charsets.UTF_8)
            return if (all.size > 127) all.copyOf(127) else all
        }

        /** The file key locked with a key made from a password. */
        private fun wrap(key: ByteArray, fileKey: ByteArray): ByteArray =
            Cipher.getInstance("AES/CBC/NoPadding").run {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteArray(16)))
                doFinal(fileKey)
            }

        /** ISO 32000-2, algorithm 2.B: a deliberately slow hash of a password. */
        fun hash(password: ByteArray, salt: ByteArray, userData: ByteArray): ByteArray {
            val sha256 = MessageDigest.getInstance("SHA-256")
            val sha384 = MessageDigest.getInstance("SHA-384")
            val sha512 = MessageDigest.getInstance("SHA-512")
            val aes = Cipher.getInstance("AES/CBC/NoPadding")
            var k = sha256.digest(password + salt + userData)
            var round = 0
            while (true) {
                val unit = password + k + userData
                val input = ByteArray(unit.size * 64)
                for (i in 0 until 64) unit.copyInto(input, i * unit.size)
                aes.init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, 0, 16, "AES"), IvParameterSpec(k, 16, 16))
                val out = aes.doFinal(input)
                var sum = 0
                for (i in 0 until 16) sum += out[i].toInt() and 0xFF
                k = when (sum % 3) {
                    0 -> sha256.digest(out)
                    1 -> sha384.digest(out)
                    else -> sha512.digest(out)
                }
                round++
                if (round >= 64 && (out[out.size - 1].toInt() and 0xFF) <= round - 32) break
            }
            return k.copyOf(32)
        }
    }
}
