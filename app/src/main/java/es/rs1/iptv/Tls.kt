package es.rs1.iptv

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Old Android versions do not know the current certificate authorities
 * (Let's Encrypt, Google, Amazon…), and without them many https addresses fail.
 * They are added here to those of the system; verification is still complete.
 */
object Tls {
    private var done = false

    @Synchronized
    fun install(context: Context) {
        if (done) return
        done = true
        if (Build.VERSION.SDK_INT > Build.VERSION_CODES.O) return
        try {
            val store = KeyStore.getInstance(KeyStore.getDefaultType())
            store.load(null, null)
            val pem = context.resources.openRawResource(R.raw.extra_roots).use { it.readBytes() }
            CertificateFactory.getInstance("X.509").generateCertificates(pem.inputStream())
                .forEachIndexed { i, cert -> store.setCertificateEntry("extra$i", cert) }

            val manager = FallbackTrustManager(trustManager(null), trustManager(store))
            val ssl = SSLContext.getInstance("TLS")
            ssl.init(null, arrayOf(manager), null)
            HttpsURLConnection.setDefaultSSLSocketFactory(ssl.socketFactory)
        } catch (_: Exception) {
            // Carry on with the system certificates.
        }
    }

    private fun trustManager(store: KeyStore?): X509TrustManager {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(store)
        return factory.trustManagers.first { it is X509TrustManager } as X509TrustManager
    }

    @SuppressLint("CustomX509TrustManager")
    private class FallbackTrustManager(
        private val system: X509TrustManager,
        private val extra: X509TrustManager,
    ) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
            system.checkClientTrusted(chain, authType)

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            try {
                system.checkServerTrusted(chain, authType)
            } catch (_: CertificateException) {
                extra.checkServerTrusted(chain, authType)
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> =
            system.acceptedIssuers + extra.acceptedIssuers
    }
}
