package com.ultron.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.json.JSONObject
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread
import java.util.Collections

/** Runs UltronBrain's tool loop against a fake Ultron backend (/chat) to check request shape and tool round-trip. */
class BrainLoopTest {

    @Test
    fun toolLoopRoundTrip() {
        val bodies = Collections.synchronizedList(ArrayList<String>())
        val heads = Collections.synchronizedList(ArrayList<String>())
        val server = ServerSocket(0)
        fun replyFor(n: Int) = if (n == 1) """
                {"id":"c1","object":"chat.completion","model":"openai/gpt-oss-120b",
                 "choices":[{"index":0,"finish_reason":"tool_calls","message":{"role":"assistant","content":null,
                   "reasoning":"user wants instagram",
                   "tool_calls":[{"id":"call_1","type":"function","function":{"name":"open_app","arguments":"{\"name\":\"Instagram\"}"}}]}}]}
            """ else """
                {"id":"c2","object":"chat.completion","model":"openai/gpt-oss-120b",
                 "choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant",
                   "content":"[happy] Instagram khol diya! 【1†source】 https://x.com[calm] Aur kuch?"}}]}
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
                            bodies.add(String(buf, Charsets.UTF_8)); heads.add(headers.toString())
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
            val saved = ArrayList<Triple<String, String, String>>()
            val store = object : TurnStore {
                override fun turns(userId: String) = listOf("user" to "mera naam Ravi hai", "assistant" to "[happy] Namaste Ravi!")
                override fun addTurn(userId: String, user: String, reply: String) { saved.add(Triple(userId, user, reply)) }
                override fun clearTurns(userId: String) {}
            }
            val brain = UltronBrain({
                BrainConfig("http://127.0.0.1:${server.localPort}", appToken = "tok", userName = "Ravi",
                    userId = "ravi", memories = listOf("Ravi ko cricket pasand hai"))
            }, store) { name, input -> calls.add(name to input); ToolOutcome("OK: opened Instagram") }

            val reply = brain.ask("instagram kholo yaar")
            println("REPLY: $reply")
            bodies.forEachIndexed { i, b -> println("REQUEST ${i + 1}: ${b.take(900)}…") }

            assertEquals("[happy] Instagram khol diya! Aur kuch?", reply)
            assertEquals(listOf("open_app" to mapOf("name" to "Instagram")), calls)
            assertEquals(2, bodies.size)
            val first = JSONObject(bodies[0])
            assertTrue("posts to backend /chat", heads[0].startsWith("POST /chat "))
            assertTrue("app token sent", heads[0].contains("X-App-Token: tok", ignoreCase = true))
            assertTrue("no model or key chosen by the app", !first.has("model") && !heads[0].contains("Authorization", ignoreCase = true))
            val tools = first.getJSONArray("tools")
            assertEquals("browser_search", tools.getJSONObject(0).getString("type"))
            assertTrue((0 until tools.length()).any { tools.getJSONObject(it).optJSONObject("function")?.optString("name") == "remember" })
            val msgs = first.getJSONArray("messages")
            assertTrue("memories in system prompt", msgs.getJSONObject(0).getString("content").contains("Ravi ko cricket pasand hai"))
            assertEquals("saved chat loaded from mind", "mera naam Ravi hai", msgs.getJSONObject(1).getString("content"))
            assertEquals("instagram kholo yaar", msgs.getJSONObject(3).getString("content"))
            val second = JSONObject(bodies[1]).getJSONArray("messages")
            val toolMsg = second.getJSONObject(second.length() - 1)
            assertEquals("tool", toolMsg.getString("role"))
            assertEquals("call_1", toolMsg.getString("tool_call_id"))
            assertEquals("OK: opened Instagram", toolMsg.getString("content"))
            assertTrue("assistant tool call replayed", second.getJSONObject(second.length() - 2).has("tool_calls"))
            assertEquals(listOf(Triple("ravi", "instagram kholo yaar", "[happy] Instagram khol diya! Aur kuch?")), saved)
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
