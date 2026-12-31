package app.clawkietalkie.rtc

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

// Signaling client. Mirror of the phone side of the web client's
// `src/rtc/signal.ts`; see there for the reasoning behind the constants.
//
// `signalServer` is a comma-separated list, in order of preference:
//   relay+https://host   BounceByte-style broadcast relay (GET/POST /:channel)
//   https://host         rambly-style room broker (/subscribe, /signal)
//
// The first is tried alone; the rest join in if it fails or nobody answers,
// which is what happens when the installed daemon predates the relay.

data class SignalEvent(val from: String, val to: String, val data: JsonObject)

interface SignalListener {
    fun onOpen() {}
    fun onAnnounce(peerId: String) {}
    fun onSignal(event: SignalEvent) {}
    fun onError(error: Throwable) {}
    fun onClose() {}
}

data class SignalServerSpec(val relay: Boolean, val url: String)

private const val RELAY_PREFIX = "relay+"
private const val RELAY_CHANNEL_PREFIX = "clawkie-"
private const val RELAY_MAX_BATCH_BYTES = 12_000
private const val RELAY_BATCH_MS = 100L
private const val RELAY_SEND_ATTEMPTS = 5
private const val RELAY_MAX_RETRY_DELAY_MS = 5_000L
private const val RELAY_IDLE_TIMEOUT_MS = 50_000L
private const val ROUTINE_STREAM_LIFETIME_MS = 30_000L
private val ANNOUNCE_DELAYS_MS = longArrayOf(1_000, 2_000, 3_000, 5_000)
private const val DEFAULT_FALLBACK_DELAY_MS = 2_500L

fun parseSignalServers(value: String): List<SignalServerSpec> {
    val specs = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { entry ->
        SignalServerSpec(
            relay = entry.startsWith(RELAY_PREFIX),
            url = entry.removePrefix(RELAY_PREFIX).trimEnd('/'),
        )
    }
    require(specs.isNotEmpty()) { "No signaling server configured" }
    return specs
}

private fun urlEncode(value: String): String =
    java.net.URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

