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
        val expired: Boolean get() = !identity.certificate.notAfter.after(Date())
    }

    private val dir = File(context.filesDir, DIR)
    private val prefs get() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The imported ones (by name; those that have expired after the others), then the generated one. */
    fun entries(now: Date = Date()): List<Entry> {
        val imported = dir.listFiles { f -> f.isDirectory && f.name != GENERATED_DIR }.orEmpty()
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }) // as the settings list them (XfCarCert.entries)
            .mapNotNull { load(it) }
        return offerOrder(imported, Entry(GENERATED, generated())) { it.identity.certificate.notAfter.after(now) }
    }

    /** The certificate to offer on the next connection. */
    fun current(): Entry {
        val e = entries()
        return e[turn(prefs.getInt(KEY_INDEX, 0), prefs.getString(KEY_INDEX_OF, null), listId(e), e.size)]
    }

    /** The head unit refused [refused]: the next connection offers the one after it. Returns that one. */
    fun advance(refused: Entry): Entry {
        val e = entries()
        val i = e.indexOfFirst { it.name == refused.name } // -1, removed meanwhile: from the first
        prefs.edit().putInt(KEY_INDEX, i + 1).putString(KEY_INDEX_OF, listId(e)).apply()
        return e[Math.floorMod(i + 1, e.size)]
    }

    /** Tells one list of certificates from another: by what they are, a new one may have an old one's name. */
    private fun listId(e: List<Entry>) =
        e.joinToString(",") { it.identity.certificate.encoded.contentHashCode().toString(16) }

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
            Log.w(TAG, "can't keep the generated certificate: " + e.javaClass.simpleName)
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
        // Not its name nor the exception's text (it may quote the file): the log is shared.
        Log.w(TAG, "can't load ${if (d.name == GENERATED_DIR) "the app's own" else "an imported"} certificate: " + e.javaClass.simpleName)
        null
    }

    companion object {
        /** Shared with the app's XfCarCert (it writes, this reads). */
        const val DIR = "xf-car-certs"
        private const val GENERATED_DIR = "_generated"
        const val GENERATED = "Generated (self-signed)"
        private const val PREFS = "xf_projection_cert"
        private const val KEY_INDEX = "offer_index"
        /** The list ([listId]) that [KEY_INDEX] is a place in. */
        private const val KEY_INDEX_OF = "offer_index_of"
        private const val TAG = "XfPhoneCerts"

        /**
         * What is offered, in turn. An expired one stays before the generated one: a strict car never takes the
         * generated one, while it may still take the expired one (its own clock decides, and not every car looks).
         * After a refusal the next connection offers the next anyway.
         */
        internal fun <T> offerOrder(imported: List<T>, generated: T, valid: (T) -> Boolean): List<T> {
            val (good, expired) = imported.partition(valid)
            return good + expired + generated
        }

        /**
         * Whose turn it is among [size] certificates. The place reached by refusals ([saved]) counts only in the
         * list it was reached in ([savedOf]): after an import, a removal or a new order it starts from the first.
         * Otherwise a new certificate, imported because the car refused the old one, waited behind the old one.
         */
        internal fun turn(saved: Int, savedOf: String?, now: String, size: Int): Int =
            if (savedOf == now) Math.floorMod(saved, size) else 0

        /**
         * Whether the car turned the certificate down, rather than the link dropped. [explicit]: the refusal's
         * CertificateRefusal.explicit, null when there was none. Only hanging up in the handshake can be either:
         * the first time it is taken for a drop, the second time in a row ([hungUpBefore]) for a refusal.
         */
        internal fun refused(explicit: Boolean?, hungUpBefore: Boolean): Boolean =
            explicit != null && (explicit || hungUpBefore)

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
