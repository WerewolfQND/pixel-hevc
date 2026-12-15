package io.github.werewolfqnd.pixelhevc

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * Minimal MP4 box access: read the source's capture time (mvhd) and GPS (udta/©xyz),
 * and write the capture time into the output's mvhd/tkhd/mdhd (MediaMuxer always stamps "now").
 */
object Mp4Meta {
    private val CONTAINERS = setOf("moov", "trak", "mdia", "udta", "meta", "ilst", "minf", "stbl", "edts")

    /** Returns (offset in file, bytes) of the top-level moov box. */
    private fun readMoov(f: File): Pair<Long, ByteArray>? {
        RandomAccessFile(f, "r").use { raf ->
            var pos = 0L
            val len = raf.length()
            val hdr = ByteArray(16)
            while (pos + 8 <= len) {
                raf.seek(pos); raf.readFully(hdr, 0, 8)
                var size = ByteBuffer.wrap(hdr, 0, 4).int.toLong() and 0xffffffffL
                val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
                if (size == 1L) { raf.readFully(hdr, 8, 8); size = ByteBuffer.wrap(hdr, 8, 8).long }
                if (size == 0L) size = len - pos
                if (size < 8) return null
                if (type == "moov") {
                    val b = ByteArray(size.toInt()); raf.seek(pos); raf.readFully(b); return pos to b
                }
                pos += size
            }
        }
        return null
    }

    /** Calls fn(type, start of box, end of box) for every box inside [from, to). */
    private fun walk(b: ByteArray, from: Int, to: Int, fn: (String, Int, Int) -> Unit) {
        var p = from
        while (p + 8 <= to) {
            val size = ByteBuffer.wrap(b, p, 4).int
            if (size < 8 || p + size > to) return
            val type = String(b, p + 4, 4, Charsets.ISO_8859_1)
            fn(type, p, p + size)
            if (type in CONTAINERS) {
                val inner = if (type == "meta" && size >= 12 && ByteBuffer.wrap(b, p + 8, 4).int == 0) p + 12 else p + 8
                walk(b, inner, p + size, fn)
            }
            p += size
        }
    }

    /** Seconds since 1904-01-01 from mvhd, or null. */
    fun creationTime(f: File): Long? {
        val (_, b) = readMoov(f) ?: return null
        var t: Long? = null
        walk(b, 8, b.size) { type, s, _ ->
            if (type == "mvhd" && t == null) {
                val bb = ByteBuffer.wrap(b)
                t = if (b[s + 8].toInt() == 1) bb.getLong(s + 12) else bb.getInt(s + 12).toLong() and 0xffffffffL
            }
        }
        return t
    }

    /** ISO 6709 string like "+55.6773+012.5648/" from udta/©xyz, or null. */
    fun location(f: File): String? {
        val (_, b) = readMoov(f) ?: return null
        var loc: String? = null
        walk(b, 8, b.size) { type, s, e ->
            if (type == "©xyz" && loc == null && e - s > 12) {
                loc = if (String(b, s + 12, 4, Charsets.ISO_8859_1) == "data") {
                    // iTunes-style udta/meta/ilst/©xyz/data: 8-byte header + 8 bytes type/locale
                    val dsize = ByteBuffer.wrap(b, s + 8, 4).int
                    String(b, s + 24, dsize - 16, Charsets.UTF_8)
                } else {
                    // QuickTime-style udta/©xyz: 2-byte length + 2-byte language
                    val n = ByteBuffer.wrap(b, s + 8, 2).short.toInt()
                    String(b, s + 12, minOf(n, e - s - 12), Charsets.UTF_8)
                }
            }
        }
        return loc
    }

    /** Sets creation/modification time of mvhd, tkhd and mdhd boxes in place. */
    fun setCreationTime(f: File, t1904: Long): Int {
        val (off, b) = readMoov(f) ?: return 0
        var n = 0
        walk(b, 8, b.size) { type, s, _ ->
            if (type == "mvhd" || type == "tkhd" || type == "mdhd") {
                val bb = ByteBuffer.wrap(b)
                if (b[s + 8].toInt() == 1) { bb.putLong(s + 12, t1904); bb.putLong(s + 20, t1904) }
                else { bb.putInt(s + 12, t1904.toInt()); bb.putInt(s + 16, t1904.toInt()) }
                n++
            }
        }
        RandomAccessFile(f, "rw").use { it.seek(off); it.write(b) }
        return n
    }
}
