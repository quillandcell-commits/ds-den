package com.quillandcell.dsden.emu

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Records the game's own frames and audio to an MP4 (H.264 + AAC).
 *
 * Frames are encoded at 2x the game's resolution (512x768: both DS screens stacked) with sharp pixels.
 * Timestamps come from emulated time, not the wall clock, so a recording made while
 * fast-forwarding or in slow motion still plays back at normal speed.
 *
 * All methods are called on the emulation thread.
 */
class GameRecorder(
    srcWidth: Int,
    srcHeight: Int,
    private val sampleRate: Int,
    private val fps: Double,
    val outFile: File,
    /** How long to wait for a free encoder buffer. Live recording uses a short wait (drop a
     *  frame rather than stall the game); instant replays encode offline and can wait. */
    private val waitUs: Long = 2000
) {
    private val srcW = srcWidth
    private val srcH = srcHeight
    private val width = srcWidth * SCALE
    private val height = srcHeight * SCALE

    private val videoCodec: MediaCodec
    private val audioCodec: MediaCodec
    private val muxer: MediaMuxer
    private val info = MediaCodec.BufferInfo()

    private var videoTrack = -1
    private var audioTrack = -1
    private var muxerStarted = false
    private var videoDone = false
    private var audioDone = false
    private var frameIndex = 0L
    private var audioFrames = 0L
    private var released = false

    /** Encoded samples that arrived before both tracks were known. */
    private val pending = ArrayList<Triple<Boolean, ByteBuffer, MediaCodec.BufferInfo>>()

    init {
        // Hardware encoders are a scarce resource: if any step fails, give back what we took.
        var v: MediaCodec? = null
        var a: MediaCodec? = null
        var m: MediaMuxer? = null
        try {
            v = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            a = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            m = MediaMuxer(outFile.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            setUp(v, a)
        } catch (e: Exception) {
            try { v?.release() } catch (_: Exception) {}
            try { a?.release() } catch (_: Exception) {}
            try { m?.release() } catch (_: Exception) {}
            outFile.delete()
            throw e
        }
        videoCodec = v!!
        audioCodec = a!!
        muxer = m!!
    }

    private fun setUp(videoCodec: MediaCodec, audioCodec: MediaCodec) {
        val vf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 60)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        videoCodec.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)

        val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 160_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        audioCodec.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)

        videoCodec.start()
        audioCodec.start()
    }

    private fun videoPtsUs(frame: Long) = (frame * 1_000_000.0 / fps).toLong()
    private fun audioPtsUs(frames: Long) = frames * 1_000_000L / sampleRate

    /** [frame]: the game's frame, srcW*srcH RGBA pixels in a direct buffer. */
    fun addFrame(frame: ByteBuffer) {
        val pts = videoPtsUs(frameIndex)
        frameIndex++
        val index = videoCodec.dequeueInputBuffer(waitUs)
        if (index < 0) {
            drain(videoCodec, true) // encoder busy: drop this frame, keep the timeline
            return
        }
        // Encoders often pad rows (stride > width), so the frame takes the whole input buffer,
        // not just width*height*1.5 bytes. Read its real size before taking the image view.
        val bufferSize = try { videoCodec.getInputBuffer(index)?.capacity() ?: 0 } catch (_: Exception) { 0 }
        val image = videoCodec.getInputImage(index)
        if (image == null) {
            videoCodec.queueInputBuffer(index, 0, 0, pts, 0)
            return
        }
        // RGB -> YUV and the 2x upscale happen in native code (far faster than Kotlin).
        val planes = image.planes
        NativeCore.nativeFrameToYuv(
            frame, srcW, srcH, SCALE,
            planes[0].buffer, planes[0].rowStride, planes[0].pixelStride,
            planes[1].buffer, planes[1].rowStride, planes[1].pixelStride,
            planes[2].buffer, planes[2].rowStride, planes[2].pixelStride
        )
        videoCodec.queueInputBuffer(index, 0, maxOf(bufferSize, width * height * 3 / 2), pts, 0)
        drain(videoCodec, true)
    }

    /** [samples]: interleaved stereo 16-bit PCM; [frames] stereo pairs are valid. */
    fun addAudio(samples: ShortArray, frames: Int) {
        var offset = 0
        var remaining = frames
        while (remaining > 0) {
            val index = audioCodec.dequeueInputBuffer(waitUs)
            if (index < 0) {
                drain(audioCodec, false)
                audioFrames += remaining // drop, but keep audio in sync with video
                return
            }
            val buf = audioCodec.getInputBuffer(index)
            if (buf == null) {
                // Hand the slot back so the encoder doesn't run out of input buffers.
                audioCodec.queueInputBuffer(index, 0, 0, audioPtsUs(audioFrames), 0)
                audioFrames += remaining
                return
            }
            buf.clear()
            val count = minOf(remaining, buf.capacity() / 4)
            buf.order(ByteOrder.nativeOrder()).asShortBuffer().put(samples, offset * 2, count * 2)
            audioCodec.queueInputBuffer(index, 0, count * 4, audioPtsUs(audioFrames), 0)
            audioFrames += count
            offset += count
            remaining -= count
        }
        drain(audioCodec, false)
    }

    private fun drain(codec: MediaCodec, isVideo: Boolean) {
        while (true) {
            val index = codec.dequeueOutputBuffer(info, 0)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val track = muxer.addTrack(codec.outputFormat)
                    if (isVideo) videoTrack = track else audioTrack = track
                    if (videoTrack >= 0 && audioTrack >= 0 && !muxerStarted) {
                        muxer.start()
                        muxerStarted = true
                        for ((video, data, bi) in pending) {
                            muxer.writeSampleData(if (video) videoTrack else audioTrack, data, bi)
                        }
                        pending.clear()
                    }
                }
                index >= 0 -> {
                    val out = codec.getOutputBuffer(index)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (out != null && info.size > 0) {
                        out.position(info.offset)
                        out.limit(info.offset + info.size)
                        if (muxerStarted) {
                            muxer.writeSampleData(if (isVideo) videoTrack else audioTrack, out, info)
                        } else {
                            val copy = ByteBuffer.allocate(info.size)
                            copy.put(out)
                            copy.flip()
                            val bi = MediaCodec.BufferInfo()
                            bi.set(0, info.size, info.presentationTimeUs, info.flags)
                            pending.add(Triple(isVideo, copy, bi))
                        }
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        if (isVideo) videoDone = true else audioDone = true
                        return
                    }
                }
                else -> return // INFO_TRY_AGAIN_LATER or deprecated buffer change notices
            }
        }
    }

    /** Length of video recorded so far, in seconds. */
    val seconds: Long get() = (frameIndex / fps).toLong()

    /** Finishes the file. Returns true if a playable video was written. */
    fun finish(): Boolean {
        if (released) return false
        try {
            signalEnd(videoCodec, videoPtsUs(frameIndex))
            signalEnd(audioCodec, audioPtsUs(audioFrames))
            val deadline = System.currentTimeMillis() + 3000
            while ((!videoDone || !audioDone) && System.currentTimeMillis() < deadline) {
                if (!videoDone) drain(videoCodec, true)
                if (!audioDone) drain(audioCodec, false)
                Thread.sleep(5)
            }
            val ok = muxerStarted
            release(stopMuxer = muxerStarted)
            if (!ok) outFile.delete()
            return ok
        } catch (e: Exception) {
            abandon()
            return false
        }
    }

    /** Sends end-of-stream, draining output while the encoder is full (up to about 1 second). */
    private fun signalEnd(codec: MediaCodec, pts: Long) {
        val isVideo = codec === videoCodec
        repeat(100) {
            val index = codec.dequeueInputBuffer(10_000)
            if (index >= 0) {
                codec.queueInputBuffer(index, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                return
            }
            drain(codec, isVideo)
        }
    }

    /** Stops without keeping the file (e.g. after an encoder error). */
    fun abandon() {
        if (released) return
        try {
            release(stopMuxer = false)
        } catch (_: Exception) {
        }
        outFile.delete()
    }

    private fun release(stopMuxer: Boolean) {
        released = true
        try { videoCodec.stop() } catch (_: Exception) {}
        try { audioCodec.stop() } catch (_: Exception) {}
        videoCodec.release()
        audioCodec.release()
        try {
            if (stopMuxer) muxer.stop()
        } finally {
            try { muxer.release() } catch (_: Exception) {}
        }
    }

    companion object {
        private const val SCALE = 2
    }
}
