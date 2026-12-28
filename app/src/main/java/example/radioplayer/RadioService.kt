package com.example.radioplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.CountDownTimer
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.metadata.icy.IcyInfo
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.common.util.UnstableApi

class RadioService : Service() {

    companion object {
        const val ACTION_PLAY = "com.example.radioplayer.PLAY"
        const val ACTION_STOP = "com.example.radioplayer.STOP"
        const val ACTION_SET_TIMER = "com.example.radioplayer.SET_TIMER"
        const val ACTION_CANCEL_TIMER = "com.example.radioplayer.CANCEL_TIMER"

        const val EXTRA_STATION_NAME = "station_name"
        const val EXTRA_STATION_URL = "station_url"
        const val EXTRA_STATION_LOGO = "station_logo"
        const val EXTRA_STATION_META_URL = "station_meta_url"
        const val EXTRA_TIMER_MINUTES = "timer_minutes"

        const val CHANNEL_ID = "radio_playback"
        const val NOTIFICATION_ID = 1
        const val EXTRA_STATION_INDEX = "station_index"

        var onTrackChanged: ((String, Bitmap?) -> Unit)? = null
        var onTimerTick: ((Long) -> Unit)? = null
        var isPlaying: Boolean = false
        var onPlayStateChanged: ((Boolean) -> Unit)? = null

        var lastTitle: String = ""
        var lastArtwork: Bitmap? = null

        var currentRemainingMillis: Long = 0L

        var hasApiTitle: Boolean = false

        var currentStationIndex: Int = -1

    }

    private var player: ExoPlayer? = null
    private var sleepTimer: CountDownTimer? = null
    private var stationName: String = ""
    private var stationLogo: Bitmap? = null
    private var currentTitle: String = ""
    private val mainHandler = Handler(Looper.getMainLooper())

    private var stationMetaUrl: String? = null
    private val metaHandler = Handler(Looper.getMainLooper())
    private val metaRunnable = object : Runnable {
        override fun run() {
            fetchMetadataFromApi()
            metaHandler.postDelayed(this, 7_000)
        }
    }

