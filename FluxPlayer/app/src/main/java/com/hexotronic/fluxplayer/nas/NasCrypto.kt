package com.hexotronic.fluxplayer.nas

import com.hierynomus.security.AEADBlockCipher
import com.hierynomus.security.Cipher
import com.hierynomus.security.DerivationFunction
import com.hierynomus.security.Mac
import com.hierynomus.security.MessageDigest
import com.hierynomus.security.SecurityException
import com.hierynomus.security.SecurityProvider
import com.hierynomus.security.jce.JceSecurityProvider
import java.io.ByteArrayOutputStream
import java.security.MessageDigest as JMessageDigest
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.crypto.Cipher as JCipher

/**
 * Krypto-Bausteine für SMB/NTLM, die Android nicht mitbringt (MD4, AES-CMAC, AES-CCM) – gleiche Verfahren wie
 * am PC (desktop/src/main/nas/crypto.js), aufgebaut auf AES-ECB/CBC/CTR aus der Plattform. So braucht smbj kein
 * BouncyCastle (mehrere MB) und R8 muss nichts per Reflexion Gefundenes behalten.
 */
object NasCrypto {
    /** MD4 (RFC 1320) – nur für den NT-Hash des Passworts */
    fun md4(input: ByteArray): ByteArray {
        val len = input.size
        val padLen = ((len + 8) shr 6) * 64 + 64
        val buf = ByteArray(padLen)
        System.arraycopy(input, 0, buf, 0, len)
        buf[len] = 0x80.toByte()
        val bits = len.toLong() * 8
        for (i in 0 until 8) buf[padLen - 8 + i] = (bits ushr (8 * i)).toByte()
        var a = 0x67452301; var b = 0xefcdab89.toInt(); var c = 0x98badcfe.toInt(); var d = 0x10325476
        val x = IntArray(16)
        fun f(p: Int, q: Int, r: Int) = (p and q) or (p.inv() and r)
        fun g(p: Int, q: Int, r: Int) = (p and q) or (p and r) or (q and r)
        fun h(p: Int, q: Int, r: Int) = p xor q xor r
        var off = 0
        while (off < padLen) {
            for (i in 0 until 16) {
                val o = off + i * 4
                x[i] = (buf[o].toInt() and 255) or ((buf[o + 1].toInt() and 255) shl 8) or ((buf[o + 2].toInt() and 255) shl 16) or ((buf[o + 3].toInt() and 255) shl 24)
            }
            val aa = a; val bb = b; val cc = c; val dd = d
            for (k in intArrayOf(0, 4, 8, 12)) {
                a = Integer.rotateLeft(a + f(b, c, d) + x[k], 3); d = Integer.rotateLeft(d + f(a, b, c) + x[k + 1], 7)
                c = Integer.rotateLeft(c + f(d, a, b) + x[k + 2], 11); b = Integer.rotateLeft(b + f(c, d, a) + x[k + 3], 19)
            }
            for (k in intArrayOf(0, 1, 2, 3)) {
                a = Integer.rotateLeft(a + g(b, c, d) + x[k] + 0x5a827999, 3); d = Integer.rotateLeft(d + g(a, b, c) + x[k + 4] + 0x5a827999, 5)
                c = Integer.rotateLeft(c + g(d, a, b) + x[k + 8] + 0x5a827999, 9); b = Integer.rotateLeft(b + g(c, d, a) + x[k + 12] + 0x5a827999, 13)
            }
            for (k in intArrayOf(0, 2, 1, 3)) {
                a = Integer.rotateLeft(a + h(b, c, d) + x[k] + 0x6ed9eba1, 3); d = Integer.rotateLeft(d + h(a, b, c) + x[k + 8] + 0x6ed9eba1, 9)
                c = Integer.rotateLeft(c + h(d, a, b) + x[k + 4] + 0x6ed9eba1, 11); b = Integer.rotateLeft(b + h(c, d, a) + x[k + 12] + 0x6ed9eba1, 15)
            }
            a += aa; b += bb; c += cc; d += dd
            off += 64
        }
        val out = ByteArray(16)
        for ((i, v) in intArrayOf(a, b, c, d).withIndex()) for (j in 0 until 4) out[i * 4 + j] = (v ushr (8 * j)).toByte()
        return out
    }

