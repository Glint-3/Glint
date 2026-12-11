package com.osama.xtreamtv

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * fd26 (9 Dec): how two TVs agree on a secret from the 6-digit code without sending anything that
 * gives the code away (SPAKE2 in the 2048-bit group of RFC 3526).
 *
 * Before, both TVs worked out an address from the code and the sending TV asked every device on the
 * Wi-Fi for it: anyone watching could try the million codes against that address in a moment and
 * open the backup. Now each TV sends one number that looks random to everyone else; only a TV that
 * knows the code gets the same secret, and a wrong guess costs a whole try (the receiving TV allows
 * [TRIES]). The backup travels locked with the agreed secret, which has nothing to do with the code.
 */
object TvPairing {

    /** Wrong codes the receiving TV takes before it closes (and asks for a new code). */
    const val TRIES = 3

    private val P = BigInteger(
        "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74020BBEA63B139B22514A08798E3404DD" +
        "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED" +
        "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F" +
        "83655D23DCA3AD961C62F356208552BB9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B" +
        "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF6955817183995497CEA956AE515D2261898FA0510" +
        "15728E5A8AACAA68FFFFFFFFFFFFFFFF", 16)
    private val Q = P.shiftRight(1)
    private val G = BigInteger.valueOf(2)
    private val M = toGroup("glint-pair M")
    private val N = toGroup("glint-pair N")

    private fun sha(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run {
        for (p in parts) { update(BigInteger.valueOf(p.size.toLong()).toByteArray()); update(p) }
        digest()
    }

    /** A group member nobody knows the logarithm of (a hash, squared). */
    private fun toGroup(label: String): BigInteger {
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (bytes.size() < 2048 / 8 + 16) bytes.write(sha(label.toByteArray(), byteArrayOf(i++.toByte())))
        return BigInteger(1, bytes.toByteArray()).mod(P).modPow(G, P)
    }

    private fun weight(kind: String, code: String) = BigInteger(1, sha("glint-pair".toByteArray(), kind.toByteArray(), code.filter { it.isDigit() }.toByteArray())).mod(Q)

    /** A number from the other TV that is a member of the group (and not one of the few that would give the secret away). */
    fun valid(e: BigInteger): Boolean = e > BigInteger.ONE && e < P - BigInteger.ONE && e.modPow(Q, P) == BigInteger.ONE

    fun parse(hex: String): BigInteger? = runCatching { BigInteger(hex.trim(), 16) }.getOrNull()?.takeIf { valid(it) }

    /** One TV's side: [message] goes to the other TV; [keys] with the other's message gives the shared secret. */
    class Party(private val receiver: Boolean, private val kind: String, code: String, random: SecureRandom = SecureRandom()) {
        private val w = weight(kind, code)
        private val own = BigInteger(Q.bitLength() + 64, random).mod(Q - BigInteger.ONE) + BigInteger.ONE
        val message: BigInteger = G.modPow(own, P).multiply((if (receiver) M else N).modPow(w, P)).mod(P)

        /** Null when [other] is not a number a TV could have sent. [nonce]: the receiving TV's one-time name for this send. */
        fun keys(other: BigInteger, nonce: String): Keys? {
            if (!valid(other)) return null
            val unblind = (if (receiver) N else M).modPow(w, P).modInverse(P)
            val k = other.multiply(unblind).mod(P).modPow(own, P)
            val x = if (receiver) message else other
            val y = if (receiver) other else message
            return Keys(sha("glint-pair-v1".toByteArray(), kind.toByteArray(), nonce.toByteArray(), x.toByteArray(), y.toByteArray(), k.toByteArray(), w.toByteArray()))
        }
    }

    class Keys(private val t: ByteArray) {
        private fun tag(label: String): ByteArray = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(t, "HmacSHA256")); doFinal(label.toByteArray()) }
        /** The sending TV shows it knows the code. */
        val senderProof: String get() = hex(tag("sender"))
        /** The receiving TV shows it knows the code. */
        val receiverProof: String get() = hex(tag("receiver"))
        /** What the backup is locked with on the way (digits only: [Backup.Lock.TRANSFER] keeps digits). */
        val fileSecret: String get() = BigInteger(1, tag("file")).toString()

        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    }

    /** Same length, compared in full (a wrong proof says nothing about how close it was). */
    fun same(a: String, b: String): Boolean = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
}
