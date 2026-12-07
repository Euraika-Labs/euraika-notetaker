package net.euraika.notetaker.kit.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * One connection to the desktop, as whole frames: each is a 2-byte big-endian length then that many bytes
 * (app/src/main/companion/frames.ts). [receive] is called by one reader at a time. [close] unblocks a waiting
 * [receive], which then throws [SyncError.Closed].
 */
interface Transport {
    suspend fun send(payload: ByteArray)
    suspend fun receive(): ByteArray
    fun close()
}

/** A host and port the desktop was advertised at. Android NSD resolves its service into these. */
data class Endpoint(val host: String, val port: Int)

const val MAX_FRAME = 65535

object Frames {
    /** The 2-byte big-endian length then the payload; throws [SyncError.BadMessage] over [MAX_FRAME]. */
    fun frame(payload: ByteArray): ByteArray {
        if (payload.size > MAX_FRAME) throw SyncError.BadMessage
        val out = ByteArray(2 + payload.size)
        out[0] = (payload.size ushr 8).toByte()
        out[1] = (payload.size and 0xff).toByte()
        payload.copyInto(out, 2)
        return out
    }

    /** Blocking: one whole frame's payload. Throws [EOFException] when the stream ends, even mid-frame. */
    fun read(input: InputStream): ByteArray {
        val data = input as? DataInputStream ?: DataInputStream(input)
        val length = data.readUnsignedShort()
        val out = ByteArray(length)
        data.readFully(out)
        return out
    }

    fun write(output: OutputStream, payload: ByteArray) {
        output.write(frame(payload))
        output.flush()
    }
}

/** TCP through java.net.Socket: TCP_NODELAY, blocking IO on [Dispatchers.IO]. */
class SocketTransport private constructor(private val socket: Socket) : Transport {
    private val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
    private val output = socket.getOutputStream()
    private val writeLock = Mutex()

    companion object {
        /**
         * Connects, or throws [SyncError.Timeout] once [timeoutMs] passes; other failures (nobody listening, no route)
         * come through as the [IOException] the socket threw.
         */
        suspend fun connect(endpoint: Endpoint, timeoutMs: Int = 5000): SocketTransport = withContext(Dispatchers.IO) {
            val socket = Socket()
            try {
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(endpoint.host, endpoint.port), timeoutMs)
                SocketTransport(socket)
            } catch (e: SocketTimeoutException) {
                socket.close()
                throw SyncError.Timeout
            } catch (e: Throwable) {
                socket.close()
                throw e
            }
        }

        /** Wraps an already-connected socket (tests, or a socket the app made itself). */
        fun wrap(socket: Socket): SocketTransport {
            socket.tcpNoDelay = true
            return SocketTransport(socket)
        }
    }

    override suspend fun send(payload: ByteArray) {
        val frame = Frames.frame(payload)
        // one frame at a time, so two senders can't interleave bytes
        writeLock.withLock {
            withContext(Dispatchers.IO) {
                try {
                    output.write(frame)
                    output.flush()
                } catch (e: IOException) {
                    throw SyncError.Closed
                }
            }
        }
    }

    override suspend fun receive(): ByteArray = withContext(Dispatchers.IO) {
        try {
            Frames.read(input)
        } catch (e: IOException) {
            throw SyncError.Closed
        }
    }

    override fun close() {
        try { socket.close() } catch (_: IOException) {}
    }
}