class SignalClient(
    signalServer: String,
    val peerId: String,
    private val roomName: String,
    private val listener: SignalListener,
    private val baseReconnectDelayMs: Long = 1_000,
    private val maxReconnectDelayMs: Long = 30_000,
    private val fallbackDelayMs: Long = DEFAULT_FALLBACK_DELAY_MS,
    client: OkHttpClient? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val baseHttp = client ?: OkHttpClient()
    private val closed = AtomicBoolean(false)

    // Timers and relay POSTs. Two threads so a slow POST can't hold up timers.
    private val scheduler: ScheduledExecutorService = ScheduledThreadPoolExecutor(2) { runnable ->
        Thread(runnable, "signal-client").apply { isDaemon = true }
    }

    private val transports: List<Transport> = parseSignalServers(signalServer).map { spec ->
        if (spec.relay) RelayTransport(spec.url) else BrokerTransport(spec.url)
    }

    // Transports the daemon has been heard on, first heard first.
    private val routes = HashMap<String, MutableList<Transport>>()
    private var fallback: ScheduledFuture<*>? = null

    fun subscribe() {
        if (closed.get()) return
        if (transports.drop(1).any { it.url == lastAnsweredUrl }) {
            startAll()
            return
        }
        if (transports.size > 1) {
            synchronized(this) { fallback = schedule(fallbackDelayMs) { startAll() } }
        }
        transports.first().start()
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        clearFallback()
        transports.forEach { it.close() }
        scheduler.shutdownNow()
        listener.onClose()
    }

    /** Send a WebRTC signal payload to a peer in the room. Blocks; throws on failure. */
    @Throws(IOException::class)
    fun sendSignal(to: String, data: JsonObject) {
        val targets = synchronized(routes) { routes[to]?.toList() } ?: transports
        var failure: IOException? = null
        for (transport in targets) {
            try {
                transport.send(to, data)
                return
            } catch (err: IOException) {
                failure = err
            }
        }
        throw failure ?: IOException("no signaling transport")
    }

    private fun startAll() {
        clearFallback()
        transports.forEach { it.start() }
    }

    /** Returns whether a fallback was still waiting. */
    private fun clearFallback(): Boolean = synchronized(this) {
        val waiting = fallback != null
        fallback?.cancel(false)
        fallback = null
        waiting
    }

    private fun addRoute(from: String, transport: Transport) {
        synchronized(routes) {
            val known = routes.getOrPut(from) { mutableListOf() }
            if (transport !in known) known.add(transport)
        }
    }

    private fun handleSignal(event: SignalEvent, transport: Transport) {
        addRoute(event.from, transport)
        lastAnsweredUrl = transport.url
        clearFallback()
        transports.forEach { it.markAnswered() }
        listener.onSignal(event)
    }

    // One server being down is not an error while another may still work.
    private fun handleTransportError(transport: Transport, error: Throwable) {
        transport.failed = true
        if (clearFallback()) startAll()
        if (transports.all { it.failed }) listener.onError(error)
    }

    private fun schedule(delayMs: Long, block: () -> Unit): ScheduledFuture<*>? = try {
        scheduler.schedule({ if (!closed.get()) block() }, delayMs, TimeUnit.MILLISECONDS)
    } catch (_: RejectedExecutionException) {
        null // closed
    }

    private fun decodeSignal(from: String, to: String, data: Any?): SignalEvent? =
        (data as? JsonObject)?.let { SignalEvent(from, to, it) }

    private abstract inner class Transport(val url: String, idleTimeoutMs: Long) {
        @Volatile var failed = false
        private val started = AtomicBoolean(false)
        @Volatile private var reconnectAttempt = 0
        @Volatile private var activeCall: Call? = null

        private val streamHttp: OkHttpClient = baseHttp.newBuilder()
            .readTimeout(idleTimeoutMs, TimeUnit.MILLISECONDS)
            .build()

        abstract fun subscribeUrl(): String
        abstract fun handleMessage(event: String, data: String)

        @Throws(IOException::class)
        abstract fun send(to: String, data: JsonObject)
        open fun onStreamOpen() {}

        /** The daemon has answered; stop asking for it. */
        open fun markAnswered() {}

        fun start() {
            if (started.compareAndSet(false, true)) connect()
        }

        open fun close() {
            activeCall?.cancel()
            activeCall = null
        }

        private fun connect() {
            if (closed.get()) return
            val request = Request.Builder()
                .url(subscribeUrl())
                .header("Accept", "text/event-stream")
                .build()
            val call = streamHttp.newCall(request)
            activeCall = call
            // close() may have run between the check above and the assignment.
            if (closed.get()) call.cancel()
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = fail(e)

                override fun onResponse(call: Call, response: Response) {
                    val openedAt = System.nanoTime()
                    var failure: IOException? = null
                    try {
                        response.use { res ->
                            if (!res.isSuccessful) {
                                throw IOException("SSE subscribe failed: ${res.code} ${res.message}")
                            }
                            val body = res.body ?: throw IOException("SSE response has no body")
                            if (closed.get()) return
                            reconnectAttempt = 0
                            failed = false
                            listener.onOpen()
                            onStreamOpen()
                            parseSseStream(body.source()) { event, data ->
                                if (closed.get()) return@parseSseStream false
                                try {
                                    handleMessage(event, data)
                                } catch (_: Exception) {
                                    // Malformed payload — skip
                                }
                                true
                            }
                        }
                    } catch (err: IOException) {
                        failure = err
                    }
                    val livedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - openedAt)
                    val routine = livedMs >= ROUTINE_STREAM_LIFETIME_MS
                    if (failure != null && !routine) fail(failure) else scheduleReconnect(immediately = routine)
                }
            })
        }

        private fun fail(error: IOException) {
            if (closed.get()) return
            handleTransportError(this, error)
            scheduleReconnect(immediately = false)
        }

        private fun scheduleReconnect(immediately: Boolean) {
            if (closed.get()) return
            val delay = min(
                baseReconnectDelayMs * (1L shl min(reconnectAttempt, 20)),
                maxReconnectDelayMs,
            )
            val jitter = if (immediately) 0 else (delay * (0.75 + Random.nextDouble() * 0.5)).toLong()
            reconnectAttempt++
            schedule(jitter) { connect() }
        }
    }

    /** Rambly-style broker: the server tracks rooms and announces new peers. */
    private inner class BrokerTransport(url: String) : Transport(url, idleTimeoutMs = 0) {
        override fun subscribeUrl() =
            "$url/subscribe?id=${urlEncode(peerId)}&room=${urlEncode(roomName)}"

        override fun send(to: String, data: JsonObject) {
            val body = buildJsonObject {
                put("from", peerId)
                put("to", to)
                put("data", data)
            }
            val request = Request.Builder()
                .url("$url/signal?room=${urlEncode(roomName)}")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            baseHttp.newCall(request).execute().use { res ->
                if (!res.isSuccessful) throw IOException("sendSignal failed: ${res.code} ${res.message}")
            }
        }

        override fun handleMessage(event: String, data: String) {
            when (event) {
                "announce" -> {
                    val announced = data.trim()
                    if (announced.isNotEmpty() && announced != peerId) {
                        addRoute(announced, this)
                        listener.onAnnounce(announced)
                    }
                }
                "signal" -> {
                    val payload = json.parseToJsonElement(data) as? JsonObject ?: return
                    val from = (payload["from"] as? JsonPrimitive)?.content ?: return
                    val to = (payload["to"] as? JsonPrimitive)?.content ?: return
                    if (to == peerId) decodeSignal(from, to, payload["data"])?.let { handleSignal(it, this) }
                }
            }
        }
    }

    private inner class PendingBatch {
        val items = mutableListOf<JsonObject>()
        val done = CompletableFuture<Unit>()
    }

    /**
     * Broadcast relay: everyone on the channel sees every message, including
     * the sender. Presence and addressing live in the message envelope.
     */
    private inner class RelayTransport(url: String) : Transport(url, RELAY_IDLE_TIMEOUT_MS) {
        private val pending = HashMap<String, PendingBatch>()
        private val sendLock = Any()
        @Volatile private var answered = false
        private var announceTimer: ScheduledFuture<*>? = null

        override fun subscribeUrl() = "$url/${urlEncode(RELAY_CHANNEL_PREFIX + roomName)}"

        override fun onStreamOpen() = announce(0)

        override fun markAnswered() {
            answered = true
            synchronized(this) { announceTimer?.cancel(false) }
        }

        override fun close() {
            markAnswered()
            synchronized(pending) {
                pending.values.forEach { it.done.completeExceptionally(IOException("signaling closed")) }
                pending.clear()
            }
            super.close()
        }

        override fun send(to: String, data: JsonObject) {
            val batch = synchronized(pending) {
                if (closed.get()) throw IOException("signaling closed")
                val open = pending[to] ?: PendingBatch().also { created ->
                    pending[to] = created
                    schedule(RELAY_BATCH_MS) { flush(to, created) }
                }
                open.items.add(data)
                open
            }
            try {
                batch.done.get()
            } catch (err: ExecutionException) {
                throw err.cause as? IOException ?: IOException(err.cause)
            }
        }

        private fun flush(to: String, batch: PendingBatch) {
            // Taken before sealing the batch, so batches go out in order.
            synchronized(sendLock) {
                synchronized(pending) { if (pending[to] === batch) pending.remove(to) }
                try {
                    for (chunk in chunkSignals(batch.items, RELAY_MAX_BATCH_BYTES)) {
                        postWithRetry(
                            buildJsonObject {
                                put("v", 1)
                                put("t", "signal")
                                put("from", peerId)
                                put("to", to)
                                put("data", JsonArray(chunk))
                            },
                        )
                    }
                    batch.done.complete(Unit)
                } catch (err: Exception) {
                    batch.done.completeExceptionally(err as? IOException ?: IOException(err))
                }
            }
        }

        override fun handleMessage(event: String, data: String) {
            val payload = json.parseToJsonElement(data) as? JsonObject ?: return
            if ((payload["v"] as? JsonPrimitive)?.content != "1") return
            if ((payload["t"] as? JsonPrimitive)?.content != "signal") return
            val from = (payload["from"] as? JsonPrimitive)?.content ?: return
            val to = (payload["to"] as? JsonPrimitive)?.content ?: return
            if (to != peerId || from == peerId) return
            val items = payload["data"] as? JsonArray ?: return
            for (item in items) decodeSignal(from, to, item)?.let { handleSignal(it, this) }
        }

        private fun announce(attempt: Int) {
            if (closed.get() || answered) return
            val delay = ANNOUNCE_DELAYS_MS[min(attempt, ANNOUNCE_DELAYS_MS.size - 1)]
            synchronized(this) {
                announceTimer?.cancel(false)
                announceTimer = schedule(delay) { announce(attempt + 1) }
            }
            val message = buildJsonObject {
                put("v", 1)
                put("t", "announce")
                put("from", peerId)
            }
            // Off this thread: it may be the one reading the stream. A failure
            // needs no handling because the next announce is the retry.
            baseHttp.newCall(postRequest(message)).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {}
                override fun onResponse(call: Call, response: Response) = response.close()
            })
        }

        private fun postRequest(message: JsonObject): Request = Request.Builder()
            .url(subscribeUrl())
            .post(message.toString().toRequestBody("text/plain; charset=utf-8".toMediaType()))
            .build()

        private fun postWithRetry(message: JsonObject) {
            var attempt = 1
            while (true) {
                if (closed.get()) throw IOException("signaling closed")
                var retryAfterMs = 0L
                val failure: IOException = try {
                    baseHttp.newCall(postRequest(message)).execute().use { res ->
                        if (res.isSuccessful) return
                        retryAfterMs = (res.header("Retry-After")?.toLongOrNull() ?: 0) * 1_000
                        val error = IOException("sendSignal failed: ${res.code} ${res.message}")
                        if (res.code != 429 && res.code < 500) attempt = RELAY_SEND_ATTEMPTS
                        error
                    }
                } catch (err: IOException) {
                    err
                }
                if (attempt >= RELAY_SEND_ATTEMPTS) throw failure
                Thread.sleep(min(max(retryAfterMs, 250L shl attempt), RELAY_MAX_RETRY_DELAY_MS))
                attempt++
            }
        }
    }

    companion object {
        // Which server last reached a daemon. When it was a fallback, later
        // connections in this process skip the wait.
        @Volatile private var lastAnsweredUrl: String? = null

        internal fun chunkSignals(items: List<JsonObject>, maxBytes: Int): List<List<JsonObject>> {
            val chunks = mutableListOf<MutableList<JsonObject>>()
            var bytes = 0
            for (item in items) {
                val size = item.toString().toByteArray(Charsets.UTF_8).size + 1
                if (chunks.isEmpty() || bytes + size > maxBytes) {
                    chunks.add(mutableListOf())
                    bytes = 0
                }
                chunks.last().add(item)
                bytes += size
            }
            return chunks
        }

        /**
         * Minimal SSE line-protocol parser; mirrors the web client's
         * `parseSseStream`. Calls [onEvent] per complete event; returning
         * false stops parsing.
         */
        fun parseSseStream(
            source: okio.BufferedSource,
            onEvent: (event: String, data: String) -> Boolean,
        ) {
            var currentEvent = "message"
            val currentData = mutableListOf<String>()
            while (true) {
                val line = source.readUtf8Line() ?: break
                if (line.isEmpty()) {
                    if (currentData.isNotEmpty()) {
                        if (!onEvent(currentEvent, currentData.joinToString("\n"))) return
                    }
                    currentEvent = "message"
                    currentData.clear()
                } else if (line.startsWith("event:")) {
                    currentEvent = line.substring(6).trim()
                } else if (line.startsWith("data:")) {
                    currentData.add(line.substring(5).trimStart())
                }
            }
            if (currentData.isNotEmpty()) onEvent(currentEvent, currentData.joinToString("\n"))
        }
    }
}
