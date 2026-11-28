package com.ultron.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread
import java.util.Collections

/** Runs UltronBrain's tool loop against a fake Messages API to check request shape and tool round-trip. */
class BrainLoopTest {

    @Test
    fun toolLoopRoundTrip() {
        val bodies = Collections.synchronizedList(ArrayList<String>())
        val server = ServerSocket(0)
        fun replyFor(n: Int) = if (n == 1) """
                {"id":"msg_1","type":"message","role":"assistant","model":"claude-opus-5-5",
                 "content":[{"type":"thinking","thinking":"","signature":"sig"},
                            {"type":"tool_use","id":"toolu_1","name":"open_app","input":{"name":"Instagram"}}],
                 "stop_reason":"tool_use","stop_sequence":null,
                 "usage":{"input_tokens":10,"output_tokens":5}}
            """ else """
                {"id":"msg_2","type":"message","role":"assistant","model":"claude-opus-5-5",
                 "content":[{"type":"text","text":"[happy] Instagram khol diya!"}],
                 "stop_reason":"end_turn","stop_sequence":null,
                 "usage":{"input_tokens":20,"output_tokens":7}}
            """
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val sock = try { server.accept() } catch (e: Exception) { break }
                thread(isDaemon = true) {
                    sock.use { so ->
                        val inp = so.getInputStream().buffered()
                        val out = so.getOutputStream()
                        while (true) {
                            val headers = StringBuilder()
                            while (!headers.endsWith("\r\n\r\n")) {
                                val c = inp.read(); if (c < 0) return@thread
                                headers.append(c.toChar())
                            }
                            val len = Regex("(?i)content-length: *(\\d+)").find(headers)?.groupValues?.get(1)?.toInt() ?: 0
                            val buf = ByteArray(len); var r = 0
                            while (r < len) { val k = inp.read(buf, r, len - r); if (k < 0) break; r += k }
                            bodies.add(String(buf, Charsets.UTF_8))
                            val bytes = replyFor(bodies.size).toByteArray()
                            out.write("HTTP/1.1 200 OK\r\ncontent-type: application/json\r\ncontent-length: ${bytes.size}\r\n\r\n".toByteArray())
                            out.write(bytes); out.flush()
                        }
                    }
                }
            }
        }
        try {
            val calls = ArrayList<Pair<String, Map<String, Any?>>>()
            val brain = UltronBrain({
                BrainConfig("test-key", "claude-opus-5-5", "Ravi", "http://127.0.0.1:${server.localPort}")
            }) { name, input -> calls.add(name to input); ToolOutcome("OK: opened Instagram") }

            val reply = brain.ask("instagram kholo yaar")
            println("REPLY: $reply")
            bodies.forEachIndexed { i, b -> println("REQUEST ${i + 1}: ${b.take(600)}…") }

            assertEquals("[happy] Instagram khol diya!", reply)
            assertEquals(listOf("open_app" to mapOf("name" to "Instagram")), calls)
            assertEquals(2, bodies.size)
            val first = bodies[0]
            assertTrue(first.contains("\"model\":\"claude-opus-5-5\""))
            assertTrue(first.contains("web_search_20260209"))
            assertTrue(first.contains("\"fallbacks\":\"default\""))
            assertTrue(first.contains("\"effort\":\"low\""))
            val second = bodies[1]
            assertTrue("tool_result sent back", second.contains("\"tool_result\"") && second.contains("toolu_1"))
            assertTrue("thinking block replayed", second.contains("\"signature\":\"sig\""))
        } finally {
            server.close()
        }
    }

    @Test
    fun emotionTagParsing() {
        val (e, t) = Emotion.split("[excited] Arre wah, India jeet gaya!")
        assertEquals(Emotion.EXCITED, e)
        assertEquals("Arre wah, India jeet gaya!", t)
        assertEquals(Emotion.CALM, Emotion.split("no tag here").first)
    }
}
