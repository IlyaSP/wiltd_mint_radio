package com.example.radioplayer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.media3.common.util.BitmapLoader
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

class RadioBitmapLoader(private val context: Context) : BitmapLoader {

    override fun supportsMimeType(mimeType: String): Boolean = true

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        try {
            future.set(BitmapFactory.decodeByteArray(data, 0, data.size))
        } catch (e: Exception) {
            future.setException(e)
        }
        return future
    }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        Thread {
            try {
                val url = uri.toString()
                val connection = if (url.startsWith("https://")) {
                    (URL(url).openConnection() as HttpsURLConnection).apply {
                        setSSLSocketFactory(SslUtil.createSocketFactory(context))
                    }
                } else {
                    URL(url).openConnection() as HttpURLConnection
                }
                connection.connectTimeout = 5000
                connection.readTimeout = 5000
                val bitmap = BitmapFactory.decodeStream(connection.inputStream)
                future.set(bitmap)
            } catch (e: Exception) {
                future.setException(e)
            }
        }.start()
        return future
    }
}