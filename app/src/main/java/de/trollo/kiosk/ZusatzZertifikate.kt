package de.trollo.kiosk

import android.content.Context
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Android 6 kennt viele neuere Stammzertifikate nicht (z. B. das von GitHub).
 * Hier werden aktuelle Stammzertifikate aus der App (res/raw/zusatz_wurzeln.pem)
 * zusätzlich zu denen des Systems vertraut. Die normale Prüfung bleibt vollständig erhalten.
 */
object ZusatzZertifikate {

    @Volatile
    private var fabrik: SSLSocketFactory? = null

    fun fabrik(context: Context): SSLSocketFactory {
        fabrik?.let { return it }
        val neu = erstellen(context.applicationContext)
        fabrik = neu
        return neu
    }

    private fun erstellen(context: Context): SSLSocketFactory {
        // Vertrauensprüfung des Systems
        val systemTmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        systemTmf.init(null as KeyStore?)
        val system = systemTmf.trustManagers.first { it is X509TrustManager } as X509TrustManager

        // Zusätzliche Stammzertifikate aus der App
        val speicher = KeyStore.getInstance(KeyStore.getDefaultType())
        speicher.load(null, null)
        val cf = CertificateFactory.getInstance("X.509")
        context.resources.openRawResource(R.raw.zusatz_wurzeln).use { eingabe ->
            cf.generateCertificates(eingabe).forEachIndexed { i, zert ->
                speicher.setCertificateEntry("zusatz$i", zert)
            }
        }
        val zusatzTmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        zusatzTmf.init(speicher)
        val zusatz = zusatzTmf.trustManagers.first { it is X509TrustManager } as X509TrustManager

        // Erst System fragen, wenn das ablehnt, die zusätzlichen Stammzertifikate
        val kombiniert = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
                system.checkClientTrusted(chain, authType)

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                try {
                    system.checkServerTrusted(chain, authType)
                } catch (e: CertificateException) {
                    zusatz.checkServerTrusted(chain, authType)
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> =
                system.acceptedIssuers + zusatz.acceptedIssuers
        }

        val ssl = SSLContext.getInstance("TLS")
        ssl.init(null, arrayOf(kombiniert), null)
        return ssl.socketFactory
    }
}
