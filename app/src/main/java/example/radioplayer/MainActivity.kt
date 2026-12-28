package com.example.radioplayer

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

class MainActivity : AppCompatActivity() {

    private lateinit var timerText: TextView
    private lateinit var stations: MutableList<Station>
    private lateinit var spinner: Spinner
    private lateinit var nowPlayingText: TextView
    private lateinit var coverImage: ImageView
    private lateinit var btnPlay: ImageButton

    private var controller: MediaController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var firstSelection = true
    private var suppressAutoPlay = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        spinner = findViewById(R.id.stationSpinner)
        nowPlayingText = findViewById(R.id.nowPlayingText)
        coverImage = findViewById(R.id.coverImage)
        timerText = findViewById(R.id.timerText)

        stations = StationStore.load(this)
        refreshStations()

        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressAutoPlay) return
                if (firstSelection) { firstSelection = false; return }
                val ctrl = controller ?: return
                if (ctrl.isPlaying && position != RadioService.currentStationIndex) {
                    playStationAt(position)
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnPlay = findViewById(R.id.btnPlay)
        btnPlay.setOnClickListener {
            val ctrl = controller
            if (ctrl == null) {
                Toast.makeText(this, "Подключение...", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (ctrl.isPlaying) {
                ctrl.pause()
            } else if (ctrl.currentMediaItem != null) {
                ctrl.play()
            } else {
                playStationAt(spinner.selectedItemPosition)
            }
        }

        findViewById<ImageButton>(R.id.btnAddStation).setOnClickListener { showAddDialog() }

        findViewById<Button>(R.id.btnTimer15).setOnClickListener { setTimer(15) }
        findViewById<Button>(R.id.btnTimer30).setOnClickListener { setTimer(30) }
        findViewById<Button>(R.id.btnTimer45).setOnClickListener { setTimer(45) }
        findViewById<Button>(R.id.btnTimer60).setOnClickListener { setTimer(60) }
        findViewById<Button>(R.id.btnCancelTimer).setOnClickListener {
            sendTimerAction(RadioService.ACTION_CANCEL_TIMER, 0)
            Toast.makeText(this, "Таймер отменён", Toast.LENGTH_SHORT).show()
            timerText.text = ""
        }
    }

    override fun onStart() {
        super.onStart()
        val sessionToken = SessionToken(this, ComponentName(this, RadioService::class.java))
        val future = MediaController.Builder(this, sessionToken).buildAsync()
        controllerFuture = future
        future.addListener({
            try {
                val ctrl = future.get()
                controller = ctrl
                ctrl.addListener(playerListener)
                updatePlayButton(ctrl.isPlaying)
                updateNowPlaying(ctrl.mediaMetadata)
            } catch (e: Exception) {
                // ignore
            }
        }, MoreExecutors.directExecutor())

        RadioService.onTimerTick = { millis ->
            timerText.text = if (millis > 0) "Таймер: ${formatTime(millis)}" else ""
        }
        timerText.text = if (RadioService.currentRemainingMillis > 0) {
            "Таймер: ${formatTime(RadioService.currentRemainingMillis)}"
        } else ""
    }

    override fun onStop() {
        super.onStop()
        RadioService.onTimerTick = null
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        controllerFuture = null
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updatePlayButton(isPlaying)
        }
        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            updateNowPlaying(mediaMetadata)
        }
    }

    private fun updatePlayButton(playing: Boolean) {
        if (playing) {
            btnPlay.setImageResource(R.drawable.ic_pause)
            btnPlay.contentDescription = "Остановить"
        } else {
            btnPlay.setImageResource(R.drawable.ic_play)
            btnPlay.contentDescription = "Слушать"
        }
    }

    private fun updateNowPlaying(meta: MediaMetadata) {
        val artist = meta.artist?.toString() ?: ""
        val subtitle = meta.subtitle?.toString() ?: ""
        val display = when {
            artist.isNotEmpty() && subtitle.isNotEmpty() -> "$artist — $subtitle"
            subtitle.isNotEmpty() -> subtitle
            artist.isNotEmpty() -> artist
            else -> ""
        }
        nowPlayingText.text = if (display.isEmpty()) "" else "Сейчас играет: $display"
        meta.artworkUri?.let { loadArtworkBitmap(it) }
    }

    private fun loadArtworkBitmap(uri: Uri) {
        val uriStr = uri.toString()
        if (uriStr.startsWith("file://")) {
            val file = File(uri.path!!)
            if (file.exists()) {
                val bmp = BitmapFactory.decodeFile(file.absolutePath)
                if (bmp != null) coverImage.setImageBitmap(bmp)
            }
            return
        }
        Thread {
            try {
                val conn = if (uriStr.startsWith("https://")) {
                    (URL(uriStr).openConnection() as HttpsURLConnection).apply {
                        setSSLSocketFactory(SslUtil.createSocketFactory(applicationContext))
                    }
                } else {
                    URL(uriStr).openConnection() as HttpURLConnection
                }
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                val bmp = BitmapFactory.decodeStream(conn.inputStream)
                if (bmp != null) runOnUiThread { coverImage.setImageBitmap(bmp) }
            } catch (e: Exception) {
                // ignore
            }
        }.start()
    }

    private fun refreshStations() {
        suppressAutoPlay = true
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            stations.map { it.name }
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = adapter
        spinner.post { suppressAutoPlay = false }
    }

    private fun playStationAt(position: Int) {
        if (position < 0 || position >= stations.size) return
        val ctrl = controller ?: return
        val station = stations[position]
        RadioService.currentStationIndex = position

        val logoFile = saveLogoToCache(station.logoResId)
        val initialMetadata = MediaMetadata.Builder()
            .setTitle(station.name)
            .setArtworkUri(Uri.fromFile(logoFile))
            .setExtras(Bundle().apply {
                putString(RadioService.EXTRA_META_URL, station.metaUrl)
            })
            .build()

        val item = MediaItem.Builder()
            .setUri(station.url)
            .setMediaMetadata(initialMetadata)
            .build()

        ctrl.setMediaItem(item)
        ctrl.prepare()
        ctrl.play()
        coverImage.setImageResource(station.logoResId)
        nowPlayingText.text = ""
    }

    private fun saveLogoToCache(resId: Int): File {
        val file = File(cacheDir, "logo_$resId.png")
        if (!file.exists()) {
            val bmp = BitmapFactory.decodeResource(resources, resId)
            file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return file
    }

    private fun sendTimerAction(action: String, minutes: Int) {
        val intent = Intent(this, RadioService::class.java).apply {
            this.action = action
            if (minutes > 0) putExtra(RadioService.EXTRA_TIMER_MINUTES, minutes)
        }
        startService(intent)
    }

    private fun setTimer(minutes: Int) {
        sendTimerAction(RadioService.ACTION_SET_TIMER, minutes)
        Toast.makeText(this, "Таймер на $minutes минут", Toast.LENGTH_SHORT).show()
        timerText.text = "Таймер: ${formatTime(minutes * 60_000L)}"
    }

    private fun showAddDialog() {
        val nameEdit = EditText(this).apply { hint = "Название" }
        val urlEdit = EditText(this).apply { hint = "URL потока (http://...)" }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 16)
            addView(nameEdit)
            addView(urlEdit)
        }

        AlertDialog.Builder(this)
            .setTitle("Добавить станцию")
            .setView(container)
            .setPositiveButton("Добавить") { _, _ ->
                val name = nameEdit.text.toString().trim()
                val url = urlEdit.text.toString().trim()
                if (name.isNotEmpty() && url.isNotEmpty()) {
                    suppressAutoPlay = true
                    stations.add(Station(name, url, R.drawable.logo_default))
                    StationStore.save(this, stations)
                    refreshStations()
                    spinner.setSelection(stations.size - 1)
                    spinner.post { suppressAutoPlay = false }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun formatTime(millis: Long): String {
        val totalSeconds = millis / 1000
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return String.format("%02d:%02d", minutes, seconds)
    }
}