package com.example.radioplayer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

class RadioService : MediaSessionService() {

    companion object {
        const val CHANNEL_ID = "radio_playback"
        const val ACTION_SET_TIMER = "com.example.radioplayer.SET_TIMER"
        const val ACTION_CANCEL_TIMER = "com.example.radioplayer.CANCEL_TIMER"
        const val EXTRA_TIMER_MINUTES = "timer_minutes"
        const val EXTRA_META_URL = "meta_url"

        var onTimerTick: ((Long) -> Unit)? = null
        var currentRemainingMillis: Long = 0L
        var currentStationIndex: Int = -1
    }

    private var mediaSession: MediaSession? = null
    private var player: ExoPlayer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val metaHandler = Handler(Looper.getMainLooper())
    private var metaRunnable: Runnable? = null
    private var lastMetaUrl: String? = null

    private var sleepTimerDeadline: Long = 0L
    private var sleepTimerRunnable: Runnable? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        val retryPolicy = DefaultLoadErrorHandlingPolicy(15)
        val httpFactory = DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(mapOf("Icy-MetaData" to "1"))
        val mediaSourceFactory = DefaultMediaSourceFactory(this)
            .setDataSourceFactory(httpFactory)
            .setLoadErrorHandlingPolicy(retryPolicy)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(25_000, 40_000, 2_000, 7_000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .build()

        player?.addListener(object : Player.Listener {
            override fun onMetadata(metadata: Metadata) {
                handleMetadata(metadata)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val newMetaUrl = mediaItem?.mediaMetadata?.extras?.getString(EXTRA_META_URL)
                if (newMetaUrl != lastMetaUrl) {
                    lastMetaUrl = newMetaUrl
                    stopMetadataPolling()
                    if (!newMetaUrl.isNullOrEmpty()) {
                        startMetadataPolling(newMetaUrl)
                    }
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_IDLE) {
                    stopMetadataPolling()
                }
            }
        })

        mediaSession = MediaSession.Builder(this, player!!)
            .setBitmapLoader(RadioBitmapLoader(this))
            .build()

        val provider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelId(CHANNEL_ID)
            .build()
        setMediaNotificationProvider(provider)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SET_TIMER -> startSleepTimer(intent.getIntExtra(EXTRA_TIMER_MINUTES, 30))
            ACTION_CANCEL_TIMER -> cancelSleepTimer()
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Радио", NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                setSound(null, null)
                enableVibration(false)
            }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    private fun startMetadataPolling(metaUrl: String) {
        metaRunnable = object : Runnable {
            override fun run() {
                fetchMetadataFromApi(metaUrl)
                metaHandler.postDelayed(this, 7_000)
            }
        }
        metaHandler.post(metaRunnable!!)
    }

    private fun stopMetadataPolling() {
        metaRunnable?.let { metaHandler.removeCallbacks(it) }
        metaRunnable = null
    }

    private fun fetchMetadataFromApi(url: String) {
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
                val coverUrl = current.optString("coverImageUrl600", null)

                mainHandler.post {
                    val p = player ?: return@post
                    val currentItem = p.currentMediaItem ?: return@post
                    val existing = currentItem.mediaMetadata

                    val builder = existing.buildUpon()
                    if (title.isNotEmpty()) {
                        builder.setSubtitle(title)
                        builder.setArtist(artist)
                    }
                    if (!coverUrl.isNullOrEmpty()) {
                        builder.setArtworkUri(Uri.parse(coverUrl))
                    }

                    val newItem = currentItem.buildUpon()
                        .setMediaMetadata(builder.build())
                        .build()
                    p.replaceMediaItem(p.currentMediaItemIndex, newItem)
                }
            } catch (e: Exception) {
                // нет сети или ошибка парсинга — пропускаем цикл
            }
        }.start()
    }

    private fun handleMetadata(metadata: Metadata) {
        for (i in 0 until metadata.length()) {
            val entry = metadata.get(i)
            if (entry is IcyInfo) {
                val icyTitle = entry.title ?: continue
                mainHandler.post {
                    val p = player ?: return@post
                    val currentItem = p.currentMediaItem ?: return@post
                    val existing = currentItem.mediaMetadata
                    if (existing.artist.isNullOrEmpty()) {
                        val newMetadata = existing.buildUpon()
                            .setSubtitle(icyTitle)
                            .build()
                        val newItem = currentItem.buildUpon()
                            .setMediaMetadata(newMetadata)
                            .build()
                        p.replaceMediaItem(p.currentMediaItemIndex, newItem)
                    }
                }
            }
        }
    }

    private fun startSleepTimer(minutes: Int) {
        if (player?.playWhenReady != true) return
        cancelSleepTimer()

        val durationMs = minutes * 60_000L
        currentRemainingMillis = durationMs
        sleepTimerDeadline = SystemClock.elapsedRealtime() + durationMs

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RadioPlayer:SleepTimer")
        wakeLock?.acquire(durationMs + 60_000L)

        sleepTimerRunnable = object : Runnable {
            override fun run() {
                val remaining = sleepTimerDeadline - SystemClock.elapsedRealtime()
                if (remaining <= 0) {
                    finishSleepTimer()
                    return
                }
                currentRemainingMillis = remaining
                mainHandler.post { onTimerTick?.invoke(remaining) }
                mainHandler.postDelayed(this, 1000)
            }
        }
        mainHandler.post(sleepTimerRunnable!!)
    }

    private fun finishSleepTimer() {
        sleepTimerRunnable?.let { mainHandler.removeCallbacks(it) }
        sleepTimerRunnable = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        sleepTimerDeadline = 0L
        currentRemainingMillis = 0L
        mainHandler.post { onTimerTick?.invoke(0L) }
        player?.stop()
    }

    private fun cancelSleepTimer() {
        sleepTimerRunnable?.let { mainHandler.removeCallbacks(it) }
        sleepTimerRunnable = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        sleepTimerDeadline = 0L
        currentRemainingMillis = 0L
        mainHandler.post { onTimerTick?.invoke(0L) }
    }

    override fun onDestroy() {
        cancelSleepTimer()
        stopMetadataPolling()
        mediaSession?.release()
        player?.release()
        mediaSession = null
        player = null
        super.onDestroy()
    }
}