package net.euraika.notetaker.kit.sync

import kotlinx.coroutines.channels.Channel

/** One end of an in-memory connection; frames keep the wire's 65535-byte limit. */
class MemoryEnd(private val inbox: Channel<ByteArray>, private val outbox: Channel<ByteArray>) : Transport {
    override suspend fun send(payload: ByteArray) {
        if (payload.size > MAX_FRAME) throw SyncError.BadMessage
        if (outbox.trySend(payload).isFailure) throw SyncError.Closed
    }

    override suspend fun receive(): ByteArray = inbox.receiveCatching().getOrNull() ?: throw SyncError.Closed

    override fun close() {
        inbox.close()
        outbox.close()
    }
}

/** A connected pair: what one sends the other receives. */
fun memoryPair(): Pair<MemoryEnd, MemoryEnd> {
    val a = Channel<ByteArray>(Channel.UNLIMITED)
    val b = Channel<ByteArray>(Channel.UNLIMITED)
    return MemoryEnd(a, b) to MemoryEnd(b, a)
}