    /** RC4-Strom (NTLM-Schlüsselaustausch, 16 Byte) */
    class Rc4(key: ByteArray) {
        private val s = IntArray(256) { it }
        private var i = 0
        private var j = 0
        init {
            var jj = 0
            for (ii in 0 until 256) {
                jj = (jj + s[ii] + (key[ii % key.size].toInt() and 255)) and 255
                val t = s[ii]; s[ii] = s[jj]; s[jj] = t
            }
        }
        fun process(input: ByteArray, inOff: Int, len: Int, out: ByteArray, outOff: Int) {
            for (n in 0 until len) {
                i = (i + 1) and 255; j = (j + s[i]) and 255
                val t = s[i]; s[i] = s[j]; s[j] = t
                out[outOff + n] = (input[inOff + n].toInt() xor s[(s[i] + s[j]) and 255]).toByte()
            }
        }
    }

    private fun aes(key: ByteArray, mode: String, iv: ByteArray? = null): JCipher {
        val c = JCipher.getInstance("AES/$mode/NoPadding")
        if (iv == null) c.init(JCipher.ENCRYPT_MODE, SecretKeySpec(key, "AES")) else c.init(JCipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return c
    }

    private fun dbl(x: ByteArray): ByteArray {
        val o = ByteArray(16)
        for (i in 0 until 16) o[i] = (((x[i].toInt() and 255) shl 1) or (if (i < 15) (x[i + 1].toInt() and 255) ushr 7 else 0)).toByte()
        if (x[0].toInt() and 0x80 != 0) o[15] = (o[15].toInt() xor 0x87).toByte()
        return o
    }

    /** AES-CMAC (RFC 4493) als Strom: SMB-3-Signatur über ganze Pakete (bis 8 MB) ohne Kopie */
    class AesCmac {
        private lateinit var key: ByteArray
        private lateinit var k1: ByteArray
        private lateinit var k2: ByteArray
        private lateinit var cbc: JCipher
        private val pending = ByteArray(16)
        private var pendLen = 0
        private var any = false

        fun init(k: ByteArray) {
            key = k.copyOf()
            val l = aes(key, "ECB").doFinal(ByteArray(16))
            k1 = dbl(l); k2 = dbl(k1)
            reset()
        }

        fun reset() {
            cbc = aes(key, "CBC", ByteArray(16))
            pendLen = 0
            any = false
        }

        fun update(b: ByteArray, off: Int, len: Int) {
            var o = off; var n = len
            if (n > 0) any = true
            while (n > 0) {
                if (pendLen == 16) { cbc.update(pending, 0, 16); pendLen = 0 }
                if (pendLen == 0 && n > 16) {
                    val bulk = ((n - 1) / 16) * 16 // der letzte (volle) Block bleibt für doFinal
                    cbc.update(b, o, bulk)
                    o += bulk; n -= bulk
                    continue
                }
                val take = minOf(16 - pendLen, n)
                System.arraycopy(b, o, pending, pendLen, take)
                pendLen += take; o += take; n -= take
            }
        }

        fun doFinal(): ByteArray {
            val last = ByteArray(16)
            if (any && pendLen == 16) {
                for (i in 0 until 16) last[i] = (pending[i].toInt() xor k1[i].toInt()).toByte()
            } else {
                System.arraycopy(pending, 0, last, 0, pendLen)
                last[pendLen] = 0x80.toByte()
                for (i in 0 until 16) last[i] = (last[i].toInt() xor k2[i].toInt()).toByte()
            }
            val out = cbc.doFinal(last)
            val mac = out.copyOfRange(out.size - 16, out.size)
            reset()
            return mac
        }
    }

    fun cmac(key: ByteArray, msg: ByteArray): ByteArray = AesCmac().run { init(key); update(msg, 0, msg.size); doFinal() }

    /** CBC-MAC + Zählerblöcke für AES-CCM (RFC 3610, M = Tag-Länge, L = 15 - Nonce) */
    private fun ccmMac(key: ByteArray, nonce: ByteArray, aad: ByteArray, data: ByteArray, dataLen: Int, tagLen: Int): ByteArray {
        val l = 15 - nonce.size
        val b0 = ByteArray(16)
        b0[0] = ((if (aad.isNotEmpty()) 0x40 else 0) or (((tagLen - 2) / 2) shl 3) or (l - 1)).toByte()
        System.arraycopy(nonce, 0, b0, 1, nonce.size)
        var n = dataLen.toLong()
        for (i in 0 until l) { b0[15 - i] = (n and 255).toByte(); n = n ushr 8 }
        val c = aes(key, "CBC", ByteArray(16))
        c.update(b0)
        if (aad.isNotEmpty()) {
            val hdr = byteArrayOf((aad.size ushr 8).toByte(), aad.size.toByte()) // AAD < 65280 Byte
            val total = 2 + aad.size
            val padded = ByteArray((total + 15) / 16 * 16)
            System.arraycopy(hdr, 0, padded, 0, 2); System.arraycopy(aad, 0, padded, 2, aad.size)
            c.update(padded)
        }
        val full = dataLen / 16 * 16
        if (full > 0) c.update(data, 0, full)
        val rest = dataLen - full
        val last = if (rest > 0) ByteArray(16).also { System.arraycopy(data, full, it, 0, rest) } else ByteArray(0)
        val out = c.doFinal(last)
        // letzter Chiffreblock = MAC (doFinal liefert ggf. auch noch gepufferte Blöcke)
        return if (out.size >= 16) out.copyOfRange(out.size - 16, out.size) else lastBlockFallback(key, b0, aad, data, dataLen)
    }

    // Nur falls ein Anbieter in doFinal nichts zurückgibt (sollte nicht vorkommen): alles in einem Rutsch
    private fun lastBlockFallback(key: ByteArray, b0: ByteArray, aad: ByteArray, data: ByteArray, dataLen: Int): ByteArray {
        val bo = ByteArrayOutputStream()
        bo.write(b0)
        if (aad.isNotEmpty()) {
            val t = ByteArray((2 + aad.size + 15) / 16 * 16)
            t[0] = (aad.size ushr 8).toByte(); t[1] = aad.size.toByte(); System.arraycopy(aad, 0, t, 2, aad.size); bo.write(t)
        }
        val p = ByteArray((dataLen + 15) / 16 * 16); System.arraycopy(data, 0, p, 0, dataLen); bo.write(p)
        val all = aes(key, "CBC", ByteArray(16)).doFinal(bo.toByteArray())
        return all.copyOfRange(all.size - 16, all.size)
    }

    private fun ctr(key: ByteArray, nonce: ByteArray, counter: Int, data: ByteArray, off: Int, len: Int): ByteArray {
        val iv = ByteArray(16)
        iv[0] = (15 - nonce.size - 1).toByte()
        System.arraycopy(nonce, 0, iv, 1, nonce.size)
        iv[15] = counter.toByte()
        return aes(key, "CTR", iv).doFinal(data, off, len)
    }

    /** AES-CCM verschlüsseln → Chiffretext + Tag */
    fun ccmEncrypt(key: ByteArray, nonce: ByteArray, aad: ByteArray, plain: ByteArray, tagLen: Int = 16): ByteArray {
        val mac = ccmMac(key, nonce, aad, plain, plain.size, tagLen)
        val enc = ctr(key, nonce, 1, plain, 0, plain.size)
        val tag = ctr(key, nonce, 0, mac, 0, 16)
        val out = ByteArray(enc.size + tagLen)
        System.arraycopy(enc, 0, out, 0, enc.size)
        System.arraycopy(tag, 0, out, enc.size, tagLen)
        return out
    }

    /** AES-CCM entschlüsseln (Eingabe: Chiffretext + Tag); falsches Tag → Ausnahme */
    fun ccmDecrypt(key: ByteArray, nonce: ByteArray, aad: ByteArray, input: ByteArray, tagLen: Int = 16): ByteArray {
        require(input.size >= tagLen) { "zu kurz" }
        val n = input.size - tagLen
        val plain = ctr(key, nonce, 1, input, 0, n)
        val mac = ccmMac(key, nonce, aad, plain, n, tagLen)
        val tag = ctr(key, nonce, 0, mac, 0, 16)
        var diff = 0
        for (i in 0 until tagLen) diff = diff or (tag[i].toInt() xor input[n + i].toInt())
        if (diff != 0) throw javax.crypto.AEADBadTagException("Entschlüsselung fehlgeschlagen (Prüfsumme)")
        return plain
    }
}

/** smbj-Krypto: Eigenes für MD4/RC4/AES-CMAC/AES-CCM, alles andere (MD5, SHA, HMAC, GCM, KDF) aus der Plattform */
class FluxSecurityProvider : SecurityProvider {
    private val jce = JceSecurityProvider()

