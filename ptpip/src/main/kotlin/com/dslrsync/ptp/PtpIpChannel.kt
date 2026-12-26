package com.dslrsync.ptp

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.InputStream
import java.net.Socket

/**
 * One PTP/IP TCP socket (command or event channel) with streaming packet reads.
 *
 * Each packet: total length (u32 LE, header included) + type (u32 LE) + payload.
 */
class PtpIpChannel(val socket: Socket) : Closeable {
    private val input: InputStream = BufferedInputStream(socket.getInputStream(), 256 * 1024)
    private val output = BufferedOutputStream(socket.getOutputStream(), 16 * 1024)
    private val writeLock = Any()
    private val small = ByteArray(8)

    class Header(val length: Long, val type: Int) {
        val payloadLength: Long get() = length - HEADER_SIZE
    }

    fun send(type: Int, payload: ByteArray = EMPTY) {
        val header = PtpWriter(8).u32(HEADER_SIZE + payload.size).u32(type).toByteArray()
        synchronized(writeLock) {
            output.write(header)
            if (payload.isNotEmpty()) output.write(payload)
            output.flush()
        }
    }

    fun readHeader(): Header {
        readFully(small, 0, 8)
        val r = PtpReader(small)
        val length = r.u32Long()
        val type = r.u32()
        if (length < HEADER_SIZE) throw PtpProtocolException("PTP/IP packet with invalid length: $length")
        return Header(length, type)
    }

    /** Reads the whole payload (for small packets: responses, events, inits). */
    fun readPayload(header: Header, maxLength: Int = 1 shl 20): ByteArray {
        val len = header.payloadLength
        if (len > maxLength) throw PtpProtocolException("Packet of type ${header.type} too large: $len bytes")
        val buf = ByteArray(len.toInt())
        readFully(buf, 0, buf.size)
        return buf
    }

    fun readU32(): Int {
        readFully(small, 0, 4)
        return PtpReader(small, 0, 4).u32()
    }

    /** Reads up to [length] bytes (at least 1). */
    fun readSome(buf: ByteArray, offset: Int, length: Int): Int {
        val n = input.read(buf, offset, length)
        if (n < 0) throw EOFException("Connection closed by the camera")
        return n
    }

    fun readFully(buf: ByteArray, offset: Int, length: Int) {
        var done = 0
        while (done < length) {
            done += readSome(buf, offset + done, length - done)
        }
    }

    fun skip(length: Long) {
        var remaining = length
        val tmp = ByteArray(minOf(remaining, 64L * 1024).toInt().coerceAtLeast(1))
        while (remaining > 0) {
            val n = readSome(tmp, 0, minOf(remaining, tmp.size.toLong()).toInt())
            remaining -= n
        }
    }

    override fun close() {
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }

    companion object {
        const val HEADER_SIZE = 8
        private val EMPTY = ByteArray(0)
    }
}
