package inc.`fun`.joyride.antigravity

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** Model/login galti — sandesh user ko dikh sakta hai, isliye
 *  isme token/key kabhi mat daalo. */
class ModelCallException(message: String) : Exception(message)

/** Chhota HTTP madadgaar: seema-band padhai, redirect band
 *  (token dusre pate par khud nahi ghumega). */
object Http {

    data class Result(val code: Int, val text: String)

    fun post(
        url: String,
        body: String,
        contentType: String,
        headers: Map<String, String> = emptyMap(),
        readTimeoutMs: Int = 120_000
    ): Result = request(url, "POST", body, contentType, headers, readTimeoutMs)

    fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        readTimeoutMs: Int = 60_000
    ): Result = request(url, "GET", null, null, headers, readTimeoutMs)

    private fun request(
        url: String,
        method: String,
        body: String?,
        contentType: String?,
        headers: Map<String, String>,
        readTimeoutMs: Int
    ): Result {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 30_000
            connection.readTimeout = readTimeoutMs
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            for ((name, value) in headers) {
                connection.setRequestProperty(name, value)
            }
            if (body != null) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                connection.doOutput = true
                if (contentType != null) {
                    connection.setRequestProperty("Content-Type", contentType)
                }
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val code = connection.responseCode
            val stream: InputStream? = try {
                if (code in 200..299) connection.inputStream else connection.errorStream
            } catch (ignored: Throwable) {
                null
            }
            val text = if (stream == null) "" else readBounded(stream, 4_000_000)
            return Result(code, text)
        } finally {
            try {
                connection.disconnect()
            } catch (ignored: Throwable) {
            }
        }
    }

    private fun readBounded(stream: InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        stream.use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (out.size() + read > maxBytes) {
                    out.write(buffer, 0, maxBytes - out.size())
                    break
                }
                out.write(buffer, 0, read)
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    /** Server ki galti se saaf wajah nikalo, rahasya mita kar. */
    fun errorText(code: Int, body: String, secrets: List<String>): String {
        var message = ""
        try {
            val root = org.json.JSONObject(body)
            val error = root.optJSONObject("error")
            if (error != null) {
                message = error.optString("message").trim()
                val status = error.optString("status").trim()
                if (status.isNotBlank() && !message.contains(status)) {
                    message = if (message.isBlank()) status else "$status: $message"
                }
            }
            if (message.isBlank()) {
                message = root.optString("error_description").trim()
            }
            if (message.isBlank()) {
                message = root.optString("error").trim()
            }
        } catch (ignored: Throwable) {
        }
        if (message.isBlank()) message = body.trim().take(300)
        for (secret in secrets) {
            if (secret.length >= 8) message = message.replace(secret, "***")
        }
        return "HTTP $code" + if (message.isBlank()) "" else ": " + message.take(500)
    }
}
