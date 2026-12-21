package de.scanvault.security

import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Fehler, der den Fingerabdruck des unbekannten Zertifikats mitliefert, damit der Nutzer ihn prüfen kann. */
class UntrustedCertificateException(val sha256: String, val subject: String, cause: Throwable?) :
    CertificateException("Zertifikat nicht vertrauenswürdig: $subject", cause)

object CertUtil {
    fun sha256(cert: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }

    fun systemTrustManager(): X509TrustManager {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as KeyStore?)
        return tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
    }
}

/**
 * Prüft Zertifikate zuerst ganz normal gegen die System-CAs. Nur wenn das scheitert UND das
 * Server-Zertifikat exakt dem vom Nutzer bestätigten Fingerabdruck entspricht, wird es akzeptiert.
 * Es gibt keinen Modus "alles akzeptieren".
 */
class PinningTrustManager(
    private val pinnedSha256: String?,
    private val system: X509TrustManager = CertUtil.systemTrustManager(),
) : X509TrustManager {

    @Volatile var lastSeen: X509Certificate? = null
        private set

    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) =
        system.checkClientTrusted(chain, authType)

    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
        val leaf = chain.firstOrNull() ?: throw CertificateException("Leere Zertifikatskette")
        lastSeen = leaf
        try {
            system.checkServerTrusted(chain, authType)
        } catch (e: CertificateException) {
            val fp = CertUtil.sha256(leaf)
            if (pinnedSha256 != null && fp.equals(pinnedSha256, ignoreCase = true)) {
                leaf.checkValidity()
                return
            }
            throw UntrustedCertificateException(fp, leaf.subjectX500Principal.name, e)
        }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers

    fun isPinned(cert: X509Certificate?): Boolean =
        cert != null && pinnedSha256 != null && CertUtil.sha256(cert).equals(pinnedSha256, true)

    fun socketFactory(): SSLSocketFactory =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@PinningTrustManager), null) }.socketFactory

    /** Standard-Hostnamenprüfung; bei einem explizit gepinnten Zertifikat genügt die exakte Übereinstimmung. */
    fun hostnameVerifier(): HostnameVerifier {
        val default = HttpsURLConnection.getDefaultHostnameVerifier()
        return HostnameVerifier { host: String, session: SSLSession ->
            if (default.verify(host, session)) return@HostnameVerifier true
            val cert = session.peerCertificates.firstOrNull() as? X509Certificate
            isPinned(cert)
        }
    }
}
