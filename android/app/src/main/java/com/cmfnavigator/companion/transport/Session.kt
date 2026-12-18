package com.cmfnavigator.companion.transport

import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.channels.Channel as Queue
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

// FMC K-channel session over GATT (MIT, adapted from `fmctools/companion`).

object Uuid {
    const val SHELL_WRITE = "77D4FF01-2FE2-2334-0D35-9CCD078F529C"
    const val SHELL_NOTIFY = "77D4FF02-2FE2-2334-0D35-9CCD078F529C"
    const val CMD_WRITE = "0000FFF2-0000-1000-8000-00805F9B34FB"
    const val CMD_NOTIFY = "0000FFF1-0000-1000-8000-00805F9B34FB"
}

interface Link {
    suspend fun write(uuid: String, data: ByteArray)
    fun onNotify(handler: (String, ByteArray) -> Unit)
}

object Cmd {
    const val INFO = 0x90A0
    const val MSG = 0x90A5
    const val PING = 0x90A7
    const val EVENT = 0xB0A6
}

enum class Status {
    OK, BAD_REQUEST, IO, SEQUENCE, CRC, BUSY, INVALID, NO_APP, FULL, PAUSED;

    val code get() = ordinal
}

sealed class WireError(message: String) : Exception(message) {
    data class Timeout(val what: String) : WireError(what)
    data object NoApp : WireError("Chưa mở CMF Navigator trên đồng hồ")
    data class Refused(val status: Int) : WireError("Đồng hồ từ chối (0x%02X)".format(status))
}

internal fun <T> Queue<T>.drain() {
    while (tryReceive().isSuccess) {}
}

internal suspend fun <T> Queue<T>.next(timeoutMs: Long): T? =
    if (timeoutMs <= 0) tryReceive().getOrNull() else withTimeoutOrNull(timeoutMs) { receive() }

class KSession private constructor(
    private val link: Link,
    val key: ByteArray,
    var pollMs: Long? = 15_000L,
) {
    private val frames = Queue<Pair<Int, ByteArray>>(Queue.UNLIMITED)
    private val events = Queue<ByteArray>(Queue.UNLIMITED)
    private val parser = FrameParser()

    companion object {
        suspend fun open(
            link: Link,
            secretHex: String? = null,
            pollMs: Long? = 15_000L,
            register: Boolean = true,
        ): Pair<KSession, String> {
            val shell = Queue<ByteArray>(Queue.UNLIMITED)
            val session = AtomicReference<KSession?>()
            link.onNotify { uuid, value ->
                when (uuid.uppercase()) {
                    Uuid.SHELL_NOTIFY -> shell.trySend(value)
                    Uuid.CMD_NOTIFY -> session.get()?.feed(value)
                }
            }
            var secret = secretHex
            var tries = 0
            while (secret == null) {
                tries++
                link.write(Uuid.SHELL_WRITE, "AT GETSECRET\r\n".toByteArray())
                var reply = ""
                while (listOf("OK", "ERROR", "FAIL").none { reply.contains(it) }) {
                    val d = shell.next(6000) ?: break
                    reply += String(d)
                }
                val t = reply.trim()
                if (t.startsWith("GETSECRET:") && t.endsWith(",OK")) {
                    secret = t.removePrefix("GETSECRET:").removeSuffix(",OK")
                } else if (tries == 3) {
                    throw WireError.Timeout("Không đọc được pairing secret từ đồng hồ")
                }
            }
            val key = channelKey(secret) ?: throw WireError.Refused(0xFF)
            val s = KSession(link, key, pollMs)
            session.set(s)
            if (register) s.ping()
            return s to secret
        }
    }

    @Synchronized
    internal fun feed(value: ByteArray) {
        for (f in parser.feed(value)) {
            if (f.c1 != SYSTEM) continue
            if (f.c2 == Cmd.EVENT) events.trySend(f.body) else frames.trySend(f.c2 to f.body)
        }
    }

    private suspend fun request(c2: Int, payload: ByteArray, timeoutMs: Long = 6000): ByteArray {
        frames.drain()
        link.write(Uuid.CMD_WRITE, frame(c2, payload, key))
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val left = deadline - System.currentTimeMillis()
            val (got, body) = (if (left > 0) frames.next(left) else null)
                ?: throw WireError.Timeout("Hết thời gian chờ phản hồi %04X".format(c2))
            if (got == c2 or 0xA000) open(key, body)?.let { return it }
        }
    }

    suspend fun ping(): Pair<Int, Int> {
        val r = request(Cmd.PING, bytes(0))
        if (r.size != 3 || r.u8(0) != Status.OK.code) {
            throw WireError.Refused(r.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF)
        }
        return r.u8(1) to r.u8(2)
    }

    suspend fun send(data: ByteArray) {
        val deadline = System.currentTimeMillis() + 8_000
        var delayMs = 25L
        while (true) {
            val r = request(Cmd.MSG, bytes(0xFF) + data)
            val s = if (r.isEmpty()) 0xFF else r.u8(0)
            when (s) {
                Status.OK.code -> return
                Status.NO_APP.code -> throw WireError.NoApp
                Status.FULL.code, Status.PAUSED.code -> {
                    if (System.currentTimeMillis() + delayMs >= deadline) throw WireError.Refused(s)
                    delay(delayMs)
                    delayMs = minOf(delayMs * 2, 500)
                }
                else -> throw WireError.Refused(s)
            }
        }
    }

    suspend fun recvFrom(timeoutMs: Long): Pair<Int, ByteArray> {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) throw WireError.Timeout("no message")
            val body = events.next(pollMs?.let { minOf(it, left) } ?: left)
            if (body != null) {
                val plain = open(key, body)
                if (plain != null && plain.size >= 3) {
                    return plain.u8(1) to plain.copyOfRange(2, plain.size)
                }
                continue
            }
            if (pollMs != null) runCatching { ping() }
        }
    }
}
