package me.aap.fermata.projection.cert

import android.content.Context
import android.os.Build
import android.util.Base64
import me.aap.fermata.projection.ProjLog as Log
import net.prototux.aare.aap.PhoneIdentity
import net.prototux.aare.aap.cert.SelfSignedCertificate
import java.io.File
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date

/**
 * The phone certificates offered to head units, in order (after AARE's CertificateStore, GPL-3).
 *
 * Strict head units only accept a phone certificate from a CA they trust; others accept any. The
 * user imports their own (Settings > Car connection > Phone certificate, written by the app's
 * XfCarCert into [DIR]: one folder per certificate with chain.pem and key.pem, PKCS#8). A generated
 * self-signed one always comes last. When a head unit refuses the one offered, the next connection
 * offers the next ([advance]).
 */
class PhoneCertificates(private val context: Context) {

    class Entry(val name: String, val identity: PhoneIdentity) {
        val subject: String get() = identity.certificate.subjectX500Principal.name
    }

    private val dir = File(context.filesDir, DIR)
    private val prefs get() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Imported ones (by name), then the generated one. Expired ones only when all have expired. */
    fun entries(now: Date = Date()): List<Entry> {
        val imported = dir.listFiles { f -> f.isDirectory && f.name != GENERATED_DIR }.orEmpty()
            .sortedBy { it.name }.mapNotNull { load(it) }
        val all = imported + Entry(GENERATED, generated())
        return all.filter { it.identity.certificate.notAfter.after(now) }.ifEmpty { all }
    }

    /** The certificate to offer on the next connection. */
    fun current(): Entry {
        val e = entries()
        return e[Math.floorMod(prefs.getInt(KEY_INDEX, 0), e.size)]
    }

    /** The head unit refused [refused]: the next connection offers the one after it. Returns that one. */
    fun advance(refused: Entry): Entry {
        val e = entries()
        val i = e.indexOfFirst { it.name == refused.name }.coerceAtLeast(0)
        prefs.edit().putInt(KEY_INDEX, i + 1).apply()
        return e[Math.floorMod(i + 1, e.size)]
    }

    @Synchronized
    private fun generated(): PhoneIdentity {
        val d = File(dir, GENERATED_DIR)
        load(d)?.let { return it.identity }
        val g = SelfSignedCertificate.generate("xFermaTube ${Build.MODEL}")
        try {
            d.mkdirs()
            File(d, "chain.pem").writeText(pem("CERTIFICATE", g.certificate.encoded))
            File(d, "key.pem").writeText(pem("PRIVATE KEY", g.keyPair.private.encoded))
        } catch (e: Exception) {
            Log.w(TAG, "can't keep the generated certificate", e)
        }
        return PhoneIdentity(g.certificate, g.keyPair.private)
    }

    private fun load(d: File): Entry? = try {
        if (!File(d, "chain.pem").isFile) null else {
            val chain = File(d, "chain.pem").inputStream().use { s ->
                CertificateFactory.getInstance("X.509").generateCertificates(s).map { it as X509Certificate }
            }
            val key = parsePkcs8(File(d, "key.pem").readText())
            Entry(if (d.name == GENERATED_DIR) GENERATED else d.name, PhoneIdentity(chain.first(), key, chain.drop(1)))
        }
    } catch (e: Exception) {
        Log.w(TAG, "can't load the certificate in ${d.name}", e)
        null
    }

    companion object {
        /** Shared with the app's XfCarCert (it writes, this reads). */
        const val DIR = "xf-car-certs"
        private const val GENERATED_DIR = "_generated"
        const val GENERATED = "Generated (self-signed)"
        private const val PREFS = "xf_projection_cert"
        private const val KEY_INDEX = "offer_index"
        private const val TAG = "XfPhoneCerts"

        fun pem(type: String, der: ByteArray) = "-----BEGIN $type-----\n" +
            Base64.encodeToString(der, Base64.NO_WRAP).chunked(64).joinToString("\n") + "\n-----END $type-----\n"

        fun parsePkcs8(pem: String): PrivateKey {
            val body = pem.lines().filter { !it.startsWith("-----") }.joinToString("")
            val spec = PKCS8EncodedKeySpec(Base64.decode(body, Base64.DEFAULT))
            return runCatching { KeyFactory.getInstance("RSA").generatePrivate(spec) }
                .getOrElse { KeyFactory.getInstance("EC").generatePrivate(spec) }
        }
    }
}
