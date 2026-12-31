package app.clawkietalkie

import app.clawkietalkie.rtc.SignalClient
import app.clawkietalkie.rtc.SignalEvent
import app.clawkietalkie.rtc.SignalListener
import app.clawkietalkie.rtc.SignalServerSpec
import app.clawkietalkie.rtc.parseSignalServers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Tiny HTTP server: GET opens an SSE stream, POST is handed to the test. */
private class FakeServer(private val streamStatus: Int = 200) {
    data class Post(val path: String, val type: String, val body: JsonObject)

    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val streams = CopyOnWriteArrayList<Socket>()
    val streamPaths = LinkedBlockingQueue<String>()
    val posts = LinkedBlockingQueue<Post>()
    val url = "http://127.0.0.1:${socket.localPort}"
    @Volatile var rejectSignals = 0

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { handle(client) } }
            }
        }
    }

    private fun handle(client: Socket) {
        val input = client.getInputStream().buffered()
        fun line(): String {
            val out = StringBuilder()
            while (true) {
                val c = input.read()
                if (c == -1 || c == '\n'.code) return out.toString().trimEnd('\r')
                out.append(c.toChar())
            }
        }
        val (method, path) = line().split(' ')
        val headers = generateSequence { line().takeIf { it.isNotEmpty() } }
            .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        if (method == "GET") {
            if (streamStatus != 200) return reply(client, streamStatus)
            client.getOutputStream().write(
                "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n:ok\n\n".toByteArray(),
            )
            streams.add(client)
            streamPaths.add(path)
            return
        }
        val bytes = ByteArray(headers.getValue("content-length").toInt())
        java.io.DataInputStream(input).readFully(bytes)
        val body = Json.parseToJsonElement(String(bytes)).jsonObject
        if (body["t"]?.jsonPrimitive?.content == "signal" && rejectSignals > 0) {
            rejectSignals--
            return reply(client, 429)
        }
        posts.add(Post(path, headers["content-type"].orEmpty(), body))
        reply(client, 201)
    }

    private fun reply(client: Socket, status: Int) {
        client.getOutputStream().write("HTTP/1.1 $status X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        client.close()
    }

    fun push(frame: String) = streams.forEach { it.getOutputStream().write("$frame\n\n".toByteArray()) }

    fun close() {
        streams.forEach { it.close() }
        socket.close()
    }
}

class SignalClientTest {
    private val servers = mutableListOf<FakeServer>()
    private val clients = mutableListOf<SignalClient>()
    private val signals = LinkedBlockingQueue<SignalEvent>()
    private val errors = LinkedBlockingQueue<Throwable>()

    private fun server(status: Int = 200) = FakeServer(status).also { servers.add(it) }

    private fun client(signalServer: String, fallbackDelayMs: Long = 60_000) = SignalClient(
        signalServer = signalServer,
        peerId = "phone-1",
        roomName = "host-a:session",
        fallbackDelayMs = fallbackDelayMs,
        baseReconnectDelayMs = 20,
        listener = object : SignalListener {
            override fun onSignal(event: SignalEvent) { signals.add(event) }
            override fun onError(error: Throwable) { errors.add(error) }
        },
    ).also { clients.add(it) }

    @After
    fun tearDown() {
        clients.forEach { it.close() }
        servers.forEach { it.close() }
    }

    private fun <T> LinkedBlockingQueue<T>.next(): T = poll(4, TimeUnit.SECONDS).also { assertNotNull(it) }!!

    private fun relaySignal(to: String, vararg sdp: String) =
        """data: {"v":1,"t":"signal","from":"host-a","to":"$to","data":[${sdp.joinToString(",") { """{"sdp":"$it"}""" }}]}"""

    @Test
    fun parsesServerList() {
        assertEquals(
            listOf(SignalServerSpec(true, "https://a.example"), SignalServerSpec(false, "https://b.example")),
            parseSignalServers("relay+https://a.example/, https://b.example"),
        )
    }

    @Test
    fun relayAnnouncesUntilAnsweredAndRoutesByEnvelope() {
        val relay = server()
        val broker = server()
        val client = client("relay+${relay.url},${broker.url}")
        client.subscribe()

        assertEquals("/clawkie-host-a%3Asession", relay.streamPaths.next())
        repeat(2) {
            val announce = relay.posts.next()
            assertEquals("announce", announce.body["t"]!!.jsonPrimitive.content)
            assertTrue(announce.type.startsWith("text/plain"))
        }
        relay.push(relaySignal("phone-2", "not-mine"))
        relay.push(relaySignal("phone-1", "one", "two"))
        assertEquals("one", signals.next().data["sdp"]!!.jsonPrimitive.content)
        assertEquals("two", signals.next().data["sdp"]!!.jsonPrimitive.content)

        relay.rejectSignals = 1
        client.sendSignal("host-a", buildJsonObject { put("type", "answer") })
        val sent = relay.posts.next().body
        assertEquals("host-a", sent["to"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive("answer"), sent["data"]!!.jsonArray[0].jsonObject["type"])

        assertNull(relay.posts.poll(2_500, TimeUnit.MILLISECONDS))
        assertTrue(broker.streamPaths.isEmpty())
    }

    @Test
    fun fallsBackToBrokerWhenNobodyAnswersOnRelay() {
        val relay = server()
        val broker = server()
        val client = client("relay+${relay.url},${broker.url}", fallbackDelayMs = 100)
        client.subscribe()
        assertEquals("/subscribe?id=phone-1&room=host-a%3Asession", broker.streamPaths.next())
        broker.push("""event: signal${"\n"}data: {"from":"host-a","to":"phone-1","data":{"type":"offer"}}""")
        signals.next()
        client.sendSignal("host-a", buildJsonObject { put("type", "answer") })
        assertEquals("/signal?room=host-a%3Asession", broker.posts.next().path)
    }

    @Test
    fun relayOutageFallsBackAtOnceWithoutAnError() {
        val broker = server()
        client("relay+${server(503).url},${broker.url}").subscribe()
        broker.streamPaths.next()
        assertTrue(errors.isEmpty())
    }

    @Test
    fun chunksStayUnderTheByteLimit() {
        val items = List(30) { i -> buildJsonObject { put("candidate", "$i-" + "x".repeat(900)) } }
        val chunks = SignalClient.chunkSignals(items, 12_000)
        assertEquals(items, chunks.flatten())
        assertTrue(chunks.all { JsonArray(it).toString().length < 12_100 })
    }
}
