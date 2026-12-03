package com.quillandcell.dsden.emu

import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Owns the melonDS core. Runs frames, paces them to the audio clock (or a timer when sound is
 * off), and hands each frame (both screens stacked, 256x384) to [Listener.onFrame]. All native
 * calls happen on this thread; other threads talk to it through [post] and the volatile fields.
 */
class EmulatorThread(
    /** Opened by the activity; the native side takes ownership and closes it. */
    private val romFd: Int,
    private val romName: String,
    private val patchPath: String?,
    private val savePath: String,
    private val sampleRate: Int,
    private val listener: Listener
) : Thread("DsDen-Emu") {

    interface Listener {
        /** Called on the emulation thread once the game is running. */
        fun onLoaded()
        /** Called on the emulation thread if the game can't start. */
        fun onLoadFailed(code: Int)
        /** Called on the emulation thread with each frame to show. */
        fun onFrame(frame: Bitmap)
    }

    /** Held buttons (NativeCore.KEY_* bits). */
    @Volatile var keys = 0
    /** Stylus on the bottom screen: NativeCore.stylus(x, y), or 0 when lifted. */
    @Volatile var stylus = 0
    /** Emulation speed: 1 = normal, below 1 = slow motion, above 1 = fast, 0 = unlimited. */
    @Volatile var speed = 1f
    /** Set while a screen recording is running; fed every frame on this thread. */
    @Volatile var recorder: GameRecorder? = null
    @Volatile var onRecorderFailed: (() -> Unit)? = null
    @Volatile var soundEnabled = true
    /** True while the player holds the mic button (the DS hears someone blowing). */
    @Volatile var micBlowing = false
    /** Records rewind history while playing. Set before start(). */
    @Volatile var rewindEnabled = true
    /** True while the rewind button is held. */
    @Volatile var rewinding = false
    /** Called (on this thread) when there's no more history to rewind into. */
    @Volatile var onRewindEmpty: (() -> Unit)? = null

    @Volatile private var running = true
    @Volatile private var paused = false
    private val pauseLock = Object()
    private val commands = LinkedBlockingQueue<() -> Unit>()

    private val video: ByteBuffer =
        ByteBuffer.allocateDirect(NativeCore.VIDEO_BUFFER_BYTES).order(ByteOrder.nativeOrder())
    private val audio = ShortArray(4096 * 2)

    // History for rewind and instant replay: the input on every frame (buttons and stylus),
    // plus how many rewind snapshots exist and the frame number of the newest one.
    private val inputLog = IntArray(INPUT_LOG)
    private var frameCount = 0L
    private var lastAppend = 0L
    private var appends = 0
    val fps get() = NativeCore.FPS
    val outputRate get() = sampleRate
    private var bitmap: Bitmap? = null
    private var audioTrack: AudioTrack? = null
    private var audioOn = true

    // ---------- control from other threads ----------

    fun post(cmd: () -> Unit) {
        commands.add(cmd)
        synchronized(pauseLock) { pauseLock.notifyAll() }
    }

    /** Runs [cmd] on the emulation thread and waits (up to [timeoutMs]) for it to finish. */
    fun postAndWait(timeoutMs: Long = 3000, cmd: () -> Unit): Boolean {
        if (!running || !isAlive) return false // nothing would ever run it
        val latch = CountDownLatch(1)
        post {
            try { cmd() } finally { latch.countDown() }
        }
        return latch.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    fun setPaused(value: Boolean) {
        synchronized(pauseLock) {
            paused = value
            pauseLock.notifyAll()
        }
    }

    fun shutdown() {
        running = false
        synchronized(pauseLock) { pauseLock.notifyAll() }
    }

    // ---------- operations (call via post) ----------

    /** Saves a state plus a PNG screenshot of both screens. Must run on this thread. */
    fun saveStateNow(state: File, thumb: File): Boolean {
        val ok = NativeCore.nativeSaveState(state.absolutePath)
        if (ok) {
            bitmap?.let { bmp ->
                // Temp file + rename, so the library never shows a half-written picture.
                val tmp = File(thumb.path + ".tmp")
                try {
                    FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    if (!tmp.renameTo(thumb)) tmp.delete()
                } catch (_: Exception) {
                    tmp.delete()
                }
            }
        }
        return ok
    }

    /** Loads [state]. If [undo] is given, the moment just before loading is saved there first. */
    fun loadStateNow(state: File, undo: File? = null): Boolean {
        if (!state.exists()) return false
        if (undo != null) NativeCore.nativeSaveState(undo.absolutePath)
        val ok = NativeCore.nativeLoadState(state.absolutePath)
        if (ok) afterJump()
        return ok
    }

    /** After jumping to a different point in the game, history from before the jump no longer applies. */
    private fun afterJump() {
        NativeCore.nativeAnchorClock()
        resetHistory()
    }

    private fun resetHistory() {
        if (rewindEnabled) NativeCore.nativeRewindInit(REWIND_ENTRIES)
        frameCount = 0
        lastAppend = 0
        appends = 0
    }

    /** Steps back up to [count] rewind snapshots. Returns how many it managed. This thread only. */
    private fun stepBack(count: Int): Int {
        var done = 0
        while (done < count && appends > 1 && NativeCore.nativeRewindStep()) {
            appends--
            lastAppend -= REWIND_INTERVAL
            done++
        }
        if (done > 0) frameCount = lastAppend
        return done
    }

    /** Runs one silent frame after stepping back so the restored moment is on screen. */
    private fun showFrameAfterStep() {
        inputLog[(frameCount % INPUT_LOG).toInt()] = 0
        NativeCore.nativeRunFrame(0, audio)
        frameCount++
        video.rewind()
        bitmap?.let {
            it.copyPixelsFromBuffer(video)
            listener.onFrame(it)
        }
    }

    /** Tap-to-rewind: jumps back [seconds] (or as far as history goes). Returns seconds jumped. */
    fun jumpBackNow(seconds: Int): Double {
        if (!rewindEnabled) return 0.0
        val steps = stepBack((seconds * fps / REWIND_INTERVAL).toInt().coerceAtLeast(1))
        if (steps == 0) return 0.0
        showFrameAfterStep()
        return steps * REWIND_INTERVAL / fps
    }

    /** Seconds of history available for an instant replay right now. */
    val replaySecondsAvailable: Double
        get() = if (!rewindEnabled || appends < 2) 0.0 else (appends - 1) * REWIND_INTERVAL / fps

    /**
     * Instant replay: steps back through rewind history, then re-runs those frames with the
     * input that was given (the emulator is deterministic, so it plays out identically) while
     * encoding them to [outFile]. Afterwards the game is put back exactly where it was.
     * Must run on this thread. Returns false if there wasn't enough history or encoding failed.
     */
    fun saveReplayNow(seconds: Int, outFile: File, scratch: File, progress: (Float) -> Unit): Boolean {
        if (!rewindEnabled || appends < 2) return false
        if (!NativeCore.nativeSaveState(scratch.absolutePath)) return false
        // From here until the end, nothing the replay does may touch the real in-game save.
        NativeCore.nativeBeginReplay()
        try {
            val endFrame = frameCount
            val want = minOf((seconds * fps / REWIND_INTERVAL).toInt(), appends - 1)
            var steps = 0
            while (steps < want && NativeCore.nativeRewindStep()) steps++
            val startFrame = lastAppend - REWIND_INTERVAL * steps
            var ok = false
            if (steps > 0 && startFrame >= 0) {
                val rec = try {
                    GameRecorder(NativeCore.FRAME_W, NativeCore.FRAME_H, sampleRate, fps, outFile, waitUs = 50_000)
                } catch (e: Exception) {
                    null
                }
                if (rec != null) {
                    try {
                        val total = (endFrame - startFrame).coerceAtLeast(1)
                        var f = startFrame
                        while (f < endFrame) {
                            val n = NativeCore.nativeRunFrame(inputLog[(f % INPUT_LOG).toInt()], audio)
                            rec.addAudio(audio, n)
                            rec.addFrame(video)
                            f++
                            if (f % 30 == 0L) progress((f - startFrame).toFloat() / total)
                        }
                        ok = rec.finish()
                    } catch (e: Exception) {
                        rec.abandon()
                    }
                }
            }
            // Put the game back exactly where the player was.
            NativeCore.nativeLoadState(scratch.absolutePath)
            scratch.delete()
            resetHistory()
            return ok
        } finally {
            NativeCore.nativeEndReplay()
        }
    }

    /** Swaps the current moment with [undo], so undoing twice gets you back. */
    fun undoLoadNow(undo: File): Boolean {
        if (!undo.exists()) return false
        val swap = File(undo.parentFile, undo.name + ".swap")
        // Keep the current moment so the undo can be undone. If that save fails (e.g. storage
        // full), leave the undo file as it is rather than replace it with a broken one.
        val saved = NativeCore.nativeSaveState(swap.absolutePath) && swap.length() > 0
        val ok = NativeCore.nativeLoadState(undo.absolutePath)
        if (ok) {
            if (saved) swap.renameTo(undo) else swap.delete()
            afterJump()
        } else {
            swap.delete()
        }
        return ok
    }

    fun setCheatsNow(codes: List<String>): BooleanArray = NativeCore.nativeSetCheats(codes.toTypedArray())

    fun resetNow() {
        NativeCore.nativeReset()
        afterJump()
    }

    // ---------- the loop ----------

    override fun run() {
        val result = NativeCore.nativeLoad(romFd, patchPath, savePath, romName, sampleRate, video)
        if (result != NativeCore.RESULT_OK) {
            listener.onLoadFailed(result)
            return
        }
        bitmap = Bitmap.createBitmap(NativeCore.FRAME_W, NativeCore.FRAME_H, Bitmap.Config.ARGB_8888)
        val frameNanos = (1_000_000_000.0 / fps).toLong()
        listener.onLoaded()

        NativeCore.nativeAnchorClock()
        resetHistory()

        audioTrack = createAudioTrack()
        var nextDeadline = System.nanoTime()
        var lastDraw = 0L
        var wasPaused = false
        audioOn = true

        try {
            while (running) {
                drainCommands()

                if (paused) {
                    if (!wasPaused) {
                        audioTrack?.pause()
                        audioTrack?.flush()
                        wasPaused = true
                        // A game may have just saved; make sure it's on disk before we sit idle.
                        NativeCore.nativeFlushSave()
                    }
                    synchronized(pauseLock) {
                        if (paused && running && commands.isEmpty()) pauseLock.wait(250)
                    }
                    nextDeadline = System.nanoTime()
                    continue
                }
                if (wasPaused) {
                    if (audioOn) audioTrack?.play()
                    wasPaused = false
                }

                if (rewinding && rewindEnabled) {
                    // Step back through history; each step shows one frame, silently.
                    if (stepBack(1) == 1) {
                        showFrameAfterStep()
                    } else {
                        rewinding = false
                        onRewindEmpty?.invoke()
                    }
                    // Each step goes back REWIND_INTERVAL frames; this pace is about 2x real speed.
                    nextDeadline += frameNanos * REWIND_INTERVAL / 2
                    val sleep = nextDeadline - System.nanoTime()
                    if (sleep > 0) SystemClock.sleep(sleep / 1_000_000) else nextDeadline = System.nanoTime()
                    continue
                }

                val sp = speed
                val ff = sp != 1f
                val input = keys or stylus or (if (micBlowing) NativeCore.MIC_BLOW else 0)
                inputLog[(frameCount % INPUT_LOG).toInt()] = input
                val samples = NativeCore.nativeRunFrame(input, audio)
                frameCount++
                if (rewindEnabled && frameCount % REWIND_INTERVAL == 0L) {
                    NativeCore.nativeRewindAppend()
                    lastAppend = frameCount
                    if (appends < REWIND_ENTRIES) appends++
                }

                recorder?.let { rec ->
                    try {
                        rec.addAudio(audio, samples)
                        rec.addFrame(video)
                    } catch (e: Exception) {
                        recorder = null
                        rec.abandon()
                        onRecorderFailed?.invoke()
                    }
                }

                val now = System.nanoTime()
                val bmp = bitmap!!
                if (!ff || now - lastDraw > 15_000_000L) {
                    video.rewind()
                    bmp.copyPixelsFromBuffer(video)
                    listener.onFrame(bmp)
                    lastDraw = System.nanoTime()
                }

                val track = audioTrack
                val audible = !ff && soundEnabled
                if (track != null && audible != audioOn) {
                    // Muting or fast-forwarding: drop what's queued so it doesn't play late.
                    if (audible) track.play() else { track.pause(); track.flush() }
                    audioOn = audible
                }
                if (audible && track != null && samples > 0) {
                    // Blocking write: the audio hardware sets the pace.
                    track.write(audio, 0, samples * 2, AudioTrack.WRITE_BLOCKING)
                    nextDeadline = System.nanoTime()
                } else {
                    if (sp > 0f) {
                        nextDeadline += (frameNanos / sp).toLong()
                        val sleepNanos = nextDeadline - System.nanoTime()
                        if (sleepNanos > 0) {
                            SystemClock.sleep(sleepNanos / 1_000_000)
                        } else if (sleepNanos < -100_000_000L) {
                            nextDeadline = System.nanoTime() // fell far behind; don't try to catch up
                        }
                    }
                }
            }
        } finally {
            drainCommands()
            recorder?.let { recorder = null; it.abandon() }
            audioTrack?.let {
                try { it.stop() } catch (_: Exception) {}
                it.release()
            }
            audioTrack = null
            NativeCore.nativeUnload()
        }
    }

    private fun drainCommands() {
        while (true) {
            val cmd = commands.poll() ?: break
            try {
                cmd()
            } catch (_: Exception) {
            }
        }
    }

    private fun createAudioTrack(): AudioTrack? = try {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        // About four frames of audio: low latency but enough slack to avoid crackles.
        val frameBytes = (sampleRate / 60) * 4
        val bufBytes = maxOf(minBuf, frameBytes * 4)
        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(bufBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
            .also { it.play() }
    } catch (e: Exception) {
        null
    }

    companion object {
        /**
         * A DS snapshot is several megabytes, so history is captured every 12 frames (5 a second)
         * instead of every few. 330 entries is about 66 seconds.
         */
        private const val REWIND_INTERVAL = 12L
        private const val REWIND_ENTRIES = 330
        /** Must cover the full rewind history (330 x 12 = 3960 frames). */
        private const val INPUT_LOG = 4096

        fun outputSampleRate(): Int {
            val rate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC)
            return if (rate in 22050..96000) rate else 48000
        }
    }
}
