package com.glowteddy.retropitchstudio

import android.app.Activity
import android.content.Intent
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class MainActivity : Activity() {
    private val tracks = mutableListOf<Track>()
    private var player: MediaPlayer? = null
    private var equalizer: Equalizer? = null
    private var currentIndex = -1
    private var prepared = false
    private var speed = 1.0f
    private var pitch = 1.0f
    private var duration = 0
    private lateinit var root: LinearLayout
    private lateinit var trackLabel: TextView
    private lateinit var statusLabel: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var timeLabel: TextView
    private lateinit var playButton: Button
    private lateinit var speedLabel: TextView
    private lateinit var pitchLabel: TextView
    private lateinit var libraryBox: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            val p = player
            if (prepared && p != null) {
                try {
                    seekBar.progress = p.currentPosition.coerceAtLeast(0)
                    timeLabel.text = "${clock(p.currentPosition)} / ${clock(duration)}"
                } catch (_: Exception) { }
            }
            handler.postDelayed(this, 500)
        }
    }

    data class Track(val uri: String, val title: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(25, 18, 43)
        window.navigationBarColor = android.graphics.Color.rgb(25, 18, 43)
        loadLibrary()
        buildInterface()
        renderLibrary()
        handler.post(tick)
    }

    private fun buildInterface() {
        val bg = 0xFF171326.toInt()
        val panel = 0xFF28213D.toInt()
        val pink = 0xFFFF78B7.toInt()
        val cream = 0xFFFFE8C7.toInt()
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            setBackgroundColor(bg)
        }
        val scroll = android.widget.ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        setContentView(scroll)

        val header = TextView(this).apply {
            text = "♫  RETRO PITCH STUDIO"
            textSize = 22f
            setTextColor(pink)
            typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(4))
        }
        root.addView(header)
        root.addView(label("A tu música, a tu manera", cream, 14f, Gravity.CENTER))
        root.addView(space(12))

        val mascot = TextView(this).apply {
            text = "ʕ•ᴥ•ʔ  ♪"
            textSize = 42f
            gravity = Gravity.CENTER
            setTextColor(0xFFFFC9DE.toInt())
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(mascot)

        val playerPanel = panel()
        trackLabel = label("Selecciona canciones para comenzar", cream, 17f, Gravity.CENTER)
        playerPanel.addView(trackLabel)
        statusLabel = label("Listo para reproducir", 0xFFBDB3D5.toInt(), 12f, Gravity.CENTER)
        playerPanel.addView(statusLabel)
        seekBar = SeekBar(this).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(pink)
            thumbTintList = android.content.res.ColorStateList.valueOf(cream)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (fromUser && prepared && duration > 0) {
                        val target = duration * value / 1000
                        timeLabel.text = "${clock(target)} / ${clock(duration)}"
                    }
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {
                    if (prepared && duration > 0) player?.seekTo(duration * seekBar.progress / 1000)
                }
            })
        }
        playerPanel.addView(seekBar)
        timeLabel = label("00:00 / 00:00", 0xFFBDB3D5.toInt(), 11f, Gravity.CENTER)
        playerPanel.addView(timeLabel)
        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER; orientation = LinearLayout.HORIZONTAL }
        val prev = button("|◀") { playAt((currentIndex - 1).coerceAtLeast(0)) }
        playButton = button("▶") { togglePlayback() }
        val next = button("▶|") { playAt((currentIndex + 1).coerceAtMost(tracks.lastIndex)) }
        controls.addView(prev); controls.addView(playButton); controls.addView(next)
        playerPanel.addView(controls)
        root.addView(playerPanel)

        root.addView(space(10))
        root.addView(sectionTitle("BIBLIOTECA / COLA"))
        val libraryActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        libraryActions.addView(button("＋ Añadir música", true) { chooseAudio() }, weight())
        libraryActions.addView(button("Vaciar", false) { clearLibrary() }, weight())
        root.addView(libraryActions)
        libraryBox = panel()
        root.addView(libraryBox)

        root.addView(space(10))
        root.addView(sectionTitle("CONTROL DE VELOCIDAD"))
        val speedPanel = panel()
        speedLabel = label("Velocidad: 1.00×", cream, 14f)
        speedPanel.addView(speedLabel)
        speedPanel.addView(slider(50, 200, 100) { value ->
            speed = value / 100f
            speedLabel.text = String.format(Locale.US, "Velocidad: %.2f×", speed)
            applyPlaybackParams()
        })
        root.addView(speedPanel)

        root.addView(space(8))
        root.addView(sectionTitle("TONO / PITCH"))
        val pitchPanel = panel()
        pitchLabel = label(if (Build.VERSION.SDK_INT >= 23) "Tono: 1.00×" else "Tono: requiere Android 6.0 o superior", cream, 14f)
        pitchPanel.addView(pitchLabel)
        pitchPanel.addView(slider(50, 200, 100) { value ->
            pitch = value / 100f
            pitchLabel.text = String.format(Locale.US, "Tono: %.2f×", pitch)
            applyPlaybackParams()
        }.apply { isEnabled = Build.VERSION.SDK_INT >= 23 })
        root.addView(pitchPanel)

        root.addView(space(8))
        root.addView(sectionTitle("ECUALIZADOR"))
        val eqPanel = panel()
        eqPanel.addView(label("Preajustes del ecualizador del dispositivo", cream, 13f))
        val presets = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Normal", "Rock", "Pop", "Jazz", "Clásica").forEachIndexed { index, name ->
            presets.addView(button(name, false) { applyPreset(index) }, weight())
        }
        eqPanel.addView(presets)
        root.addView(eqPanel)
        root.addView(space(14))
        root.addView(label("Sin anuncios · Biblioteca local · Hecho para disfrutar ♪", 0xFF9D91B7.toInt(), 11f, Gravity.CENTER))
        root.addView(space(20))
    }

    private fun panel() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(14), dp(14), dp(14))
        setBackgroundColor(0xFF28213D.toInt())
    }

    private fun label(textValue: String, color: Int, size: Float, gravityValue: Int = Gravity.START) =
        TextView(this).apply {
            text = textValue
            setTextColor(color)
            textSize = size
            gravity = gravityValue
            setPadding(0, dp(5), 0, dp(5))
        }

    private fun sectionTitle(textValue: String) = label(textValue, 0xFFFF78B7.toInt(), 13f)
    private fun space(height: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(height)) }
    private fun weight() = LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }

    private fun button(textValue: String, prominent: Boolean = false, action: () -> Unit) =
        Button(this).apply {
            text = textValue
            textSize = 11f
            isAllCaps = false
            setTextColor(if (prominent) 0xFF24162D.toInt() else 0xFFFFE8C7.toInt())
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(if (prominent) 0xFFFF78B7.toInt() else 0xFF514367.toInt()))
            setOnClickListener { action() }
        }

    private fun slider(min: Int, max: Int, initial: Int, changed: (Int) -> Unit) =
        SeekBar(this).apply {
            this.max = max - min
            progress = initial - min
            progressTintList = android.content.res.ColorStateList.valueOf(0xFFFF78B7.toInt())
            thumbTintList = android.content.res.ColorStateList.valueOf(0xFFFFE8C7.toInt())
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (fromUser) changed(value + min)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }

    private fun chooseAudio() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST_AUDIO)
    }

    @Deprecated("Deprecated by Android; retained for API 21 compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_AUDIO || resultCode != Activity.RESULT_OK || data == null) return
        val picked = mutableListOf<Uri>()
        data.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) picked.add(clip.getItemAt(i).uri)
        } ?: data.data?.let { picked.add(it) }
        picked.forEach { uri ->
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) { }
            val key = uri.toString()
            if (tracks.none { it.uri == key }) tracks.add(Track(key, queryTitle(uri)))
        }
        saveLibrary()
        renderLibrary()
        if (currentIndex < 0 && tracks.isNotEmpty()) playAt(0)
    }

    private fun queryTitle(uri: Uri): String {
        var name = "Pista de audio"
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) name = cursor.getString(0) ?: name
            }
        } catch (_: Exception) { }
        return name.substringBeforeLast('.', name)
    }

    private fun renderLibrary() {
        if (!::libraryBox.isInitialized) return
        libraryBox.removeAllViews()
        if (tracks.isEmpty()) {
            libraryBox.addView(label("Tu biblioteca está vacía. Pulsa «Añadir música».", 0xFFBDB3D5.toInt(), 13f))
            return
        }
        tracks.forEachIndexed { index, track ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val name = label("${index + 1}. ${track.title}", 0xFFFFE8C7.toInt(), 12f)
            name.maxLines = 2
            row.addView(name, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(button("▶") { playAt(index) })
            row.addView(button("×") {
                if (index == currentIndex) stopPlayer()
                tracks.removeAt(index)
                if (currentIndex > index) currentIndex--
                if (currentIndex >= tracks.size) currentIndex = tracks.lastIndex
                saveLibrary(); renderLibrary()
            })
            libraryBox.addView(row)
        }
    }

    private fun playAt(index: Int) {
        if (index !in tracks.indices) return
        stopPlayer()
        currentIndex = index
        prepared = false
        trackLabel.text = tracks[index].title
        statusLabel.text = "Cargando pista…"
        seekBar.progress = 0
        timeLabel.text = "00:00 / 00:00"
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setDataSource(this, Uri.parse(tracks[index].uri))
            mp.setOnPreparedListener { ready ->
                prepared = true
                duration = ready.duration.coerceAtLeast(0)
                seekBar.progress = 0
                ready.start()
                playButton.text = "Ⅱ"
                statusLabel.text = "Reproduciendo"
                attachEqualizer(ready.audioSessionId)
                applyPlaybackParams()
            }
            mp.setOnCompletionListener { playAt(currentIndex + 1) }
            mp.setOnErrorListener { _, _, _ ->
                statusLabel.text = "No se pudo reproducir esta pista"
                prepared = false
                true
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            statusLabel.text = "Error al abrir el audio"
            Toast.makeText(this, "No se pudo abrir este archivo", Toast.LENGTH_SHORT).show()
            stopPlayer()
        }
    }

    private fun togglePlayback() {
        val p = player
        if (p == null) {
            if (tracks.isNotEmpty()) playAt(if (currentIndex >= 0) currentIndex else 0)
            else chooseAudio()
            return
        }
        if (!prepared) return
        try {
            if (p.isPlaying) {
                p.pause(); playButton.text = "▶"; statusLabel.text = "En pausa"
            } else {
                p.start(); playButton.text = "Ⅱ"; statusLabel.text = "Reproduciendo"
            }
        } catch (_: Exception) { }
    }

    private fun applyPlaybackParams() {
        if (Build.VERSION.SDK_INT < 23) return
        val p = player ?: return
        if (!prepared) return
        try {
            p.playbackParams = PlaybackParams().setSpeed(speed).setPitch(pitch)
        } catch (_: Exception) {
            statusLabel.text = "El dispositivo no admite estos parámetros"
        }
    }

    private fun attachEqualizer(sessionId: Int) {
        try {
            equalizer?.release()
            equalizer = Equalizer(0, sessionId).apply { enabled = true }
        } catch (_: Exception) { equalizer = null }
    }

    private fun applyPreset(index: Int) {
        val eq = equalizer
        if (eq == null) {
            Toast.makeText(this, "Inicia una canción para activar el ecualizador", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            if (eq.numberOfPresets > 0) {
                val preset = index.coerceIn(0, eq.numberOfPresets.toInt() - 1)
                eq.usePreset(preset.toShort())
                Toast.makeText(this, "Ecualizador: ${eq.getPresetName(preset.toShort())}", Toast.LENGTH_SHORT).show()
            }
        } catch (_: Exception) {
            Toast.makeText(this, "Preajuste no disponible", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopPlayer() {
        prepared = false
        try { player?.stop() } catch (_: Exception) { }
        try { player?.release() } catch (_: Exception) { }
        player = null
        try { equalizer?.release() } catch (_: Exception) { }
        equalizer = null
        playButtonOrNull("▶")
    }

    private fun playButtonOrNull(value: String) {
        if (::playButton.isInitialized) playButton.text = value
    }

    private fun clearLibrary() {
        stopPlayer()
        tracks.clear()
        currentIndex = -1
        saveLibrary()
        renderLibrary()
        trackLabel.text = "Selecciona canciones para comenzar"
        statusLabel.text = "Biblioteca vacía"
        duration = 0
        seekBar.progress = 0
        timeLabel.text = "00:00 / 00:00"
    }

    private fun saveLibrary() {
        val array = JSONArray()
        tracks.forEach { track ->
            array.put(JSONObject().put("uri", track.uri).put("title", track.title))
        }
        getSharedPreferences("retro_pitch", MODE_PRIVATE).edit().putString("library", array.toString()).apply()
    }

    private fun loadLibrary() {
        val raw = getSharedPreferences("retro_pitch", MODE_PRIVATE).getString("library", null) ?: return
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                tracks.add(Track(item.getString("uri"), item.getString("title")))
            }
        } catch (_: Exception) { tracks.clear() }
    }

    private fun clock(ms: Int): String = String.format(Locale.US, "%02d:%02d", ms / 60000, (ms / 1000) % 60)
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        stopPlayer()
        super.onDestroy()
    }

    companion object { private const val REQUEST_AUDIO = 4102 }
}
