package com.vanstaveren.hearthtv

import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A pretend Fire TV: checks we send what Amazon's own remote sends. */
class TvRemoteTest {
    private val asked = java.util.Collections.synchronizedList(ArrayList<String>())
    private var verify = ArrayDeque(listOf("OK", "aToken"))
    private val tv = ServerSocket(0, 20, java.net.InetAddress.getByName("127.0.0.1"))
    private val server = thread(isDaemon = true) {
        while (!tv.isClosed) try { tv.accept().use(::answer) } catch (_: java.io.IOException) {}
    }

    private fun answer(s: Socket) {
        val input = s.getInputStream()
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) { val b = input.read(); if (b < 0) return; head.append(b.toChar()) }
        val lines = head.lines()
        fun header(n: String) = lines.firstOrNull { it.startsWith("$n:", ignoreCase = true) }?.substringAfter(":")?.trim()
        val body = ByteArray(header("Content-Length")?.toInt() ?: 0).also { var n = 0; while (n < it.size) n += input.read(it, n, it.size - n) }.decodeToString()
        val path = lines[0].split(" ")[1]
        val token = header("X-Client-Token")
        asked += "$path $body ${token ?: "-"}"
        val (code, say) = when {
            header("X-Api-Key") != "0987654321" -> 403 to "missing api key"
            path.endsWith("pin/verify") -> if ("1234" in body) 200 to verify.removeFirst() else 403 to "invalid"
            path.endsWith("pin/display") -> 200 to "OK"
            token != "aToken" -> 403 to "missing client token"
            else -> 200 to "OK"
        }
        val out = """{"description":"$say"}"""
        s.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Length: ${out.length}\r\nConnection: close\r\n\r\n$out".toByteArray())
    }

    private val remote = TvRemote("127.0.0.1", secure = false, port = tv.localPort, wakePort = 1)

    @After fun stop() = tv.close()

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

    @Test fun holdsHome() {
        remote.holdHome("aToken")
        assertEquals(listOf(
            "/v1/FireTV?action=home {\"keyActionType\":\"keyDown\"} aToken",
            "/v1/FireTV?action=home {\"keyActionType\":\"keyUp\"} aToken"), asked.toList())
    }

    @Test fun everyKeyIsKnown() = TvRemote.KEYS.forEach { remote.press(it, "aToken") }

    @Test fun sayWhenTheTvForgotUs() {
        try { remote.press("up", "old"); throw AssertionError("should refuse") } catch (e: TvRemote.Refused) { assertEquals(403, e.code) }
    }
}
