package com.quillandcell.dsden.emu

import java.nio.ByteBuffer

/**
 * JNI bridge to the melonDS core (see app/src/main/cpp/dsden_jni.cpp).
 * Every call except the constants and [nativeFrameToYuv] must happen on the emulation thread.
 */
object NativeCore {
    init {
        System.loadLibrary("dsden")
    }

    const val RESULT_OK = 0
    const val RESULT_CANT_OPEN = -1
    const val RESULT_UNSUPPORTED = -2
    const val RESULT_LOAD_FAILED = -3
    const val RESULT_PATCH_FAILED = -4
    const val RESULT_NO_BUFFER = -5
    const val RESULT_PATCH_WRONG_GAME = -6
    const val RESULT_PATCH_UNSUPPORTED = -7

    /** One DS screen. The frame buffer holds the top screen, then the bottom screen. */
    const val SCREEN_W = 256
    const val SCREEN_H = 192
    const val FRAME_W = SCREEN_W
    const val FRAME_H = SCREEN_H * 2
    const val VIDEO_BUFFER_BYTES = FRAME_W * FRAME_H * 4

    /** The DS runs at about 59.83 frames per second. */
    const val FPS = 59.8261

    // Button bits (melonDS order).
    const val KEY_A = 1 shl 0
    const val KEY_B = 1 shl 1
    const val KEY_SELECT = 1 shl 2
    const val KEY_START = 1 shl 3
    const val KEY_RIGHT = 1 shl 4
    const val KEY_LEFT = 1 shl 5
    const val KEY_UP = 1 shl 6
    const val KEY_DOWN = 1 shl 7
    const val KEY_R = 1 shl 8
    const val KEY_L = 1 shl 9
    const val KEY_X = 1 shl 10
    const val KEY_Y = 1 shl 11
    /** Not a button: "blowing into the microphone" (loud noise for the DS mic). */
    const val MIC_BLOW = 1 shl 29

    /** Input word: bits 0-11 buttons, bit 12 stylus down, bits 13-20 stylus x, bits 21-28 stylus y. */
    fun stylus(x: Int, y: Int): Int =
        (1 shl 12) or (x.coerceIn(0, SCREEN_W - 1) shl 13) or (y.coerceIn(0, SCREEN_H - 1) shl 21)

    @JvmStatic external fun nativeInit(dataDir: String)

    /** Takes ownership of [fd] (the native side closes it). */
    @JvmStatic external fun nativeLoad(
        fd: Int,
        patchPath: String?,
        savePath: String,
        romName: String,
        sampleRate: Int,
        videoBuffer: ByteBuffer
    ): Int

    /** Runs one frame. Returns the number of stereo sample pairs written into [audio]. */
    @JvmStatic external fun nativeRunFrame(input: Int, audio: ShortArray): Int
    @JvmStatic external fun nativeSaveState(path: String): Boolean
    @JvmStatic external fun nativeLoadState(path: String): Boolean
    @JvmStatic external fun nativeReset()
    @JvmStatic external fun nativeUnload()
    /** Writes any in-game save that's still queued. */
    @JvmStatic external fun nativeFlushSave()
    /** Around an instant replay: keeps the in-game save exactly as it was. */
    @JvmStatic external fun nativeBeginReplay()
    @JvmStatic external fun nativeEndReplay()
    @JvmStatic external fun nativeGameTitle(): String

    /** Replaces all cheats; each entry is one Action Replay DS cheat. Returns which were understood. */
    @JvmStatic external fun nativeSetCheats(codes: Array<String>): BooleanArray
    @JvmStatic external fun nativeRewindInit(entries: Int)
    @JvmStatic external fun nativeRewindAppend()
    @JvmStatic external fun nativeRewindStep(): Boolean
    /** Sets the DS clock to now; it then runs on emulated time. Call after loading a game or state. */
    @JvmStatic external fun nativeAnchorClock()

    /** RGBA frame -> the video encoder's YUV 4:2:0 planes, scaled up by [scale]. Any thread. */
    @JvmStatic external fun nativeFrameToYuv(
        src: ByteBuffer, srcW: Int, srcH: Int, scale: Int,
        y: ByteBuffer, yRow: Int, yPix: Int,
        u: ByteBuffer, uRow: Int, uPix: Int,
        v: ByteBuffer, vRow: Int, vPix: Int
    )

    fun describeError(code: Int): String = when (code) {
        RESULT_CANT_OPEN -> "The game file couldn't be opened. It may have been moved or deleted. " +
            "If it's in a game folder, check the folder is still there."
        RESULT_UNSUPPORTED -> "This file isn't a Nintendo DS game, or it's damaged."
        RESULT_LOAD_FAILED -> "The game couldn't be loaded. The file may be damaged."
        RESULT_PATCH_FAILED -> "The patch couldn't be applied. The patch file may be damaged."
        RESULT_PATCH_WRONG_GAME -> "This patch was made for a different version of the game. Most hacks " +
            "need one exact version (for example USA, not Europe). Check the hack's instructions."
        RESULT_PATCH_UNSUPPORTED -> "This patch uses compression that ${com.quillandcell.dsden.Ui.APP_NAME} can't read yet. " +
            "Try re-making it with Delta Patcher or xdelta3 without secondary compression, or use a .bps version."
        RESULT_NO_BUFFER -> "Internal error: video buffer unavailable."
        else -> "Unknown error ($code)."
    }
}
