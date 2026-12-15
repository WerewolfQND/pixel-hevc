package io.github.werewolfqnd.pixelhevc

import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer

/**
 * Minimal MP4 box access on a file descriptor:
 * read the capture time (mvhd) and GPS (©xyz, QuickTime or iTunes style) of the source,
 * and write the capture time into the output's mvhd/tkhd/mdhd (MediaMuxer always stamps "now").
 */
object Mp4Meta {
    private val CONTAINERS = setOf("moov", "trak", "mdia", "udta", "meta", "ilst", "minf", "stbl", "edts")

    /** Seconds between 1904-01-01 (MP4 epoch) and 1970-01-01. */
    const val EPOCH_1904 = 2082844800L

    private fun readAt(fd: FileDescriptor, pos: Long, n: Int): ByteArray {
        val ch = FileInputStream(fd).channel
        val b = ByteBuffer.allocate(n)
        var p = pos
        while (b.hasRemaining()) {
            val r = ch.read(b, p)
            if (r <= 0) break
            p += r
        }
        return b.array()
    }

    /** Returns (offset, bytes) of the top-level moov box. */
    private fun readMoov(fd: FileDescriptor): Pair<Long, ByteArray>? {
        val len = FileInputStream(fd).channel.size()
        var pos = 0L
        while (pos + 8 <= len) {
            val h = readAt(fd, pos, 16)
            var size = ByteBuffer.wrap(h, 0, 4).int.toLong() and 0xffffffffL
            val type = String(h, 4, 4, Charsets.ISO_8859_1)
            if (size == 1L) size = ByteBuffer.wrap(h, 8, 8).long
            if (size == 0L) size = len - pos
            if (size < 8) return null
            if (type == "moov") return if (size > 64L shl 20) null else pos to readAt(fd, pos, size.toInt())
            pos += size
        }
        return null
    }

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

    /** Capture time in seconds since 1904 from mvhd, or null. */
    fun creationTime(fd: FileDescriptor): Long? {
        val (_, b) = readMoov(fd) ?: return null
        var t: Long? = null
        walk(b, 8, b.size) { type, s, _ ->
            if (type == "mvhd" && t == null) {
                val bb = ByteBuffer.wrap(b)
                t = if (b[s + 8].toInt() == 1) bb.getLong(s + 12) else bb.getInt(s + 12).toLong() and 0xffffffffL
            }
        }
        return t?.takeIf { it > 0 }
    }

    /** ISO 6709 string such as "+55.6773+012.5648/", or null. */
    fun location(fd: FileDescriptor): String? {
        val (_, b) = readMoov(fd) ?: return null
        var loc: String? = null
        walk(b, 8, b.size) { type, s, e ->
            if (type == "©xyz" && loc == null && e - s > 12) {
                loc = if (String(b, s + 12, 4, Charsets.ISO_8859_1) == "data") {
                    val dsize = ByteBuffer.wrap(b, s + 8, 4).int     // iTunes style: ©xyz/data
                    String(b, s + 24, dsize - 16, Charsets.UTF_8)
                } else {
                    val n = ByteBuffer.wrap(b, s + 8, 2).short.toInt() // QuickTime style
                    String(b, s + 12, minOf(n, e - s - 12), Charsets.UTF_8)
                }
            }
        }
        return loc
    }

    /** Creation/modification times (since 1904) of the movie and of the first track. */
    class Times(val movieC: Long, val movieM: Long, val trackC: Long, val trackM: Long)

    fun times(fd: FileDescriptor): Times? {
        val (_, b) = readMoov(fd) ?: return null
        var mv: Pair<Long, Long>? = null
        var tk: Pair<Long, Long>? = null
        walk(b, 8, b.size) { type, s, _ ->
            if ((type == "mvhd" && mv == null) || (type == "tkhd" && tk == null)) {
                val bb = ByteBuffer.wrap(b)
                val t = if (b[s + 8].toInt() == 1) bb.getLong(s + 12) to bb.getLong(s + 20)
                else (bb.getInt(s + 12).toLong() and 0xffffffffL) to (bb.getInt(s + 16).toLong() and 0xffffffffL)
                if (type == "mvhd") mv = t else tk = t
            }
        }
        val m = mv ?: return null
        val t = tk ?: m
        return Times(m.first, m.second, t.first, t.second)
    }

    /** Writes the source's dates into mvhd (movie) and tkhd/mdhd (tracks), as the camera wrote them. */
    fun setTimes(fd: FileDescriptor, t: Times): Int {
        val (off, b) = readMoov(fd) ?: return 0
        var n = 0
        walk(b, 8, b.size) { type, s, _ ->
            if (type == "mvhd" || type == "tkhd" || type == "mdhd") {
                val (c, m) = if (type == "mvhd") t.movieC to t.movieM else t.trackC to t.trackM
                val bb = ByteBuffer.wrap(b)
                if (b[s + 8].toInt() == 1) { bb.putLong(s + 12, c); bb.putLong(s + 20, m) }
                else { bb.putInt(s + 12, c.toInt()); bb.putInt(s + 16, m.toInt()) }
                n++
            }
        }
        FileOutputStream(fd).channel.write(ByteBuffer.wrap(b), off)
        return n
    }

    /** Writes the capture time into mvhd, tkhd and mdhd. Returns the number of boxes changed. */
    fun setCreationTime(fd: FileDescriptor, t1904: Long): Int {
        val (off, b) = readMoov(fd) ?: return 0
        var n = 0
        walk(b, 8, b.size) { type, s, _ ->
            if (type == "mvhd" || type == "tkhd" || type == "mdhd") {
                val bb = ByteBuffer.wrap(b)
                if (b[s + 8].toInt() == 1) { bb.putLong(s + 12, t1904); bb.putLong(s + 20, t1904) }
                else { bb.putInt(s + 12, t1904.toInt()); bb.putInt(s + 16, t1904.toInt()) }
                n++
            }
        }
        FileOutputStream(fd).channel.write(ByteBuffer.wrap(b), off)
        return n
    }

    /** Parses "+55.6773+012.5648/" into (lat, lon). */
    fun parseIso6709(s: String?): Pair<Float, Float>? {
        val m = Regex("([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)").find(s ?: return null) ?: return null
        return m.groupValues[1].toFloat() to m.groupValues[2].toFloat()
    }
}
