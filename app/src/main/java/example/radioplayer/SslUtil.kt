package com.example.radioplayer

import android.content.Context
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

object SslUtil {

    fun createSocketFactory(context: Context): SSLSocketFactory {
        // 1. Системный TrustManager (как обычно)
        val systemTmf = TrustManagerFactory.getInstance(
            TrustManagerFactory.getDefaultAlgorithm()
        )
        systemTmf.init(null as KeyStore?)
        val systemTm = systemTmf.trustManagers
            .filterIsInstance<X509TrustManager>()
            .first()

        // 2. Ваш TrustManager только с ISRG Root X1
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
        }
        context.resources.openRawResource(R.raw.isrg_root_x1).use { input ->
            val cf = CertificateFactory.getInstance("X.509")
            val cert = cf.generateCertificate(input)
            keyStore.setCertificateEntry("isrg_root_x1", cert)
        }
        val customTmf = TrustManagerFactory.getInstance(
            TrustManagerFactory.getDefaultAlgorithm()
        )
        customTmf.init(keyStore)
        val customTm = customTmf.trustManagers
            .filterIsInstance<X509TrustManager>()
            .first()

        // 3. Составной менеджер: пробуем системный, при неудаче — ваш
        val compositeTm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                // Не используется для клиентских соединений
            }

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                try {
                    systemTm.checkServerTrusted(chain, authType)
                } catch (e: Exception) {
                    // Система не доверяет — пробуем ваш сертификат
                    customTm.checkServerTrusted(chain, authType)
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> {
                return systemTm.acceptedIssuers + customTm.acceptedIssuers
            }
        }

        // 4. Создаём SSLContext с этим одним менеджером
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(compositeTm), null)
        }
        return sslContext.socketFactory
    }
}