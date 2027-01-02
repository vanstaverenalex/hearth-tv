package com.vanstaveren.hearthtv

import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Presses buttons on this TV through the service Amazon's own phone remote uses. An app can't send arrows or OK
 * to other apps by itself, and Amazon blocks apps from using adb on the same TV, so this is the way in.
 * The TV shows a 4-digit PIN once; after that it knows us by a token.
 * Protocol notes: github.com/AustrianCanvasSociety/firehose-remote, docs/protocol.md.
 * Every call here uses the network: never from the main thread.
 */
class TvRemote(
    private val host: String,
    private val secure: Boolean = true,
    private val port: Int = 8080,
    private val wakePort: Int = 8009,
) {
    class Refused(val code: Int, message: String) : IOException(message)

    /** Starts the service (it sleeps until asked) and lights the screen. Fine to call when it's already up. */
    fun wake() {
        try {
            Socket().use { s ->
                s.connect(InetSocketAddress(host, wakePort), 1500); s.soTimeout = 1500
                s.getOutputStream().write("POST /apps/FireTVRemote HTTP/1.1\r\nHost: $host:$wakePort\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                s.getInputStream().read()
            }
        } catch (_: IOException) {}
    }

    /** The TV puts a PIN on its screen (good for 5 minutes). */
    fun showPin() { started { post("/v1/FireTV/pin/display", """{"friendlyName":"Vale"}""", null) } }

    /** Trades the PIN for the token. Null means the PIN was wrong. */
    fun token(pin: String): String? {
        require(pin.length == 4 && pin.all { it.isDigit() })
        repeat(4) { i ->
            val said = try { description(post("/v1/FireTV/pin/verify", """{"pin":"$pin"}""", null)) } catch (e: Refused) { return null }
            if (said != "OK") return said.takeIf { it.isNotEmpty() && ' ' !in it }
            if (i < 3) Thread.sleep(1000)           // "OK" means it took the PIN but the token isn't ready yet
        }
        return null
    }

    fun press(key: String, token: String) = started {
        when (key) {
            // OK is held for a moment, as a finger would; the rest are single presses.
            "ok" -> {
                post("/v1/FireTV?action=select", """{"keyActionType":"keyDown"}""", token)
                try { Thread.sleep(80) } finally { post("/v1/FireTV?action=select", """{"keyActionType":"keyUp"}""", token) }
            }
            "play" -> post("/v1/media?action=play", null, token)
            "rewind" -> post("/v1/media?action=scan", scan("back"), token)
            "forward" -> post("/v1/media?action=scan", scan("forward"), token)
            else -> post("/v1/FireTV?action=" + (ACTIONS[key] ?: throw IllegalArgumentException(key)), null, token)
        }
        Unit
    }

    /** Home held down, as on the remote: Fire TV opens its quick settings. */
    fun holdHome(token: String) = started {
        post("/v1/FireTV?action=home", """{"keyActionType":"keyDown"}""", token)
        try { Thread.sleep(900) } finally { post("/v1/FireTV?action=home", """{"keyActionType":"keyUp"}""", token) }
        Unit
    }

    private fun scan(way: String) = """{"direction":"$way","durationInSeconds":"10","speed":"1"}"""

    /** Runs the request; if nothing is listening yet, wakes the service and tries again for a few seconds. */
    private fun <T> started(work: () -> T): T {
        try { return work() } catch (e: Refused) { throw e } catch (_: IOException) { wake() }
        var last: IOException? = null
        repeat(6) {
            Thread.sleep(500)
            try { return work() } catch (e: Refused) { throw e } catch (e: IOException) { last = e }
        }
        throw last ?: IOException("no answer")
    }

    private fun post(path: String, body: String?, token: String?): String {
        val c = URL("${if (secure) "https" else "http"}://$host:$port$path").openConnection() as HttpURLConnection
        if (c is HttpsURLConnection) { c.sslSocketFactory = ownCertificate; c.setHostnameVerifier { name, _ -> name == host } }
        try {
            c.requestMethod = "POST"; c.connectTimeout = 1500; c.readTimeout = 3000; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.setRequestProperty("X-Api-Key", "0987654321")      // the same on every Fire TV; the token is the real key
            token?.let { c.setRequestProperty("X-Client-Token", it) }
            c.outputStream.use { it.write((body ?: "").toByteArray()) }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code >= 400) throw Refused(code, "$code ${description(text)}")
            return text
        } finally { c.disconnect() }
    }

    companion object {
        private val ACTIONS = mapOf("up" to "dpad_up", "down" to "dpad_down", "left" to "dpad_left", "right" to "dpad_right",
            "back" to "back", "volume_up" to "volume_up", "volume_down" to "volume_down", "mute" to "mute")
        val KEYS = listOf("up", "down", "left", "right", "ok", "back", "play", "rewind", "forward", "volume_up", "volume_down", "mute")

        private val said = Regex("\"description\"\\s*:\\s*\"([^\"]*)\"")
        fun description(json: String) = said.find(json)?.groupValues?.get(1).orEmpty()

        /** The TV signs its own certificate. Used only for calls from this TV to itself, never for anything outside. */
        private val ownCertificate by lazy {
            val any = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) {}
                override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {}
                override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            }
            SSLContext.getInstance("TLS").apply { init(null, arrayOf(any), SecureRandom()) }.socketFactory
        }
    }
}
