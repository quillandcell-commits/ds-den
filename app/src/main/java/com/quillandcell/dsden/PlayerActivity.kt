package com.quillandcell.dsden

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.VideoView
import com.quillandcell.dsden.Ui.dp

/** Full-screen player for a recording, with play/pause, scrubbing, share and replay. */
class PlayerActivity : Activity() {
    private lateinit var video: VideoView
    private lateinit var controller: MediaController
    private lateinit var topBar: LinearLayout
    private var position = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = Uri.parse(intent.getStringExtra(EXTRA_URI) ?: run { finish(); return })
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "Recording"
        position = savedInstanceState?.getInt("pos") ?: 0
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        video = VideoView(this)
        root.addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))

        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(12), dp(8))
            setBackgroundColor(Color.argb(140, 0, 0, 0))
        }
        topBar.addView(Ui.text(this, "←", 24f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            Ui.ripple(this, Color.TRANSPARENT, dp(22).toFloat())
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        topBar.addView(Ui.text(this, title, 16f, Color.WHITE, bold = true).apply {
            setSingleLine(true)
            setPadding(dp(4), 0, dp(8), 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (Build.VERSION.SDK_INT >= 29) {
            topBar.addView(Ui.text(this, "Share", 15f, Ui.ACCENT, bold = true).apply {
                setPadding(dp(12), dp(8), dp(12), dp(8))
                Ui.ripple(this, Color.TRANSPARENT, dp(16).toFloat())
                setOnClickListener {
                    startActivity(Intent.createChooser(
                        Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                        "Share video"
                    ))
                }
            })
        }
        root.addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        setContentView(root)
        hideBars()

        controller = MediaController(this)
        controller.setAnchorView(video)
        video.setMediaController(controller)
        video.setVideoURI(uri)
        video.setOnPreparedListener { mp ->
            mp.isLooping = false
            if (position > 0) video.seekTo(position)
            video.start()
            controller.show(2500)
        }
        video.setOnCompletionListener {
            topBar.visibility = View.VISIBLE
            controller.show(0)
        }
        video.setOnErrorListener { _, _, _ ->
            android.widget.Toast.makeText(this, "This video can't be played.", android.widget.Toast.LENGTH_LONG).show()
            finish()
            true
        }
        // Tapping the video shows the controls and the top bar together.
        // VideoView handles taps itself (showing its controls), so watch touches without taking them.
        video.setOnTouchListener { _, e ->
            if (e.actionMasked == android.view.MotionEvent.ACTION_UP) {
                topBar.visibility = if (topBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
            false
        }
        root.setOnClickListener {
            topBar.visibility = View.VISIBLE
            controller.show()
        }
    }

    override fun onPause() {
        super.onPause()
        position = video.currentPosition
        video.pause()
    }

    override fun onResume() {
        super.onResume()
        // Coming back from the background: pick up where the video was.
        if (position > 0 && !video.isPlaying) {
            video.seekTo(position)
            video.start()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("pos", video.currentPosition)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    private fun hideBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION)
        }
    }

    companion object {
        const val EXTRA_URI = "uri"
        const val EXTRA_TITLE = "title"
    }
}
