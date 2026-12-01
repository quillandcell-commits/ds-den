package com.quillandcell.dsden.data

import android.graphics.Bitmap
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** What DS Den reads from a .nds file's header: identity for duplicate checks, plus title and icon. */
class NdsHeader(
    /** 4-letter game code, e.g. "CPUE". */
    val gameCode: String,
    val version: Int,
    val headerCrc: Int,
    /** 0 = DS, 2 = DSi-enhanced, 3 = DSi only. */
    val unitCode: Int,
    val size: Long,
    val title: String?,
    val publisher: String?,
    /** The game's own 32x32 icon. */
    val icon: Bitmap?
) {
    /** Same game, same version, same size: used to spot duplicates without reading the whole file. */
    val fingerprint get() = "$gameCode|$version|$headerCrc|$size"
    val dsiOnly get() = unitCode == 3

    companion object {
        private const val BANNER_SIZE = 0x840
        private const val ICON_PIXELS = 0x20
        private const val ICON_PALETTE = 0x220
        private const val TITLE_ENGLISH = 0x340
        private const val TITLE_BYTES = 0x100

        /** Reads the header from an open file. Returns null if it isn't a DS game. */
        fun read(fis: FileInputStream): NdsHeader? {
            val ch = fis.channel
            val size = ch.size()
            if (size < 0x200) return null
            val h = ByteBuffer.allocate(0x180).order(ByteOrder.LITTLE_ENDIAN)
            if (!readAt(ch, 0, h)) return null
            // The Nintendo logo checksum is the same in every real DS game.
            val logoCrc = h.getShort(0x15C).toInt() and 0xFFFF
            val code = String(h.array(), 0x0C, 4, Charsets.ISO_8859_1)
            if (logoCrc != 0xCF56 && !code.all { it in '0'..'9' || it in 'A'..'Z' }) return null

            var title: String? = null
            var publisher: String? = null
            var icon: Bitmap? = null
            val bannerOffset = h.getInt(0x68).toLong() and 0xFFFFFFFFL
            if (bannerOffset != 0L && bannerOffset + BANNER_SIZE <= size) {
                val b = ByteBuffer.allocate(BANNER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
                if (readAt(ch, bannerOffset, b)) {
                    icon = try { decodeIcon(b) } catch (e: Exception) { null }
                    val raw = String(b.array(), TITLE_ENGLISH, TITLE_BYTES, Charsets.UTF_16LE).substringBefore('\u0000')
                    val lines = raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
                    when (lines.size) {
                        0 -> {}
                        1 -> title = lines[0]
                        2 -> { title = lines[0]; publisher = lines[1] }
                        else -> { title = "${lines[0]} ${lines[1]}"; publisher = lines.last() }
                    }
                }
            }
            return NdsHeader(
                gameCode = code.filter { it.code in 0x20..0x7E },
                version = h.get(0x1E).toInt() and 0xFF,
                headerCrc = h.getShort(0x15E).toInt() and 0xFFFF,
                unitCode = h.get(0x12).toInt() and 0x03,
                size = size,
                title = title,
                publisher = publisher,
                icon = icon
            )
        }

        private fun readAt(ch: FileChannel, pos: Long, buf: ByteBuffer): Boolean {
            ch.position(pos)
            while (buf.hasRemaining()) {
                if (ch.read(buf) < 0) return false
            }
            return true
        }

        /** 4x4 tiles of 8x8 pixels, 4 bits per pixel, 16-color palette (color 0 is transparent). */
        private fun decodeIcon(b: ByteBuffer): Bitmap {
            val palette = IntArray(16) { i ->
                if (i == 0) 0 else {
                    val c = b.getShort(ICON_PALETTE + i * 2).toInt() and 0xFFFF
                    val r = (c and 31) * 255 / 31
                    val g = ((c shr 5) and 31) * 255 / 31
                    val bl = ((c shr 10) and 31) * 255 / 31
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
                }
            }
            val px = IntArray(32 * 32)
            for (tile in 0 until 16) {
                val tx = tile % 4
                val ty = tile / 4
                for (y in 0 until 8) for (x in 0 until 8) {
                    val byte = b.get(ICON_PIXELS + tile * 32 + y * 4 + x / 2).toInt() and 0xFF
                    val idx = if (x % 2 == 0) byte and 0xF else byte shr 4
                    px[(ty * 8 + y) * 32 + tx * 8 + x] = palette[idx]
                }
            }
            return Bitmap.createBitmap(px, 32, 32, Bitmap.Config.ARGB_8888)
        }
    }
}
