package com.quillandcell.dsden.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.quillandcell.dsden.emu.NativeCore

/**
 * Draws emulator frames: the top half of each frame goes to [screens].top and the bottom half
 * to [screens].bottom. drawFrame() is called from the emulation thread; the surface callbacks
 * arrive on the main thread, so both sides synchronize on [lock].
 */
class GameSurfaceView(context: Context) : SurfaceView(context), SurfaceHolder.Callback {
    private val lock = Any()
    private var ready = false
    private val paint = Paint()
    private val srcTop = Rect(0, 0, NativeCore.SCREEN_W, NativeCore.SCREEN_H)
    private val srcBottom = Rect(0, NativeCore.SCREEN_H, NativeCore.SCREEN_W, NativeCore.FRAME_H)

    /** Where each DS screen goes (in this view's pixels). Set by the activity. */
    @Volatile var screens = ScreenRects(null, null)

    /** Color around the game picture (follows the controller theme). */
    @Volatile var fillColor: Int = Color.BLACK

    var smooth: Boolean = false
        set(value) {
            field = value
            paint.isFilterBitmap = value
        }

    init {
        holder.addCallback(this)
        paint.isFilterBitmap = false
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        synchronized(lock) { ready = true }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        synchronized(lock) { ready = true }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        synchronized(lock) { ready = false }
    }

    private var hardwareFailed = false

    fun drawFrame(bitmap: Bitmap) {
        synchronized(lock) {
            if (!ready) return
            // The GPU-backed canvas is fastest; some devices refuse it, so fall back to the plain one.
            val canvas = (if (!hardwareFailed) try {
                holder.lockHardwareCanvas()
            } catch (e: Exception) {
                hardwareFailed = true
                null
            } else null) ?: try {
                holder.lockCanvas()
            } catch (e: Exception) {
                null
            } ?: return
            try {
                canvas.drawColor(fillColor)
                val s = screens
                s.top?.let { canvas.drawBitmap(bitmap, srcTop, it, paint) }
                s.bottom?.let { canvas.drawBitmap(bitmap, srcBottom, it, paint) }
            } finally {
                try {
                    holder.unlockCanvasAndPost(canvas)
                } catch (_: Exception) {
                }
            }
        }
    }
}
