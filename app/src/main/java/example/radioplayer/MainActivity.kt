package com.example.radioplayer

import android.app.AlertDialog
import android.content.Intent
import android.widget.ImageButton
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import android.widget.AdapterView
import android.view.View

class MainActivity : AppCompatActivity() {

    private lateinit var timerText: TextView
    private lateinit var stations: MutableList<Station>
    private lateinit var spinner: Spinner
    private lateinit var nowPlayingText: TextView
    private lateinit var coverImage: ImageView
    private lateinit var btnPlay: ImageButton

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
                if (firstSelection) {
                    firstSelection = false
                    return
                }
                if (RadioService.isPlaying && position != RadioService.currentStationIndex) {
                    playSelected()
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnPlay = findViewById(R.id.btnPlay)
        btnPlay.setOnClickListener {
            if (RadioService.isPlaying) sendAction(RadioService.ACTION_STOP)
            else playSelected()
        }

        findViewById<ImageButton>(R.id.btnAddStation).setOnClickListener { showAddDialog() }

        findViewById<Button>(R.id.btnTimer15).setOnClickListener { setTimer(15) }
        findViewById<Button>(R.id.btnTimer30).setOnClickListener { setTimer(30) }
        findViewById<Button>(R.id.btnTimer45).setOnClickListener { setTimer(45) }
        findViewById<Button>(R.id.btnTimer60).setOnClickListener { setTimer(60) }
        findViewById<Button>(R.id.btnCancelTimer).setOnClickListener {
            sendAction(RadioService.ACTION_CANCEL_TIMER)
            Toast.makeText(this, "Таймер отменён", Toast.LENGTH_SHORT).show()
            timerText.text = ""
        }
    }

    override fun onResume() {
        super.onResume()

        RadioService.onPlayStateChanged = { playing ->
            updatePlayButton(playing)
        }

        updatePlayButton(RadioService.isPlaying)

        RadioService.onTrackChanged = { title, artwork ->
            nowPlayingText.text = if (title.isEmpty()) "" else "Сейчас играет: $title"
            if (artwork != null) coverImage.setImageBitmap(artwork)
        }
        RadioService.onTimerTick = { millis ->
            timerText.text = if (millis > 0) "Таймер: ${formatTime(millis)}" else ""
        }
        // восстановить текущее состояние
        if (RadioService.lastTitle.isNotEmpty()) {
            nowPlayingText.text = "Сейчас играет: ${RadioService.lastTitle}"
        }
        if (RadioService.lastArtwork != null) {
            coverImage.setImageBitmap(RadioService.lastArtwork)
        }
        timerText.text = if (RadioService.currentRemainingMillis > 0) {
            "Таймер: ${formatTime(RadioService.currentRemainingMillis)}"
        } else {
            ""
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

    override fun onPause() {
        super.onPause()
        RadioService.onPlayStateChanged = null
        RadioService.onTrackChanged = null
        RadioService.onTimerTick = null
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
        suppressAutoPlay = false
    }

    private fun playSelected() {
        playStationAt(spinner.selectedItemPosition)
    }

    private fun playStationAt(position: Int) {
        if (position < 0 || position >= stations.size) return
        val station = stations[position]
        val intent = Intent(this, RadioService::class.java).apply {
            action = RadioService.ACTION_PLAY
            putExtra(RadioService.EXTRA_STATION_NAME, station.name)
            putExtra(RadioService.EXTRA_STATION_URL, station.url)
            putExtra(RadioService.EXTRA_STATION_LOGO, station.logoResId)
            putExtra(RadioService.EXTRA_STATION_META_URL, station.metaUrl)
            putExtra(RadioService.EXTRA_STATION_INDEX, position)
        }
        ContextCompat.startForegroundService(this, intent)
        coverImage.setImageResource(station.logoResId)
        nowPlayingText.text = ""
    }

    private fun sendAction(action: String) {
        startService(Intent(this, RadioService::class.java).setAction(action))
    }

    private fun setTimer(minutes: Int) {
        val intent = Intent(this, RadioService::class.java).apply {
            action = RadioService.ACTION_SET_TIMER
            putExtra(RadioService.EXTRA_TIMER_MINUTES, minutes)
        }
        startService(intent)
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