    override fun getDigest(name: String): MessageDigest =
        if (name.equals("MD4", true)) Md4Digest() else jce.getDigest(name)

    override fun getMac(name: String): Mac =
        if (name.equals("AesCmac", true) || name.equals("AESCMAC", true)) CmacMac() else jce.getMac(name)

    override fun getCipher(name: String): Cipher =
        if (name.equals("RC4", true) || name.equals("ARC4", true)) Rc4Cipher() else jce.getCipher(name)

    override fun getAEADBlockCipher(name: String): AEADBlockCipher =
        if (name.startsWith("AES/CCM", true)) CcmCipher() else jce.getAEADBlockCipher(name)

    override fun getDerivationFunction(name: String): DerivationFunction = jce.getDerivationFunction(name)

    private class Md4Digest : MessageDigest {
        private val buf = ByteArrayOutputStream()
        override fun update(b: Byte) { buf.write(b.toInt()) }
        override fun update(bytes: ByteArray) { buf.write(bytes, 0, bytes.size) }
        override fun update(bytes: ByteArray, offset: Int, len: Int) { buf.write(bytes, offset, len) }
        override fun digest(): ByteArray = NasCrypto.md4(buf.toByteArray()).also { buf.reset() }
        override fun reset() { buf.reset() }
        override fun getDigestLength() = 16
    }

