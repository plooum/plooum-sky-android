// The app's only HTTP client: Launch Library 2 for the launches, CelesTrak for the satellites' orbits.
package fr.plooum.sky.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

private const val TIMEOUT_MS = 20_000
private const val MAX_RESPONSE = 2 * 1024 * 1024
private const val USER_AGENT = "PlooumSky/1.0 (Android; +https://github.com/plooum/plooum-sky-android)"

/** GET with a 20 s timeout and a 2 MB limit; throws on an HTTP error (429 included). */
fun httpGet(url: String, accept: String = "application/json"): String {
    val conn = URL(url).openConnection() as HttpURLConnection
    try {
        conn.connectTimeout = TIMEOUT_MS
        conn.readTimeout = TIMEOUT_MS
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Accept", accept)
        val code = conn.responseCode
        if (code !in 200..299) throw IOException("HTTP $code")
        conn.inputStream.use { input ->
            val bytes = input.readAtMost(MAX_RESPONSE + 1)
            if (bytes.size > MAX_RESPONSE) throw IOException("response too large")
            return String(bytes, Charsets.UTF_8)
        }
    } finally {
        conn.disconnect()
    }
}

private fun InputStream.readAtMost(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    while (out.size() < limit) {
        val n = read(buf, 0, minOf(buf.size, limit - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
