package com.vanstaveren.hearthtv

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A pretend Fire TV: checks we send what Amazon's own remote sends. */
class TvRemoteTest {
    private val asked = java.util.Collections.synchronizedList(ArrayList<String>())
    private var verify = ArrayDeque(listOf("OK", "aToken"))
    private val tv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            val body = x.requestBody.bufferedReader().readText()
            asked += "${x.requestURI} $body ${x.requestHeaders.getFirst("X-Client-Token") ?: "-"}"
            val token = x.requestHeaders.getFirst("X-Client-Token")
            val (code, say) = when {
                x.requestHeaders.getFirst("X-Api-Key") != "0987654321" -> 403 to "missing api key"
                x.requestURI.path.endsWith("pin/verify") -> if ("1234" in body) 200 to verify.removeFirst() else 403 to "invalid"
                x.requestURI.path.endsWith("pin/display") -> 200 to "OK"
                token != "aToken" -> 403 to "missing client token"
                else -> 200 to "OK"
            }
            val out = """{"description":"$say"}""".toByteArray()
            x.sendResponseHeaders(code, out.size.toLong()); x.responseBody.use { it.write(out) }
        }
        start()
    }
    private val remote = TvRemote("127.0.0.1", secure = false, port = tv.address.port, wakePort = 1)

    @After fun stop() = tv.stop(0)

    @Test fun pairsAndWaitsForTheToken() {
        remote.showPin()
        assertEquals("aToken", remote.token("1234"))
        assertTrue(asked[0].startsWith("/v1/FireTV/pin/display {\"friendlyName\":\"Vale\"}"))
    }

    @Test fun wrongPinGivesNoToken() = assertNull(remote.token("9999"))

    @Test fun pressesLikeTheRealRemote() {
        for (k in listOf("up", "ok", "play", "rewind", "volume_down")) remote.press(k, "aToken")
        assertEquals(listOf(
            "/v1/FireTV?action=dpad_up  aToken",
            "/v1/FireTV?action=select {\"keyActionType\":\"keyDown\"} aToken",
            "/v1/FireTV?action=select {\"keyActionType\":\"keyUp\"} aToken",
            "/v1/media?action=play  aToken",
            "/v1/media?action=scan {\"direction\":\"back\",\"durationInSeconds\":\"10\",\"speed\":\"1\"} aToken",
            "/v1/FireTV?action=volume_down  aToken"), asked.toList())
    }

    @Test fun everyKeyIsKnown() = TvRemote.KEYS.forEach { remote.press(it, "aToken") }

    @Test fun sayWhenTheTvForgotUs() {
        try { remote.press("up", "old"); throw AssertionError("should refuse") } catch (e: TvRemote.Refused) { assertEquals(403, e.code) }
    }
}
