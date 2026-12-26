package com.dslrsync.ptp

import java.io.ByteArrayOutputStream

/** Little-endian writer used to build PTP packets and datasets. */
class PtpWriter(initialCapacity: Int = 64) {
    private val out = ByteArrayOutputStream(initialCapacity)

    fun u8(v: Int) = apply { out.write(v and 0xFF) }

    fun u16(v: Int) = apply {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
    }

    fun u32(v: Int) = apply {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 24) and 0xFF)
    }

    fun u32(v: Long) = u32(v.toInt())

    fun u64(v: Long) = apply {
        u32((v and 0xFFFFFFFFL).toInt())
        u32((v ushr 32).toInt())
    }

    fun bytes(b: ByteArray) = apply { out.write(b) }

    /** Zero-terminated UTF-16LE string (used for the name in Init Command Request). */
    fun utf16z(s: String) = apply {
        for (c in s) u16(c.code)
        u16(0)
    }

    /** PTP string: character count (u8, including the terminator) + UTF-16LE. */
    fun ptpString(s: String) = apply {
        if (s.isEmpty()) {
            u8(0)
        } else {
            val str = if (s.length > 254) s.substring(0, 254) else s
            u8(str.length + 1)
            for (c in str) u16(c.code)
            u16(0)
        }
    }

    fun u16Array(values: List<Int>) = apply {
        u32(values.size)
        values.forEach { u16(it) }
    }

    fun u32Array(values: List<Int>) = apply {
        u32(values.size)
        values.forEach { u32(it) }
    }

    fun size(): Int = out.size()

    fun toByteArray(): ByteArray = out.toByteArray()
}

/** Little-endian reader for PTP datasets received from the camera. */
class PtpReader(private val data: ByteArray, private var pos: Int = 0, private val end: Int = data.size) {

    val remaining: Int get() = end - pos

    private fun need(n: Int) {
        if (pos + n > end) throw PtpProtocolException("Truncated dataset: need $n bytes at position $pos, size $end")
    }

    fun u8(): Int {
        need(1)
        return data[pos++].toInt() and 0xFF
    }

    fun u16(): Int {
        need(2)
        val v = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8)
        pos += 2
        return v
    }

    fun u32(): Int {
        need(4)
        val v = (data[pos].toInt() and 0xFF) or
            ((data[pos + 1].toInt() and 0xFF) shl 8) or
            ((data[pos + 2].toInt() and 0xFF) shl 16) or
            ((data[pos + 3].toInt() and 0xFF) shl 24)
        pos += 4
        return v
    }

    fun u32Long(): Long = u32().toLong() and 0xFFFFFFFFL

    fun u64(): Long {
        val lo = u32Long()
        val hi = u32Long()
        return (hi shl 32) or lo
    }

    fun bytes(n: Int): ByteArray {
        need(n)
        val b = data.copyOfRange(pos, pos + n)
        pos += n
        return b
    }

    fun skip(n: Int) {
        need(n)
        pos += n
    }

    fun ptpString(): String {
        val count = u8()
        if (count == 0) return ""
        need(count * 2)
        val sb = StringBuilder(count)
        for (i in 0 until count) {
            val c = u16()
            if (c != 0) sb.append(c.toChar())
        }
        return sb.toString()
    }

    /** Zero-terminated UTF-16LE string. */
    fun utf16z(): String {
        val sb = StringBuilder()
        while (remaining >= 2) {
            val c = u16()
            if (c == 0) break
            sb.append(c.toChar())
        }
        return sb.toString()
    }

    fun u16Array(): List<Int> {
        val n = u32()
        if (n < 0 || n.toLong() * 2 > remaining) throw PtpProtocolException("Invalid u16 array ($n elements)")
        return List(n) { u16() }
    }

    fun u32Array(): IntArray {
        val n = u32()
        if (n < 0 || n.toLong() * 4 > remaining) throw PtpProtocolException("Invalid u32 array ($n elements)")
        return IntArray(n) { u32() }
    }
}
