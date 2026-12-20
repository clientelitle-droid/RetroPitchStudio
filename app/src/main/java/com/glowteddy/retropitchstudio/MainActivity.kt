package com.glowteddy.retropitchstudio

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.ContentUris
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.MediaStore
import android.provider.DocumentsContract
import android.app.AlertDialog
import android.widget.EditText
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
    private val playlists = linkedMapOf<String, MutableList<String>>()
    private val activeQueue = mutableListOf<Track>()
    private val favoriteUris = linkedSetOf<String>()
    private var shuffleEnabled = false
    private var skinIndex = 0
    private var visibleTrackCount = 80
    private val deviceTrackUris = linkedSetOf<String>()
    private val folderLibraries = linkedMapOf<String, MutableList<Track>>()
    private var folderViewPath: String? = null
    private var showFolderCollections = true
    private var selectedFolderTree: String? = null
    private val selectedFolderTrees = linkedSetOf<String>()
    private lateinit var playlistBox: LinearLayout
    private lateinit var eqBandsBox: LinearLayout
    private var player: MediaPlayer? = null
    private var mediaSession: MediaSession? = null
    private val mediaNotificationId = 7301
    private val mediaChannelId = "retro_pitch_playback"

    private var equalizer: Equalizer? = null
    private var currentIndex = -1
    private var prepared = false
    private var speed = 1.0f
    private var pitch = 1.0f
    private var pitchOffsetPercent = 0f
    private var masterTempo = false
    private var pitchRange = 16
    private lateinit var pitchSlider: SeekBar
    private lateinit var pitchRangeButtons: LinearLayout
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
                    seekBar.progress = if (duration > 0) (p.currentPosition * 1000 / duration).coerceIn(0, 1000) else 0
                    timeLabel.text = "${clock(p.currentPosition)} / ${clock(duration)}"
                } catch (_: Exception) { }
            }
            handler.postDelayed(this, 500)
        }
    }

    data class Track(val uri: String, val title: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        player = PlaybackKeepAliveService.activePlayer
        prepared = PlaybackKeepAliveService.activePrepared
        currentIndex = PlaybackKeepAliveService.activeIndex
        activeQueue.clear()
        activeQueue.addAll(PlaybackKeepAliveService.activeQueueSnapshot.map { Track(it.uri, it.title) })
        duration = PlaybackKeepAliveService.activeDuration
        initializeMediaSession()
        window.statusBarColor = android.graphics.Color.rgb(25, 18, 43)
        window.navigationBarColor = android.graphics.Color.rgb(25, 18, 43)
        loadLibrary()
        loadPlaylists()
        loadFavorites()
        loadSettings()
        loadSelectedMusicFolders()
        buildInterface()
        restoreRetainedPlayback()
        renderLibrary()
        renderPlaylists()
        handler.post(tick)
        requestMusicAccess()
        handleMediaIntent(intent)
    }


    private fun handleMediaIntent(intent: Intent?) {
        when (intent?.action) {
            "com.glowteddy.retropitchstudio.MEDIA_PREVIOUS" -> playAt((currentIndex - 1).coerceAtLeast(0))
            "com.glowteddy.retropitchstudio.MEDIA_PLAY_PAUSE" -> togglePlayback()
            "com.glowteddy.retropitchstudio.MEDIA_NEXT" -> playNext()
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleMediaIntent(intent)
    }

    private fun restoreRetainedPlayback() {
        val retained = player ?: return
        if (!prepared) return
        try {
            duration = retained.duration.coerceAtLeast(0)
            if (currentIndex in activeQueue.indices) trackLabel.text = activeQueue[currentIndex].title
            playButton.text = if (retained.isPlaying) "Ⅱ" else "▶"
            statusLabel.text = if (retained.isPlaying) "Reproduciendo" else "En pausa"
            attachEqualizer(retained.audioSessionId)
            applyPlaybackParams()
            publishMediaState()
        } catch (_: Exception) {
            try { retained.release() } catch (_: Exception) { }
            player = null
            prepared = false
            PlaybackKeepAliveService.activePlayer = null
            PlaybackKeepAliveService.activePrepared = false
            PlaybackKeepAliveService.activeDuration = 0
            PlaybackKeepAliveService.activeIndex = -1
            PlaybackKeepAliveService.activeQueueSnapshot = emptyList()
        }
    }

    private fun startPlaybackKeepAlive() {
        val serviceIntent = Intent(this, PlaybackKeepAliveService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent) else startService(serviceIntent)
    }

    private fun stopPlaybackKeepAlive() {
        stopService(Intent(this, PlaybackKeepAliveService::class.java))
    }

    private fun initializeMediaSession() {
        createMediaNotificationChannel()
        mediaSession = MediaSession(this, "RetroPitchStudio").apply {
            setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { if (player == null) togglePlayback() else if (prepared && player?.isPlaying == false) togglePlayback() }
                override fun onPause() { if (prepared && player?.isPlaying == true) togglePlayback() }
                override fun onSkipToNext() { playNext() }
                override fun onSkipToPrevious() { playAt((currentIndex - 1).coerceAtLeast(0)) }
                override fun onSeekTo(pos: Long) {
                    if (prepared && duration > 0) {
                        try { player?.seekTo(pos.coerceIn(0L, duration.toLong()).toInt()) } catch (_: Exception) { }
                        publishMediaState()
                    }
                }
            })
            setSessionActivity(PendingIntent.getActivity(
                this@MainActivity, 7302,
                Intent(this@MainActivity, MainActivity::class.java),
                if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE else PendingIntent.FLAG_UPDATE_CURRENT
            ))
        }
    }

    private fun createMediaNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel(
                mediaChannelId, "Reproducción de música", NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Controles de Retro Pitch Studio" })
        }
    }

    private fun publishMediaState() {
        val session = mediaSession ?: return
        val current = activeQueue.getOrNull(currentIndex)
        val playing = try { prepared && player?.isPlaying == true } catch (_: Exception) { false }
        val actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, current?.title ?: "Retro Pitch Studio")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Retro Pitch Studio")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, duration.toLong().coerceAtLeast(0L))
                .build()
        )
        val position = try { player?.currentPosition?.toLong() ?: 0L } catch (_: Exception) { 0L }
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(actions)
            .setState(
                if (playing) PlaybackState.STATE_PLAYING
                else if (prepared) PlaybackState.STATE_PAUSED
                else PlaybackState.STATE_NONE,
                position,
                if (playing) speed else 0f
            ).build())
        session.isActive = current != null
        if (current == null) {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(mediaNotificationId)
            return
        }
        val openApp = PendingIntent.getActivity(
            this, 7303, Intent(this, MainActivity::class.java),
            if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE else PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = createMediaNotificationBuilder()
        builder
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(current.title)
            .setContentText("Retro Pitch Studio")
            .setContentIntent(openApp)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setOnlyAlertOnce(true)
            .setOngoing(playing)
            .addAction(Notification.Action.Builder(
                android.R.drawable.ic_media_previous, "Anterior",
                mediaActionPendingIntent(7304, "previous")
            ).build())
            .addAction(Notification.Action.Builder(
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (playing) "Pausar" else "Reproducir",
                mediaActionPendingIntent(7305, "play_pause")
            ).build())
            .addAction(Notification.Action.Builder(
                android.R.drawable.ic_media_next, "Siguiente",
                mediaActionPendingIntent(7306, "next")
            ).build())
            .setStyle(Notification.MediaStyle()
                .setMediaSession(session.sessionToken)
                .setShowActionsInCompactView(0, 1, 2))
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(mediaNotificationId, builder.build())
    }

    @Suppress("DEPRECATION")
    private fun createMediaNotificationBuilder(): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, mediaChannelId)
        else Notification.Builder(this)

    private fun mediaActionPendingIntent(requestCode: Int, action: String): PendingIntent {
        // A notification action is a user-initiated activity launch. Sending it
        // directly to the singleTop activity avoids a background BroadcastReceiver
        // trying to start an Activity, which Android may restrict.
        val intent = Intent(this, MainActivity::class.java).apply {
            this.action = "com.glowteddy.retropitchstudio.MEDIA_${action.uppercase(Locale.ROOT)}"
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        return PendingIntent.getActivity(
            this, requestCode, intent,
            if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE else PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun buildInterface() {
        val bg = when (skinIndex) { 1 -> 0xFF1E101C.toInt(); 2 -> 0xFF091821.toInt(); else -> 0xFF100B20.toInt() }
        val panelColor = when (skinIndex) { 1 -> 0xFF382033.toInt(); 2 -> 0xFF142B3A.toInt(); else -> 0xFF211632.toInt() }
        val pink = when (skinIndex) { 1 -> 0xFFFF8FB8.toInt(); 2 -> 0xFF42E6D0.toInt(); else -> 0xFFFF5FA2.toInt() }
        val lavender = when (skinIndex) { 1 -> 0xFFFFC5DF.toInt(); 2 -> 0xFF8EDBFF.toInt(); else -> 0xFFBCA7FF.toInt() }
        val cream = when (skinIndex) { 1 -> 0xFFFFF0E8.toInt(); 2 -> 0xFFE8FAFF.toInt(); else -> 0xFFFFEBD0.toInt() }

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
            setBackgroundColor(bg)
        }
        setContentView(root)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(4), dp(2), dp(12))
        }
        val brand = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brand.addView(label("RETRO PITCH", pink, 24f).apply {
            typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
            letterSpacing = 0.09f
        })
        brand.addView(label("STUDIO  •  YOUR MUSIC SPACE", lavender, 10f))
        header.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(button("◈", false) { chooseSkin() }.apply {
            textSize = 18f
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(panelColor); cornerRadius = dp(14).toFloat()
                setStroke(dp(1), pink)
            }
            setTextColor(cream)
            minWidth = dp(44); minHeight = dp(42)
            contentDescription = "Cambiar skin"
        })
        header.addView(label("♫", cream, 27f, Gravity.CENTER).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF39234F.toInt()); cornerRadius = dp(16).toFloat()
                setStroke(dp(1), 0xFF76518D.toInt())
            }
            setPadding(dp(13), dp(7), dp(13), dp(7))
        })
        root.addView(header)

        val pageHost = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(pageHost, LinearLayout.LayoutParams(-1, 0, 1f))
        val pages = mutableListOf<LinearLayout>()
        fun newPage(): LinearLayout {
            val content = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(2), 0, dp(18))
            }
            val scroll = android.widget.ScrollView(this).apply {
                isFillViewport = true
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(content)
            }
            pageHost.addView(scroll, LinearLayout.LayoutParams(-1, -1))
            pages.add(content)
            return content
        }
        fun pageHeading(parent: LinearLayout, eyebrow: String, heading: String) {
            parent.addView(label(eyebrow.uppercase(Locale.ROOT), pink, 10f).apply { letterSpacing = 0.12f })
            parent.addView(label(heading, cream, 23f).apply {
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(0, 0, 0, dp(12))
            })
        }
        fun styledPanel() = panel().apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(panelColor); cornerRadius = dp(20).toFloat()
                setStroke(dp(1), 0xFF49345E.toInt())
            }
        }

        // HOME: editorial music-player layout with layered artwork and tactile controls.
        val home = newPage()
        home.addView(label("YOUR SOUNDTRACK, YOUR WORLD", pink, 10f).apply {
            letterSpacing = 0.18f
            setPadding(dp(3), dp(8), 0, dp(5))
        })
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(17), dp(18), dp(17), dp(17))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                when (skinIndex) { 1 -> intArrayOf(0xFF9B496E.toInt(), 0xFF563047.toInt(), 0xFF281A2A.toInt()); 2 -> intArrayOf(0xFF167B83.toInt(), 0xFF20506B.toInt(), 0xFF142738.toInt()); else -> intArrayOf(0xFF713C83.toInt(), 0xFF422657.toInt(), 0xFF211832.toInt()) }
            ).apply { cornerRadius = dp(28).toFloat(); setStroke(dp(1), 0xFF9B68AE.toInt()) }
            elevation = dp(7).toFloat()
        }
        val cover = android.widget.FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                when (skinIndex) { 1 -> intArrayOf(0xFFFFB4D2.toInt(), 0xFFE77BAE.toInt(), 0xFF8A477C.toInt()); 2 -> intArrayOf(0xFF6CF2D8.toInt(), 0xFF4A9FD2.toInt(), 0xFF344D91.toInt()); else -> intArrayOf(0xFFFFA5D0.toInt(), 0xFF9B68D2.toInt(), 0xFF4B347E.toInt()) }
            ).apply { cornerRadius = dp(26).toFloat(); setStroke(dp(2), 0xFFFFD7EC.toInt()) }
            elevation = dp(9).toFloat()
        }
        val coverArt = label("♫", 0xFFFFF0FA.toInt(), 86f, Gravity.CENTER).apply {
            typeface = android.graphics.Typeface.create("serif", android.graphics.Typeface.BOLD_ITALIC)
            setShadowLayer(dp(12).toFloat(), 0f, dp(5).toFloat(), 0xAA32184B.toInt())
        }
        cover.addView(coverArt, android.widget.FrameLayout.LayoutParams(-1, -1))
        val mascot = label("ʕ•ᴥ•ʔ", 0xFFFFE4F1.toInt(), 24f, Gravity.CENTER).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(0xFF4B2B68.toInt())
                setStroke(dp(2), 0xFFFFA9D1.toInt())
            }
            elevation = dp(10).toFloat()
        }
        val mascotParams = android.widget.FrameLayout.LayoutParams(dp(68), dp(68), Gravity.BOTTOM or Gravity.END)
        mascotParams.setMargins(0, 0, dp(9), dp(9))
        cover.addView(mascot, mascotParams)
        hero.addView(cover, LinearLayout.LayoutParams(dp(224), dp(224)))
        hero.addView(label("RETRO PITCH STUDIO", 0xFFFFE7F3.toInt(), 10f, Gravity.CENTER).apply {
            letterSpacing = 0.2f
            setPadding(0, dp(15), 0, dp(2))
        })
        hero.addView(label("A little magic in every note", 0xFFE2C9F5.toInt(), 12f, Gravity.CENTER))
        home.addView(hero)
        home.addView(space(18))
        val playerPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(17), dp(18), dp(15))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                when (skinIndex) { 1 -> intArrayOf(0xFF4B2A42.toInt(), 0xFF241522.toInt()); 2 -> intArrayOf(0xFF1C3A4C.toInt(), 0xFF0D1C2A.toInt()); else -> intArrayOf(0xFF2D2043.toInt(), 0xFF191326.toInt()) }
            ).apply { cornerRadius = dp(25).toFloat(); setStroke(dp(1), 0xFF5C426F.toInt()) }
            elevation = dp(4).toFloat()
        }
        val nowPlaying = label("✦  NOW PLAYING  ✦", pink, 10f, Gravity.CENTER).apply { letterSpacing = 0.18f }
        playerPanel.addView(nowPlaying)
        trackLabel = label("Selecciona una canción", cream, 20f, Gravity.CENTER).apply {
            maxLines = 2
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            setPadding(dp(3), dp(8), dp(3), dp(2))
        }
        playerPanel.addView(trackLabel)
        statusLabel = label("LISTO PARA REPRODUCIR", lavender, 10f, Gravity.CENTER).apply { letterSpacing = 0.12f }
        playerPanel.addView(statusLabel)
        val visualizer = label("▂ ▄ ▆ ▃ ▇ ▅ ▂ ▆ ▄ ▇ ▃ ▅ ▂", 0xFFFF86C1.toInt(), 18f, Gravity.CENTER).apply {
            letterSpacing = 0.12f
            setPadding(0, dp(8), 0, dp(1))
        }
        playerPanel.addView(visualizer)
        seekBar = SeekBar(this).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(pink)
            thumbTintList = android.content.res.ColorStateList.valueOf(cream)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0xFF604B72.toInt())
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (fromUser && prepared && duration > 0) timeLabel.text = "${clock(duration * value / 1000)} / ${clock(duration)}"
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {
                    if (prepared && duration > 0) player?.seekTo(duration * seekBar.progress / 1000)
                    publishMediaState()
                }
            })
        }
        playerPanel.addView(seekBar)
        timeLabel = label("00:00  /  00:00", 0xFFC8B9D9.toInt(), 10f, Gravity.CENTER)
        playerPanel.addView(timeLabel)
        val controls = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, dp(5))
        }
        fun roundControl(glyph: String, size: Int, highlighted: Boolean = false, action: () -> Unit): Button {
            return button(glyph, highlighted, action).apply {
                textSize = if (highlighted) 23f else 17f
                background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                    if (highlighted) intArrayOf(0xFFFFA5D0.toInt(), 0xFFFF5FA2.toInt())
                    else intArrayOf(0xFF59436D.toInt(), 0xFF30233F.toInt())
                ).apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setStroke(dp(1), if (highlighted) 0xFFFFD7EC.toInt() else 0xFF806494.toInt())
                }
                elevation = dp(if (highlighted) 8 else 3).toFloat()
                minWidth = 0
                minHeight = 0
                setPadding(0, 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)).apply {
                    setMargins(dp(if (highlighted) 13 else 8), 0, dp(if (highlighted) 13 else 8), 0)
                }
            }
        }
        controls.addView(roundControl("Ⅱ◀", 52) { playAt((currentIndex - 1).coerceAtLeast(0)) })
        playButton = roundControl("▶", 68, true) { togglePlayback() }
        controls.addView(playButton)
        controls.addView(roundControl("▶Ⅰ", 52) { playNext() })
        playerPanel.addView(controls)
        val playbackOptions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val shuffleButton = button(if (shuffleEnabled) "⤨  ALEATORIO ACTIVADO" else "⤨  ALEATORIO DESACTIVADO") {
            shuffleEnabled = !shuffleEnabled
            (playbackOptions.getChildAt(0) as? Button)?.text =
                if (shuffleEnabled) "⤨  ALEATORIO ACTIVADO" else "⤨  ALEATORIO DESACTIVADO"
        }.apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(0xFF3A294E.toInt())
                setStroke(dp(1), 0xFF76558E.toInt())
            }
            setTextColor(0xFFEAD9F7.toInt())
            textSize = 10f
            letterSpacing = 0.05f
        }
        playbackOptions.addView(shuffleButton, LinearLayout.LayoutParams(-1, dp(40)))
        playerPanel.addView(playbackOptions)
        home.addView(playerPanel)
        home.addView(space(13))
        home.addView(label("♫  HECHO PARA ESCUCHAR A TU MANERA  ♫", lavender, 10f, Gravity.CENTER).apply {
            letterSpacing = 0.08f
        })

        // LIBRARY.
        val libraryPage = newPage()
        pageHeading(libraryPage, "Your collection", "Biblioteca")
        libraryPage.addView(label("Tus canciones, listas para sonar.", lavender, 12f))
        val libraryActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        libraryActions.addView(button("↻ Biblioteca del dispositivo", true) { scanDeviceLibrary() }, weight())
        libraryActions.addView(button("＋ Añadir archivos", false) { chooseAudio() }, weight())
        libraryPage.addView(libraryActions)
        val folderActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        folderActions.addView(button("▣ Carpetas de música", true) { showLibrarySettings() }, weight())
        folderActions.addView(button("↻ Reescanear", false) { rescanMusicFolder() }, weight())
        libraryPage.addView(folderActions)
        libraryBox = styledPanel()
        libraryPage.addView(libraryBox)

        // PLAYLISTS.
        val listsPage = newPage()
        pageHeading(listsPage, "Made for your mood", "Tus playlists")
        listsPage.addView(label("Organiza tus canciones por momento y energía.", lavender, 12f))
        listsPage.addView(button("＋ Crear playlist", true) { createPlaylist() },
            LinearLayout.LayoutParams(-1, dp(46)).apply { setMargins(0, dp(10), 0, dp(10)) })
        playlistBox = styledPanel()
        listsPage.addView(playlistBox)

        // SOUND LAB.
        val studio = newPage()
        pageHeading(studio, "Tune every detail", "Sound lab")
        val speedPanel = styledPanel()
        speedLabel = label(String.format(Locale.US, "Velocidad  ·  %.2f×", speed), cream, 14f)
        speedPanel.addView(speedLabel)
        speedPanel.addView(slider(50, 200, (speed * 100).toInt()) { value ->
            speed = value / 100f; saveSettings()
            speedLabel.text = String.format(Locale.US, "Velocidad  ·  %.2f×", speed)
            applyPlaybackParams()
        })
        studio.addView(speedPanel)
        studio.addView(space(12))
        val pitchPanel = styledPanel()
        pitchLabel = label("", cream, 14f)
        pitchPanel.addView(pitchLabel)
        val pitchModes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pitchModes.addView(button("Pitch estándar", !masterTempo) {
            masterTempo = false
            pitchRange = when (pitchRange) { 4 -> 8; 8 -> 16; 12 -> 24; else -> pitchRange }
            pitchOffsetPercent = pitchOffsetPercent.coerceIn(-effectivePitchRange().toFloat(), effectivePitchRange().toFloat())
            updatePitchControls(); saveSettings(); applyPlaybackParams()
        }, weight())
        pitchModes.addView(button("Master Tempo", masterTempo) {
            masterTempo = true
            pitchRange = when (pitchRange) { 8 -> 4; 16 -> 8; 24 -> 12; else -> 8 }
            pitchOffsetPercent = pitchOffsetPercent.coerceIn(-effectivePitchRange().toFloat(), effectivePitchRange().toFloat())
            updatePitchControls(); saveSettings(); applyPlaybackParams()
        }, weight())
        pitchPanel.addView(pitchModes)
        pitchRangeButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pitchPanel.addView(pitchRangeButtons)
        pitchSlider = slider(-240, 240, (pitchOffsetPercent * 10f).toInt()) { value ->
            pitchOffsetPercent = (value / 10f).coerceIn(-effectivePitchRange().toFloat(), effectivePitchRange().toFloat())
            updatePitchControls(); saveSettings(); applyPlaybackParams()
        }.apply { isEnabled = Build.VERSION.SDK_INT >= 23 }
        pitchPanel.addView(pitchSlider)
        pitchPanel.addView(button("↺ Restablecer pitch", false) {
            masterTempo = false; pitchRange = 16; pitchOffsetPercent = 0f
            updatePitchControls(); saveSettings(); applyPlaybackParams()
        })
        pitchPanel.addView(label("El tono se mantiene fijo durante la reproducción. En Master Tempo la velocidad no altera la tonalidad.", lavender, 11f))
        studio.addView(pitchPanel)
        updatePitchControls()
        studio.addView(space(12))
        val eqPanel = styledPanel()
        eqPanel.addView(label("Perfiles y ajuste manual de frecuencias", lavender, 12f))
        val presets = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Normal", "Rock", "Pop", "Jazz", "Clásica").forEachIndexed { index, name ->
            presets.addView(button(name, false) { applyPreset(index) }, weight())
        }
        eqPanel.addView(presets)
        eqBandsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        eqPanel.addView(eqBandsBox)
        studio.addView(eqPanel)

        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(3))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF1B142A.toInt()); cornerRadius = dp(18).toFloat()
                setStroke(dp(1), 0xFF49345E.toInt())
            }
        }
        val navButtons = mutableListOf<Button>()
        val labels = listOf("⌂\nInicio", "♫\nMúsica", "▤\nListas", "☼\nStudio")
        fun selectPage(index: Int) {
            // The Música tab doubles as the folder-list return action. This
            // removes the in-list back button while keeping folder navigation.
            if (index == 1 && folderViewPath != null) {
                folderViewPath = null
                renderLibrary()
            }
            pages.forEachIndexed { i, page ->
                val scroll = pageHost.getChildAt(i)
                scroll.visibility = if (i == index) View.VISIBLE else View.GONE
            }
            navButtons.forEachIndexed { i, button ->
                val selected = i == index
                button.setTextColor(if (selected) 0xFF24162D.toInt() else 0xFFD7C9E8.toInt())
                button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(if (selected) pink else 0xFF30243F.toInt()))
            }
        }
        labels.forEachIndexed { index, title ->
            val navButton = button(title, index == 0) { selectPage(index) }.apply {
                textSize = 10f
                minHeight = dp(52)
                setPadding(dp(2), dp(3), dp(2), dp(3))
            }
            navButtons.add(navButton)
            nav.addView(navButton, LinearLayout.LayoutParams(0, dp(56), 1f).apply {
                setMargins(dp(3), 0, dp(3), 0)
            })
        }
        root.addView(nav, LinearLayout.LayoutParams(-1, dp(64)).apply { setMargins(0, dp(8), 0, 0) })
        selectPage(0)
        if (player?.isPlaying == true) playButton.text = "Ⅱ"
    }

    private fun chooseSkin() {
        val names = arrayOf("Dream Pop · Original", "Sakura Night · Rosa", "Neon Arcade · Cian")
        AlertDialog.Builder(this).setTitle("Elige tu skin")
            .setSingleChoiceItems(names, skinIndex) { dialog, which ->
                skinIndex = which
                getSharedPreferences("retro_pitch", MODE_PRIVATE).edit().putInt("skin", skinIndex).apply()
                dialog.dismiss()
                buildInterface()
                renderLibrary()
                renderPlaylists()
                statusLabel.text = "Skin: ${names[skinIndex]}"
            }.setNegativeButton("Cerrar", null).show()
    }

    private fun musicReadPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun hasMusicReadPermission(): Boolean =
        Build.VERSION.SDK_INT < 23 ||
            checkSelfPermission(musicReadPermission()) == PackageManager.PERMISSION_GRANTED

    private fun requestMusicAccess() {
        if (hasMusicReadPermission()) {
            scanDeviceLibrary()
        } else {
            requestPermissions(arrayOf(musicReadPermission()), REQUEST_MUSIC_PERMISSION)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MUSIC_PERMISSION) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) scanDeviceLibrary()
            else if (::statusLabel.isInitialized) {
                statusLabel.text = "Permite el acceso a audio para cargar la biblioteca del dispositivo"
                Toast.makeText(this, "Sin permiso no se puede leer la música del dispositivo", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun scanDeviceLibrary() {
        if (!hasMusicReadPermission()) {
            requestMusicAccess(); return
        }
        if (::statusLabel.isInitialized) statusLabel.text = "Cargando biblioteca musical del dispositivo…"
        Thread {
            val found = linkedMapOf<String, Track>()
            val deviceFolders = linkedMapOf<String, MutableList<Track>>()
            val sources = listOf(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
            for (source in sources) {
                try {
                    val projection = mutableListOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.BUCKET_DISPLAY_NAME,
                        MediaStore.Audio.Media.DATA
                    )
                    if (Build.VERSION.SDK_INT >= 29) projection.add(MediaStore.Audio.Media.RELATIVE_PATH)
                    contentResolver.query(source, projection.toTypedArray(), MediaStore.Audio.Media.IS_MUSIC + " != 0", null, MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC")?.use { cursor ->
                        val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                        val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                        val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                        val bucketCol = cursor.getColumnIndex(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME)
                        val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                        val relativeCol = if (Build.VERSION.SDK_INT >= 29) cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH) else -1
                        while (cursor.moveToNext()) {
                            val id = cursor.getLong(idCol)
                            val title = cursor.getString(titleCol) ?: cursor.getString(nameCol) ?: "Pista de audio"
                            val uri = ContentUris.withAppendedId(source, id).toString()
                            found[uri] = Track(uri, title)
                            val relativePath = if (relativeCol >= 0) cursor.getString(relativeCol)?.trimEnd('/') else null
                            val legacyPath = if (dataCol >= 0) cursor.getString(dataCol)?.substringBeforeLast('/', "") else null
                            val bucket = if (bucketCol >= 0) cursor.getString(bucketCol) else null
                            val folder = relativePath?.takeIf { it.isNotBlank() }
                                ?: legacyPath?.takeIf { it.isNotBlank() }
                                ?: bucket?.takeIf { it.isNotBlank() }
                                ?: "Carpeta no identificada"
                            deviceFolders.getOrPut(folder) { mutableListOf() }.add(Track(uri, title))
                        }
                    }
                } catch (_: SecurityException) {
                } catch (_: Exception) {
                }
            }
            handler.post {
                var added = 0
                found.values.forEach { track ->
                    deviceTrackUris.add(track.uri)
                    if (tracks.none { it.uri == track.uri }) { tracks.add(track); added++ }
                }
                folderLibraries.clear()
                deviceFolders.forEach { (folder, items) -> folderLibraries[folder] = items }
                showFolderCollections = true
                folderViewPath = null
                renderLibrary()
                statusLabel.text = if (found.isEmpty()) "No se encontraron canciones en el dispositivo" else "Biblioteca lista · ${tracks.size} canciones · $added nuevas"
                Toast.makeText(this, "Biblioteca actualizada: ${tracks.size} canciones", Toast.LENGTH_SHORT).show()
            }
        }.start()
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
        if (resultCode != Activity.RESULT_OK || data == null) return
        if (requestCode == REQUEST_FOLDER) {
            val tree = data.data ?: return
            try { contentResolver.takePersistableUriPermission(tree, data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)) } catch (_: Exception) { }
            selectedFolderTree = tree.toString()
            selectedFolderTrees.add(selectedFolderTree!!)
            saveSelectedMusicFolders()
            rescanMusicFolder()
            return
        }
        if (requestCode != REQUEST_AUDIO) return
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
        if (currentIndex < 0 && tracks.isNotEmpty()) playLibraryAt(0)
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
        libraryBox.addView(button(if (showFolderCollections) "☷ Cambiar a playlist personalizada" else "▣ Volver a carpetas de música", false) {
            showFolderCollections = !showFolderCollections
            folderViewPath = null
            renderLibrary()
        })
        if (showFolderCollections) {
            val opened = folderViewPath
            if (opened != null) {
                libraryBox.addView(label(opened.substringAfter("||").substringAfter("||"), 0xFFFFE8C7.toInt(), 15f))
                val folderTracks = folderLibraries[opened].orEmpty()
                folderTracks.forEachIndexed { index, track ->
                    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    row.addView(label("${index + 1}. ${track.title}", 0xFFFFE8C7.toInt(), 12f), LinearLayout.LayoutParams(0, -2, 1f))
                    row.addView(button("▶") { activeQueue.clear(); activeQueue.addAll(folderTracks); playAt(index) })
                    libraryBox.addView(row)
                }
                if (folderTracks.isNotEmpty()) libraryBox.addView(button("▶ Reproducir esta carpeta", true) {
                    activeQueue.clear(); activeQueue.addAll(folderTracks); playAt(0)
                })
                return
            }
            if (folderLibraries.isEmpty()) {
                libraryBox.addView(label("Todavía no se han detectado carpetas. Pulsa «Biblioteca del dispositivo» o «Carpetas de música» para escanear.", 0xFFBDB3D5.toInt(), 13f))
                return
            }
            val internalFolders = folderLibraries.filterKeys { it.contains("emulated", true) || it.contains("internal", true) }
            val sdFolders = folderLibraries.filterKeys { it.contains("SD", true) || it.contains("external", true) || it.contains("XXXX", true) }
            val otherFolders = folderLibraries.filterKeys { it !in internalFolders.keys && it !in sdFolders.keys }
            fun folderSection(title: String, entries: Map<String, MutableList<Track>>) {
                if (entries.isEmpty()) return
                libraryBox.addView(label(title, 0xFFFF86C1.toInt(), 17f).apply {
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
                    setPadding(dp(8), dp(15), dp(4), dp(7))
                })
                entries.forEach { (folderPath, items) ->
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(14), dp(12), dp(12), dp(12))
                        background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(0xFF292333.toInt()); cornerRadius = dp(22).toFloat()
                            setStroke(dp(1), 0xFF493A5C.toInt())
                        }
                        elevation = dp(2).toFloat()
                    }
                    val folderIcon = label("▰", 0xFF79B9FF.toInt(), 36f, Gravity.CENTER).apply {
                        background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(0xFF203B60.toInt()); cornerRadius = dp(16).toFloat()
                        }
                    }
                    card.addView(folderIcon, LinearLayout.LayoutParams(dp(66), dp(66)))
                    val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(6), 0) }
                    val visibleFolderPath = folderPath.substringAfter("||").substringAfter("||")
                    val shortName = visibleFolderPath.substringAfterLast(" / ").substringAfterLast("/")
                    details.addView(label(shortName, 0xFFFFEBD0.toInt(), 15f).apply {
                        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
                        maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    items.take(2).forEach { sample ->
                        details.addView(label("♫  ${sample.title}", 0xFFBDB3D5.toInt(), 11f).apply {
                            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                        })
                    }
                    details.addView(label("${items.size} canciones", 0xFF9E91B5.toInt(), 10f))
                    card.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
                    card.setOnClickListener { folderViewPath = folderPath; renderLibrary() }
                    card.setOnLongClickListener {
                        activeQueue.clear(); activeQueue.addAll(items); playAt(0); true
                    }
                    libraryBox.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
                        setMargins(dp(3), dp(5), dp(3), dp(7))
                    })
                }
            }
            folderSection("Almacenamiento interno", internalFolders)
            folderSection("Tarjeta SD", sdFolders)
            folderSection("Otras ubicaciones", otherFolders)
            libraryBox.addView(label("Toca una carpeta para abrirla · Mantén pulsado para reproducirla", 0xFF9E91B5.toInt(), 10f, Gravity.CENTER))
            return
        }
        if (tracks.isEmpty()) {
            libraryBox.addView(label("Tu biblioteca está vacía. Pulsa «Añadir música».", 0xFFBDB3D5.toInt(), 13f))
            return
        }
        val end = minOf(tracks.size, visibleTrackCount)
        tracks.forEachIndexed { index, track ->
            if (index >= end) return@forEachIndexed
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val name = label("${index + 1}. ${track.title}", 0xFFFFE8C7.toInt(), 12f)
            name.maxLines = 2
            row.addView(name, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(button("▶") { playLibraryAt(index) })
            row.addView(button("×") {
                if (index == currentIndex) stopPlayer()
                tracks.removeAt(index)
                if (currentIndex > index) currentIndex--
                if (currentIndex >= tracks.size) currentIndex = tracks.lastIndex
                saveLibrary(); renderLibrary()
            })
            libraryBox.addView(row)
        }
        if (end < tracks.size) {
            libraryBox.addView(button("Mostrar más canciones · ${tracks.size - end} restantes", false) {
                visibleTrackCount = minOf(tracks.size, visibleTrackCount + 80)
                renderLibrary()
            })
        }
    }

    private fun playLibraryAt(index: Int) {
        activeQueue.clear()
        activeQueue.addAll(tracks)
        playAt(index)
    }

    private fun playAt(index: Int) {
        if (index !in activeQueue.indices) return
        stopPlayer()
        currentIndex = index
        prepared = false
        trackLabel.text = activeQueue[index].title
        statusLabel.text = "Cargando pista…"
        seekBar.progress = 0
        timeLabel.text = "00:00 / 00:00"
        val mp = MediaPlayer()
        player = mp
        PlaybackKeepAliveService.activePlayer = mp
        PlaybackKeepAliveService.activePrepared = false
        PlaybackKeepAliveService.activeIndex = currentIndex
        PlaybackKeepAliveService.activeQueueSnapshot = activeQueue.map {
            PlaybackKeepAliveService.TrackSnapshot(it.uri, it.title)
        }
        try {
            // Keep the CPU awake while audio is playing. Without this, some
            // devices can suspend playback after the screen turns off.
            mp.setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
            mp.setDataSource(this, Uri.parse(activeQueue[index].uri))
            mp.setOnPreparedListener { ready ->
                prepared = true
                PlaybackKeepAliveService.activePrepared = true
                duration = ready.duration.coerceAtLeast(0)
                PlaybackKeepAliveService.activeDuration = duration
                seekBar.progress = 0
                ready.start()
                playButton.text = "Ⅱ"
                statusLabel.text = "Reproduciendo"
                attachEqualizer(ready.audioSessionId)
                applyPlaybackParams()
                publishMediaState()
            }
            mp.setOnCompletionListener {
                if (activeQueue.isNotEmpty() && (shuffleEnabled || currentIndex + 1 < activeQueue.size)) {
                    playNext()
                } else {
                    finishQueuePlayback()
                }
            }
            mp.setOnErrorListener { failedPlayer, _, _ ->
                try { failedPlayer.reset() } catch (_: Exception) { }
                try { failedPlayer.release() } catch (_: Exception) { }
                if (player === failedPlayer) player = null
                if (PlaybackKeepAliveService.activePlayer === failedPlayer) {
                    PlaybackKeepAliveService.activePlayer = null
                    PlaybackKeepAliveService.activePrepared = false
                    PlaybackKeepAliveService.activeDuration = 0
                    PlaybackKeepAliveService.activeIndex = -1
                    PlaybackKeepAliveService.activeQueueSnapshot = emptyList()
                }
                prepared = false
                stopPlaybackKeepAlive()
                statusLabel.text = "No se pudo reproducir esta pista"
                playButtonOrNull("▶")
                publishMediaState()
                true
            }
            startPlaybackKeepAlive()
            publishMediaState()
            mp.prepareAsync()
        } catch (e: Exception) {
            stopPlaybackKeepAlive()
            statusLabel.text = "Error al abrir el audio"
            Toast.makeText(this, "No se pudo abrir este archivo", Toast.LENGTH_SHORT).show()
            stopPlayer()
        }
    }

    private fun playNext() {
        if (activeQueue.isEmpty()) return
        val next = if (shuffleEnabled && activeQueue.size > 1) {
            (activeQueue.indices.filter { it != currentIndex }).random()
        } else currentIndex + 1
        if (next in activeQueue.indices) playAt(next) else finishQueuePlayback()
    }

    /**
     * Keep the final track selected and the player ready at its beginning.
     * MediaPlayer can be started again from PlaybackCompleted after seekTo(0),
     * so the main play control remains responsive instead of being stranded
     * in a non-prepared state.
     */
    private fun finishQueuePlayback() {
        val p = player
        if (p != null && prepared) {
            try { p.seekTo(0) } catch (_: Exception) { }
        }
        if (::seekBar.isInitialized) seekBar.progress = 0
        if (::timeLabel.isInitialized) timeLabel.text = "00:00 / ${clock(duration)}"
        playButtonOrNull("▶")
        statusLabelOrNull("Carpeta finalizada · última pista detenida")
        stopPlaybackKeepAlive()
        publishMediaState()
    }

    private fun statusLabelOrNull(value: String) {
        if (::statusLabel.isInitialized) statusLabel.text = value
    }

    private fun toggleFavorite(track: Track) {
        if (!favoriteUris.add(track.uri)) favoriteUris.remove(track.uri)
        saveFavorites()
        renderLibrary()
    }

    private fun saveFavorites() {
        getSharedPreferences("retro_pitch", MODE_PRIVATE).edit()
            .putString("favorites", JSONArray(favoriteUris.toList()).toString()).apply()
    }

    private fun loadFavorites() {
        try {
            val raw = getSharedPreferences("retro_pitch", MODE_PRIVATE).getString("favorites", null) ?: return
            val values = JSONArray(raw)
            for (i in 0 until values.length()) favoriteUris.add(values.getString(i))
        } catch (_: Exception) { favoriteUris.clear() }
    }

    private fun togglePlayback() {
        val p = player
        if (p == null) {
            if (activeQueue.isNotEmpty()) playAt(if (currentIndex >= 0) currentIndex else 0) else if (tracks.isNotEmpty()) playLibraryAt(0)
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
            publishMediaState()
        } catch (_: Exception) { }
    }

    private fun applyPlaybackParams() {
        if (Build.VERSION.SDK_INT < 23) return
        val p = player ?: return
        if (!prepared) return
        try {
            val pitchFactor = 1f + pitchOffsetPercent / 100f
            val playbackPitch = if (masterTempo) (pitchFactor / speed).coerceIn(0.5f, 2.0f) else pitchFactor.coerceIn(0.5f, 2.0f)
            p.playbackParams = PlaybackParams().setSpeed(speed).setPitch(playbackPitch)
        } catch (_: Exception) {
            statusLabel.text = "El dispositivo no admite estos parámetros"
        }
    }

    private fun attachEqualizer(sessionId: Int) {
        try {
            equalizer?.release()
            equalizer = Equalizer(0, sessionId).apply { enabled = true }
            restoreEqualizerBands(equalizer!!)
            renderEqualizerBands()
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
                saveEqualizerBands(eq)
                renderEqualizerBands()
                Toast.makeText(this, "Ecualizador: ${eq.getPresetName(preset.toShort())}", Toast.LENGTH_SHORT).show()
            }
        } catch (_: Exception) {
            Toast.makeText(this, "Preajuste no disponible", Toast.LENGTH_SHORT).show()
        }
    }



    private fun saveEqualizerBands(eq: Equalizer) {
        try {
            val values = JSONArray()
            for (band in 0 until eq.numberOfBands.toInt()) values.put(eq.getBandLevel(band.toShort()).toInt())
            getSharedPreferences("retro_pitch", MODE_PRIVATE).edit().putString("eq_levels", values.toString()).apply()
        } catch (_: Exception) { }
    }

    private fun restoreEqualizerBands(eq: Equalizer) {
        try {
            val raw = getSharedPreferences("retro_pitch", MODE_PRIVATE).getString("eq_levels", null) ?: return
            val values = JSONArray(raw)
            if (values.length() != eq.numberOfBands.toInt()) return
            val range = eq.bandLevelRange
            for (band in 0 until eq.numberOfBands.toInt()) {
                val level = values.getInt(band).coerceIn(range[0].toInt(), range[1].toInt())
                eq.setBandLevel(band.toShort(), level.toShort())
            }
        } catch (_: Exception) { }
    }

    private fun renderEqualizerBands() {
        if (!::eqBandsBox.isInitialized) return
        eqBandsBox.removeAllViews()
        val eq = equalizer ?: return
        try {
            val range = eq.bandLevelRange
            val minLevel = range[0].toInt()
            val maxLevel = range[1].toInt()
            for (band in 0 until eq.numberOfBands.toInt()) {
                val bandId = band.toShort()
                val hz = eq.getCenterFreq(bandId) / 1000
                val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                row.addView(label("${hz} Hz", 0xFFFFE8C7.toInt(), 11f))
                val bar = SeekBar(this).apply {
                    max = 100
                    val current = eq.getBandLevel(bandId).toInt()
                    progress = ((current - minLevel) * 100 / (maxLevel - minLevel).coerceAtLeast(1)).coerceIn(0, 100)
                    progressTintList = android.content.res.ColorStateList.valueOf(0xFFFF78B7.toInt())
                    thumbTintList = android.content.res.ColorStateList.valueOf(0xFFFFE8C7.toInt())
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean) {
                            if (fromUser) try {
                                val level = minLevel + (maxLevel - minLevel) * value / 100
                                eq.setBandLevel(bandId, level.toShort())
                                saveEqualizerBands(eq)
                            } catch (_: Exception) { }
                        }
                        override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                        override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                    })
                }
                row.addView(bar)
                eqBandsBox.addView(row)
            }
        } catch (_: Exception) {
            eqBandsBox.addView(label("Controles manuales no disponibles en este dispositivo.", 0xFFBDB3D5.toInt(), 11f))
        }
    }

    private fun stopPlayer() {
        prepared = false
        try { player?.stop() } catch (_: Exception) { }
        try { player?.release() } catch (_: Exception) { }
        player = null
        PlaybackKeepAliveService.activePlayer = null
        PlaybackKeepAliveService.activePrepared = false
        PlaybackKeepAliveService.activeDuration = 0
        PlaybackKeepAliveService.activeIndex = -1
        PlaybackKeepAliveService.activeQueueSnapshot = emptyList()
        stopPlaybackKeepAlive()
        try { equalizer?.release() } catch (_: Exception) { }
        equalizer = null
        playButtonOrNull("▶")
        publishMediaState()
    }

    private fun playButtonOrNull(value: String) {
        if (::playButton.isInitialized) playButton.text = value
    }

    private fun clearLibrary() {
        stopPlayer()
        tracks.clear()
        deviceTrackUris.clear()
        visibleTrackCount = 80
        currentIndex = -1
        saveLibrary()
        renderLibrary()
        trackLabel.text = "Selecciona canciones para comenzar"
        statusLabel.text = "Biblioteca vacía"
        duration = 0
        activeQueue.clear()
        seekBar.progress = 0
        timeLabel.text = "00:00 / 00:00"
    }

    private fun saveLibrary() {
        val array = JSONArray()
        tracks.filter { it.uri !in deviceTrackUris }.forEach { track ->
            array.put(JSONObject().put("uri", track.uri).put("title", track.title))
        }
        getSharedPreferences("retro_pitch", MODE_PRIVATE).edit().putString("library", array.toString()).apply()
    }

    private fun loadLibrary() {
        val prefs = getSharedPreferences("retro_pitch", MODE_PRIVATE)
        val raw = prefs.getString("library", null) ?: return
        // Migrate oversized libraries saved by earlier versions; the device index is rebuilt from MediaStore.
        if (raw.length > 512_000) {
            prefs.edit().remove("library").apply()
            return
        }
        try {
            val array = JSONArray(raw)
            val limit = minOf(array.length(), 1500)
            for (i in 0 until limit) {
                val item = array.getJSONObject(i)
                tracks.add(Track(item.getString("uri"), item.getString("title")))
            }
        } catch (_: Exception) {
            tracks.clear()
            prefs.edit().remove("library").apply()
        }
    }


    private fun chooseMusicFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST_FOLDER)
    }

    private fun loadSelectedMusicFolders() {
        val prefs = getSharedPreferences("retro_pitch", MODE_PRIVATE)
        selectedFolderTrees.clear()
        try {
            val raw = prefs.getString("music_folders", null)
            if (!raw.isNullOrBlank()) {
                val values = JSONArray(raw)
                for (i in 0 until values.length()) selectedFolderTrees.add(values.getString(i))
            }
        } catch (_: Exception) { }
        prefs.getString("music_folder", null)?.let { selectedFolderTrees.add(it) }
    }

    private fun saveSelectedMusicFolders() {
        getSharedPreferences("retro_pitch", MODE_PRIVATE).edit()
            .putString("music_folders", JSONArray(selectedFolderTrees.toList()).toString())
            .putString("music_folder", selectedFolderTrees.lastOrNull()).apply()
    }

    private fun showLibrarySettings() {
        val options = arrayOf("Añadir carpeta del almacenamiento interno o SD", "Quitar todas las carpetas seleccionadas", "Volver a escanear biblioteca")
        AlertDialog.Builder(this).setTitle("Configuración de biblioteca")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> chooseMusicFolder()
                    1 -> {
                        selectedFolderTrees.clear()
                        saveSelectedMusicFolders()
                        folderLibraries.clear()
                        folderViewPath = null
                        renderLibrary()
                        Toast.makeText(this, "Se quitaron las carpetas seleccionadas", Toast.LENGTH_SHORT).show()
                    }
                    2 -> rescanMusicFolder()
                }
            }.setNegativeButton("Cerrar", null).show()
    }

    private fun rescanMusicFolder() {
        if (selectedFolderTrees.isEmpty()) loadSelectedMusicFolders()
        if (selectedFolderTrees.isEmpty()) { chooseMusicFolder(); return }
        scanMusicTrees(selectedFolderTrees.toList())
    }

    private fun scanMusicTree(tree: Uri) = scanMusicTrees(listOf(tree.toString()))

    private fun scanMusicTrees(treeValues: List<String>) {
        statusLabel.text = "Leyendo carpetas seleccionadas…"
        Thread {
            val combined = linkedMapOf<String, MutableList<Track>>()
            val audioExtensions = setOf("mp3", "m4a", "aac", "flac", "ogg", "wav", "opus", "wma", "3gp")
            treeValues.forEach { value ->
                val tree = Uri.parse(value)
                val rootName = try { DocumentsContract.getTreeDocumentId(tree).substringAfterLast(":").substringAfterLast("/").ifBlank { "Almacenamiento" } } catch (_: Exception) { "Carpeta seleccionada" }
                var visited = 0
                fun walk(parentId: String, depth: Int, path: String) {
                    if (depth > 12 || visited >= 4000) return
                    val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
                    val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
                    try {
                        contentResolver.query(children, projection, null, null, null)?.use { cursor ->
                            val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                            val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                            val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                            while (cursor.moveToNext() && visited < 4000) {
                                visited++
                                val id = cursor.getString(idCol) ?: continue
                                val name = cursor.getString(nameCol) ?: "Audio"
                                val mime = cursor.getString(mimeCol)
                                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                                    val childPath = if (path.isBlank()) name else "$path / $name"
                                    walk(id, depth + 1, childPath)
                                } else if (mime?.startsWith("audio/") == true || name.substringAfterLast(".", "").lowercase(Locale.ROOT) in audioExtensions) {
                                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                                    val folderName = if (path.isBlank()) "$rootName / Carpeta principal" else "$rootName / $path"
                                    // Use the selected tree URI and document ID as identity.
                                    // Display names alone are not unique across SD/internal storage.
                                    val folderKey = "$value||$id||$folderName"
                                    combined.getOrPut(folderKey) { mutableListOf() }.add(Track(uri.toString(), name.substringBeforeLast(".", name)))
                                }
                            }
                        }
                    } catch (_: Exception) { }
                }
                try { walk(DocumentsContract.getTreeDocumentId(tree), 0, "") } catch (_: Exception) { }
            }
            handler.post {
                folderLibraries.clear()
                combined.forEach { (name, items) -> folderLibraries[name] = items }
                showFolderCollections = true
                folderViewPath = null
                renderLibrary()
                val total = combined.values.sumOf { it.size }
                statusLabel.text = "Carpetas: ${combined.size} · canciones: $total"
                Toast.makeText(this, "${treeValues.size} ubicaciones · ${combined.size} carpetas · $total canciones", Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun createPlaylist() {
        if (tracks.isEmpty()) { Toast.makeText(this, "Añade música antes de crear una lista", Toast.LENGTH_SHORT).show(); return }
        val input = EditText(this).apply { hint = "Nombre de la lista" }
        AlertDialog.Builder(this).setTitle("Nueva lista").setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Continuar") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                val checked = BooleanArray(tracks.size) { true }
                AlertDialog.Builder(this).setTitle("Canciones de " + name)
                    .setMultiChoiceItems(tracks.map { it.title }.toTypedArray(), checked) { _, which, isChecked -> checked[which] = isChecked }
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Guardar") { _, _ ->
                        val uris = tracks.filterIndexed { index, _ -> checked[index] }.map { it.uri }.toMutableList()
                        if (uris.isEmpty()) Toast.makeText(this, "Selecciona al menos una canción", Toast.LENGTH_SHORT).show()
                        else { playlists[name] = uris; savePlaylists(); renderPlaylists() }
                    }.show()
            }.show()
    }

    private fun renderPlaylists() {
        if (!::playlistBox.isInitialized) return
        playlistBox.removeAllViews()
        if (playlists.isEmpty()) { playlistBox.addView(label("Todavía no has creado listas.", 0xFFBDB3D5.toInt(), 12f)); return }
        playlists.toList().forEach { (name, uris) ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(label(name + " · " + uris.size + " pistas", 0xFFFFE8C7.toInt(), 12f), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(button("▶") {
                activeQueue.clear()
                uris.forEach { uri -> tracks.firstOrNull { it.uri == uri }?.let { activeQueue.add(it) } }
                if (activeQueue.isNotEmpty()) playAt(0) else Toast.makeText(this, "No hay canciones disponibles en esta lista", Toast.LENGTH_SHORT).show()
            })
            row.addView(button("×") {
                AlertDialog.Builder(this).setMessage("¿Eliminar la lista " + name + "?")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Eliminar") { _, _ -> playlists.remove(name); savePlaylists(); renderPlaylists() }.show()
            })
            playlistBox.addView(row)
        }
    }

    private fun savePlaylists() {
        val json = JSONObject()
        playlists.forEach { (name, uris) -> json.put(name, JSONArray(uris)) }
        getSharedPreferences("retro_pitch", MODE_PRIVATE).edit().putString("playlists", json.toString()).apply()
    }

    private fun loadPlaylists() {
        try {
            val raw = getSharedPreferences("retro_pitch", MODE_PRIVATE).getString("playlists", null) ?: return
            val json = JSONObject(raw)
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val arr = json.getJSONArray(key)
                playlists[key] = MutableList(arr.length()) { arr.getString(it) }
            }
        } catch (_: Exception) { playlists.clear() }
    }

    private fun effectivePitchRange(): Int = if (masterTempo) pitchRange / 2 else pitchRange

    private fun updatePitchControls() {
        if (!::pitchLabel.isInitialized || !::pitchSlider.isInitialized) return
        val range = effectivePitchRange()
        pitchOffsetPercent = pitchOffsetPercent.coerceIn(-range.toFloat(), range.toFloat())
        pitch = 1f + pitchOffsetPercent / 100f
        pitchLabel.text = if (Build.VERSION.SDK_INT >= 23)
            String.format(Locale.US, "Pitch  ·  %+.1f%%  ·  %s", pitchOffsetPercent, if (masterTempo) "Master Tempo" else "Estándar")
        else "Pitch: requiere Android 6.0 o superior"
        pitchSlider.progress = (pitchOffsetPercent * 10f).toInt() + 240
        pitchSlider.isEnabled = Build.VERSION.SDK_INT >= 23
        pitchRangeButtons.removeAllViews()
        (if (masterTempo) listOf(4, 8, 12) else listOf(8, 16, 24)).forEach { value ->
            pitchRangeButtons.addView(button("±${value}%", pitchRange == value) {
                pitchRange = value
                pitchOffsetPercent = pitchOffsetPercent.coerceIn(-effectivePitchRange().toFloat(), effectivePitchRange().toFloat())
                updatePitchControls(); saveSettings(); applyPlaybackParams()
            }, weight())
        }
    }

    private fun saveSettings() {
        getSharedPreferences("retro_pitch", MODE_PRIVATE).edit()
            .putFloat("speed", speed).putFloat("pitch", pitch)
            .putFloat("pitch_offset", pitchOffsetPercent)
            .putBoolean("master_tempo", masterTempo).putInt("pitch_range", pitchRange).apply()
    }

    private fun loadSettings() {
        val prefs = getSharedPreferences("retro_pitch", MODE_PRIVATE)
        speed = prefs.getFloat("speed", 1.0f).coerceIn(0.5f, 2.0f)
        pitchOffsetPercent = prefs.getFloat("pitch_offset", (prefs.getFloat("pitch", 1.0f) - 1f) * 100f)
        masterTempo = prefs.getBoolean("master_tempo", false)
        pitchRange = prefs.getInt("pitch_range", if (masterTempo) 8 else 16)
            .coerceIn(if (masterTempo) 4 else 8, if (masterTempo) 12 else 24)
        pitchOffsetPercent = pitchOffsetPercent.coerceIn(-effectivePitchRange().toFloat(), effectivePitchRange().toFloat())
        pitch = 1f + pitchOffsetPercent / 100f
        skinIndex = prefs.getInt("skin", 0).coerceIn(0, 2)
    }

    private fun clock(ms: Int): String = String.format(Locale.US, "%02d:%02d", ms / 60000, (ms / 1000) % 60)
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        // Activity recreation (rotation, returning from another screen, etc.)
        // must not destroy a paused or still-preparing track. The foreground
        // playback service keeps the MediaPlayer alive; explicit user Stop,
        // queue completion and playback errors still release it through stopPlayer().
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }

    companion object { private const val REQUEST_AUDIO = 4102; private const val REQUEST_FOLDER = 4103; private const val REQUEST_MUSIC_PERMISSION = 4104 }
}