    override fun onCreate() {
        super.onCreate()

        @OptIn(UnstableApi::class)
        val retryPolicy = DefaultLoadErrorHandlingPolicy(15)

        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(mapOf("Icy-MetaData" to "1"))

        val mediaSourceFactory = DefaultMediaSourceFactory(this)
            .setDataSourceFactory(httpDataSourceFactory)
            .setLoadErrorHandlingPolicy(retryPolicy)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                25_000,   // minBufferMs — запас для защиты от обрывов
                40_000,   // maxBufferMs — максимум, дальше не буферизуем
                2_000,    // bufferForPlaybackMs — старт через 2 секунды
                7_000     // bufferForPlaybackAfterRebufferMs — восстановление через 7 секунд после обрыва
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            // .setLoadErrorHandlingPolicy(retryPolicy) — эту строку убираем
            .build()

        player?.addListener(object : Player.Listener {
            override fun onMetadata(metadata: Metadata) {
                handleMetadata(metadata)
            }
        })

        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY -> handlePlay(intent)
            ACTION_STOP -> stopPlayback()
            ACTION_SET_TIMER -> startSleepTimer(intent.getIntExtra(EXTRA_TIMER_MINUTES, 30))
            ACTION_CANCEL_TIMER -> cancelSleepTimer()
        }
        return START_NOT_STICKY
    }

    private fun handlePlay(intent: Intent) {
        val url = intent.getStringExtra(EXTRA_STATION_URL) ?: return
        stationName = intent.getStringExtra(EXTRA_STATION_NAME) ?: ""
        val logoResId = intent.getIntExtra(EXTRA_STATION_LOGO, 0)
        stationLogo = if (logoResId != 0) BitmapFactory.decodeResource(resources, logoResId) else null

        currentTitle = ""
        lastTitle = ""
        lastArtwork = null
        hasApiTitle = false

        stationMetaUrl = intent.getStringExtra(EXTRA_STATION_META_URL)
        currentStationIndex = intent.getIntExtra(EXTRA_STATION_INDEX, -1)

        startForeground(NOTIFICATION_ID, buildNotification("Загрузка...", null))

        player?.apply {
            setMediaItem(MediaItem.fromUri(url))
            prepare()
            playWhenReady = true
        }

        stationMetaUrl?.let {
            metaHandler.removeCallbacks(metaRunnable)
            metaHandler.post(metaRunnable)
        }

        isPlaying = true
        mainHandler.post { onPlayStateChanged?.invoke(true) }

        notifyTrackChanged("", null)
    }

    private fun stopPlayback() {
        lastArtwork = null
        lastTitle = ""
        sleepTimer?.cancel()
        sleepTimer = null
        currentRemainingMillis = 0L
        metaHandler.removeCallbacks(metaRunnable)
        mainHandler.post { onTimerTick?.invoke(0L) }
        isPlaying = false
        mainHandler.post { onPlayStateChanged?.invoke(false) }
        player?.stop()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startSleepTimer(minutes: Int) {
        if (player?.playWhenReady != true) return
        sleepTimer?.cancel()
        currentRemainingMillis = minutes * 60_000L
        sleepTimer = object : CountDownTimer(minutes * 60_000L, 1000) {
            override fun onTick(millisUntilFinished: Long) {
                currentRemainingMillis = millisUntilFinished
                mainHandler.post { onTimerTick?.invoke(millisUntilFinished) }
                updateNotification(currentTitle, null)
            }
            override fun onFinish() {
                currentRemainingMillis = 0L
                mainHandler.post { onTimerTick?.invoke(0L) }
                stopPlayback()
            }
        }.start()
    }

    private fun cancelSleepTimer() {
        sleepTimer?.cancel()
        sleepTimer = null
        currentRemainingMillis = 0L
        mainHandler.post { onTimerTick?.invoke(0L) }
        updateNotification(currentTitle, null)
    }

    private fun handleMetadata(metadata: Metadata) {
        for (i in 0 until metadata.length()) {
            val entry = metadata.get(i)
            if (entry is IcyInfo) {
                val title = entry.title ?: continue
                if (!hasApiTitle) {
                    currentTitle = title
                }
                notifyTrackChanged(currentTitle, lastArtwork)
                updateNotification(currentTitle, lastArtwork)

                val artworkUrl = extractArtworkUrl(title)
                if (artworkUrl != null) loadArtwork(artworkUrl)
            }
        }
    }

    private fun extractArtworkUrl(text: String): String? {
        val regex = Regex("https?://\\S+")
        return regex.find(text)?.value
    }

    private fun loadArtwork(url: String) {
        Thread {
            try {
                val connection = URL(url).openConnection() as HttpsURLConnection
                connection.setSSLSocketFactory(SslUtil.createSocketFactory(applicationContext))
                connection.connectTimeout = 5000
                connection.readTimeout = 5000
                val bitmap = BitmapFactory.decodeStream(connection.inputStream)
                if (bitmap != null) {
                    mainHandler.post {
                        notifyTrackChanged(currentTitle, bitmap)
                        updateNotification(currentTitle, bitmap)
                    }
                }
            } catch (e: Exception) {
                // не удалось загрузить обложку — остаётся логотип станции
            }
        }.start()
    }

    private fun notifyTrackChanged(title: String, artwork: Bitmap?) {
        lastTitle = title
        if (artwork != null) lastArtwork = artwork
        mainHandler.post { onTrackChanged?.invoke(title, artwork) }
    }

    private fun updateNotification(text: String, artwork: Bitmap?) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(text, artwork))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Радио", NotificationManager.IMPORTANCE_LOW
            )
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String, artwork: Bitmap?): Notification {
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, RadioService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val contentText = if (currentRemainingMillis > 0) {
            val timerPart = "Таймер: ${formatTime(currentRemainingMillis)}"
            if (text.isEmpty()) timerPart else "$text • $timerPart"
        } else {
            text
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(stationName.ifEmpty { "Радио" })
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .addAction(0, "Остановить", stopIntent)

        val largeIcon = artwork ?: stationLogo
        if (largeIcon != null) builder.setLargeIcon(largeIcon)

        return builder.build()
    }

    private fun formatTime(millis: Long): String {
        val totalSeconds = millis / 1000
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return String.format("%02d:%02d", minutes, seconds)
    }

    private fun fetchMetadataFromApi() {
        val url = stationMetaUrl ?: return
        Thread {
            try {
                val connection = URL(url).openConnection() as HttpsURLConnection
                connection.setSSLSocketFactory(SslUtil.createSocketFactory(applicationContext))
                connection.connectTimeout = 5000
                connection.readTimeout = 5000
                val response = connection.inputStream.bufferedReader().readText()
                val json = JSONObject(response)
                val current = json.getJSONObject("current")

                val artist = current.optString("artist", "")
                val title = current.optString("title", "")
                val fullTitle = if (artist.isNotEmpty() && title.isNotEmpty()) "$artist — $title" else title

                val coverUrl = current.optString("coverImageUrl600", null)
                if (coverUrl != null) {
                    currentTitle = fullTitle
                    hasApiTitle = true
                    loadArtwork(coverUrl)
                } else {
                    mainHandler.post {
                        notifyTrackChanged(fullTitle, null)
                        updateNotification(fullTitle, null)
                    }
                }
            } catch (e: Exception) {
                // нет сети или ошибка парсинга — пропускаем цикл
            }
        }.start()
    }

    override fun onDestroy() {
        isPlaying = false
        sleepTimer?.cancel()
        metaHandler.removeCallbacks(metaRunnable)
        player?.release()
        player = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}