    private class CmacMac : Mac {
        private val c = NasCrypto.AesCmac()
        private val one = ByteArray(1)
        override fun init(key: ByteArray) { c.init(key) }
        override fun update(b: Byte) { one[0] = b; c.update(one, 0, 1) }
        override fun update(array: ByteArray) { c.update(array, 0, array.size) }
        override fun update(array: ByteArray, offset: Int, length: Int) { c.update(array, offset, length) }
        override fun doFinal(): ByteArray = c.doFinal()
        override fun reset() { c.reset() }
    }

    private class Rc4Cipher : Cipher {
        private var key = ByteArray(0)
        private var rc4: NasCrypto.Rc4? = null
        override fun init(cryptMode: Cipher.CryptMode, bytes: ByteArray) { key = bytes.copyOf(); rc4 = NasCrypto.Rc4(key) }
        override fun update(input: ByteArray, inOff: Int, bytes: Int, out: ByteArray, outOff: Int): Int {
            (rc4 ?: throw SecurityException("RC4 nicht initialisiert")).process(input, inOff, bytes, out, outOff)
            return bytes
        }
        override fun doFinal(out: ByteArray, outOff: Int) = 0
        override fun reset() { rc4 = NasCrypto.Rc4(key) }
    }

    /** smbj übergibt auch bei CCM einen GCMParameterSpec (Nonce 11 Byte, Tag 128 Bit) */
    private class CcmCipher : AEADBlockCipher {
        private var encrypt = true
        private var key = ByteArray(0)
        private var nonce = ByteArray(0)
        private var tagLen = 16
        private val aad = ByteArrayOutputStream()
        private val data = ByteArrayOutputStream()

        override fun init(cryptMode: Cipher.CryptMode, bytes: ByteArray, spec: GCMParameterSpec) {
            encrypt = cryptMode == Cipher.CryptMode.ENCRYPT
            key = bytes.copyOf(); nonce = spec.iv; tagLen = spec.tLen / 8
            aad.reset(); data.reset()
        }
        override fun updateAAD(a: ByteArray, aadOffset: Int, aadLength: Int) { aad.write(a, aadOffset, aadLength) }
        override fun update(input: ByteArray, inOffset: Int, inLength: Int): ByteArray { data.write(input, inOffset, inLength); return ByteArray(0) }
        override fun doFinal(input: ByteArray, inOffset: Int, inLength: Int): ByteArray {
            data.write(input, inOffset, inLength)
            val all = data.toByteArray(); val a = aad.toByteArray()
            data.reset(); aad.reset()
            return try {
                if (encrypt) NasCrypto.ccmEncrypt(key, nonce, a, all, tagLen) else NasCrypto.ccmDecrypt(key, nonce, a, all, tagLen)
            } catch (e: Exception) { throw SecurityException(e) }
        }
        override fun reset() { aad.reset(); data.reset() }
    }
}

/** Kleine Helfer für Tests/Diagnose */
internal fun sha256(b: ByteArray): ByteArray = JMessageDigest.getInstance("SHA-256").digest(b)
