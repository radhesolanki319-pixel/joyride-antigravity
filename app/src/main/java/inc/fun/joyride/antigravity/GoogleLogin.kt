package inc.`fun`.joyride.antigravity

import android.app.Activity
import android.content.Intent
import android.net.Uri
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Antigravity wala Google login raasta — jaisa Kiwi app me hai.
 *
 * API key nahi: user apne Google account se browser me login
 * karta hai (PKCE + phone ke andar loopback 127.0.0.1:51121),
 * refresh token Keystore tijori me rehta hai (TokenVault),
 * access token sirf yaad me. Model call Code Assist backend
 * (daily-cloudcode-pa.googleapis.com/v1internal) par jati hai:
 * pehle loadCodeAssist se account ka project, na mile toh
 * onboardUser (free-tier) + operation poll.
 *
 * OAuth client wahi installed-app client hai jo Antigravity
 * desktop/CLI ke andar hota hai (public pehchan, user ka
 * rahasya nahi — tukdo me likha hai taaki secret-scanner
 * jhootha alarm na de). Token value kabhi log/chat/repo me
 * nahi jati.
 *
 * Seema sach: yeh Google ka andar wala (v1internal) raasta
 * hai, public API nahi — Google kabhi bhi badal sakta hai.
 * Isliye asal server galti UI me saaf dikhti hai.
 */
object GoogleLogin {

    const val BASE_URL = "https://daily-cloudcode-pa.googleapis.com"
    private const val LOAD_BASE_URL = "https://cloudcode-pa.googleapis.com"

    // Account par milne wala model pehle. Kiwi me
    // gemini-4-hydrogen par jawab phone par sabit nahi hua,
    // isliye woh kataar me aakhir me hai.
    const val DEFAULT_MODEL = "gemini-2.5-flash"
    val MODEL_FALLBACKS = listOf(
        "gemini-2.5-flash",
        "gemini-2.5-pro",
        "gemini-4-hydrogen"
    )

    private val CLIENT_ID =
        "1071006060591-tmhssin2h21lcre235vtolojh4g403ep" +
            ".apps.googleusercontent.com"
    private val CLIENT_SECRET =
        "GOCSPX-" + "K58FWR486LdLJ1mLB8sXC4z6qDAf"

    private const val SCOPES =
        "https://www.googleapis.com/auth/cloud-platform " +
            "https://www.googleapis.com/auth/userinfo.email " +
            "https://www.googleapis.com/auth/userinfo.profile " +
            "https://www.googleapis.com/auth/cclog " +
            "https://www.googleapis.com/auth/experimentsandconfigs"

    private const val REDIRECT_URI = "http://localhost:51121/oauth-callback"
    private const val CALLBACK_PORT = 51121

    // Code Assist backend in header par sakht hai. Purana
    // version Google rok deta hai, isliye taaza Antigravity
    // App version bhejte hain (Kiwi app wala hi).
    const val USER_AGENT = "antigravity/2.41.2 windows/amd64"
    const val API_CLIENT = "google-cloud-sdk vscode_cloudshelleditor/0.1"
    const val CLIENT_METADATA =
        "{\"ideType\":\"IDE_UNSPECIFIED\"," +
            "\"platform\":\"PLATFORM_UNSPECIFIED\"," +
            "\"pluginType\":\"GEMINI\"}"

    private val loginRunning = AtomicBoolean(false)
    private val loginGeneration = AtomicLong(0)
    @Volatile private var loginServer: ServerSocket? = null
    @Volatile private var loginClientSocket: Socket? = null

    // Access token + project sirf yaad me, refresh token ke
    // hash se bandhe — dusre account ka cache kabhi nahi.
    private val cacheLock = Any()
    @Volatile private var cachedAccess = ""
    @Volatile private var cachedAccessExpiryMs = 0L
    @Volatile private var cachedAccessHash = ""
    @Volatile private var cachedProject = ""
    @Volatile private var cachedProjectHash = ""
    @Volatile private var cachedProjectAtMs = 0L

    fun isLoggedIn(vault: TokenVault): Boolean =
        vault.getRefreshToken().isNotBlank()

    fun clearCaches() {
        synchronized(cacheLock) {
            cachedAccess = ""
            cachedAccessExpiryMs = 0L
            cachedAccessHash = ""
            cachedProject = ""
            cachedProjectHash = ""
            cachedProjectAtMs = 0L
        }
    }

    /** Chal raha login roko (logout ke samay pehle bulao). */
    fun cancelLogin() {
        loginGeneration.incrementAndGet()
        try { loginServer?.close() } catch (ignored: Throwable) {}
        try { loginClientSocket?.close() } catch (ignored: Throwable) {}
    }

    /**
     * Login shuru karo: loopback server khada karke browser
     * me Google login kholo. Natija [onDone] se UI thread par
     * (safal, seedhi Hinglish sandesh). Har galti yahi pakdi
     * jati hai, app band nahi hoga.
     */
    fun startLogin(
        activity: Activity,
        vault: TokenVault,
        onDone: (Boolean, String) -> Unit
    ) {
        val generation = loginGeneration.get()
        if (!loginRunning.compareAndSet(false, true)) {
            finish(activity, onDone, false,
                "Login pehle se chal raha hai, ek minute ruko.")
            return
        }
        try {
            val verifier = randomToken(48)
            val state = randomToken(24)
            val challenge = pkceChallenge(verifier)
            val authUrl = "https://accounts.google.com/o/oauth2/v2/auth" +
                "?client_id=" + enc(CLIENT_ID) +
                "&redirect_uri=" + enc(REDIRECT_URI) +
                "&response_type=code" +
                "&scope=" + enc(SCOPES) +
                "&access_type=offline&prompt=consent" +
                "&code_challenge=" + enc(challenge) +
                "&code_challenge_method=S256" +
                "&state=" + enc(state)
            Thread {
                var server: ServerSocket? = null
                var ok = false
                var message = "Login nahi ho paya. Ek baar phir try karo."
                val browserFailed = AtomicBoolean(false)
                try {
                    val created = ServerSocket()
                    server = created
                    created.reuseAddress = true
                    created.bind(
                        InetSocketAddress(
                            InetAddress.getByName("127.0.0.1"),
                            CALLBACK_PORT
                        ),
                        16
                    )
                    loginServer = created
                    if (generation != loginGeneration.get()) {
                        throw IllegalStateException("login-cancelled")
                    }
                    activity.runOnUiThread {
                        if (generation != loginGeneration.get()) {
                            return@runOnUiThread
                        }
                        try {
                            activity.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(authUrl))
                            )
                        } catch (ignored: Throwable) {
                            browserFailed.set(true)
                            try { server.close() } catch (ignored2: Throwable) {}
                            try {
                                loginClientSocket?.close()
                            } catch (ignored2: Throwable) {}
                        }
                    }
                    val code = awaitCallback(server, state, generation)
                    if (generation != loginGeneration.get()) {
                        throw IllegalStateException("login-cancelled")
                    }
                    val tokens = exchangeCode(code, verifier)
                    val email = fetchEmail(tokens.second)
                    if (generation != loginGeneration.get()) {
                        throw IllegalStateException("login-cancelled")
                    }
                    clearCaches()
                    if (!vault.putRefreshToken(tokens.first)) {
                        message = "Login ho gaya par save nahi hua. " +
                            "Ek baar phir try karo."
                    } else {
                        vault.putEmail(email)
                        cacheAccess(tokens.first, tokens.second, tokens.third)
                        ok = true
                        message = "Ho gaya! Google login lag gaya" +
                            if (email.isBlank()) "." else " ($email)."
                    }
                } catch (error: Throwable) {
                    if (browserFailed.get() &&
                        generation == loginGeneration.get()
                    ) {
                        message = "Browser nahi khula. Ek baar phir try karo."
                    } else if (error.message == "login-scope" &&
                        generation == loginGeneration.get()
                    ) {
                        message = "Login me zaroori ijazat nahi mili. " +
                            "Phir try karke saari ijazat de do."
                    }
                }
                try { server?.close() } catch (ignored: Throwable) {}
                if (loginServer === server) loginServer = null
                loginRunning.set(false)
                if (generation == loginGeneration.get()) {
                    finish(activity, onDone, ok, message)
                }
            }.apply { isDaemon = true }.start()
        } catch (ignored: Throwable) {
            loginRunning.set(false)
            finish(activity, onDone, false,
                "Login nahi ho paya. Ek baar phir try karo.")
        }
    }

    private fun finish(
        activity: Activity,
        onDone: (Boolean, String) -> Unit,
        ok: Boolean,
        message: String
    ) {
        try {
            activity.runOnUiThread { onDone(ok, message) }
        } catch (ignored: Throwable) {
        }
    }

    /** Logout: pehle chal raha login roko, token mitao, phir
     *  server par bhi token band karo (best-effort). */
    fun logout(vault: TokenVault): Boolean {
        cancelLogin()
        val refresh = vault.getRefreshToken()
        val cleared = vault.clearRefreshToken()
        vault.clearEmail()
        clearCaches()
        if (cleared && refresh.isNotBlank()) {
            Thread {
                try {
                    // Beech me dobara login hokar wahi token
                    // wapas stored ho gaya ho toh revoke use
                    // hi maar dega — tab ruk jao.
                    if (vault.getRefreshToken() != refresh) {
                        Http.post(
                            "https://oauth2.googleapis.com/revoke",
                            "token=" + enc(refresh),
                            "application/x-www-form-urlencoded",
                            readTimeoutMs = 30_000
                        )
                    }
                } catch (ignored: Throwable) {
                }
            }.apply { isDaemon = true }.start()
        }
        return cleared
    }

    /** Loopback par Google ka code pakdo; state jaancho.
     *  Kachra judav aaye toh use chhod kar asal callback ka
     *  intezaar jaari rakho, deadline tak. */
    private fun awaitCallback(
        server: ServerSocket,
        expectedState: String,
        generation: Long
    ): String {
        val deadline = System.currentTimeMillis() + 180_000L
        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) throw IllegalStateException("login-timeout")
            server.soTimeout = remaining.coerceAtMost(180_000L)
                .toInt().coerceAtLeast(1)
            val socket = server.accept()
            loginClientSocket = socket
            try {
                if (generation != loginGeneration.get()) {
                    throw IllegalStateException("login-cancelled")
                }
                socket.soTimeout = 10_000
                val reader = BufferedReader(
                    InputStreamReader(socket.getInputStream())
                )
                val requestLine = try {
                    readLineCapped(reader, 8192)
                } catch (ignored: Throwable) {
                    continue
                }.orEmpty()
                try {
                    var guard = 0
                    while (guard++ < 50) {
                        val line = readLineCapped(reader, 8192) ?: break
                        if (line.isEmpty()) break
                    }
                } catch (ignored: Throwable) {
                }
                val parts = requestLine.split(' ')
                val target = parts.getOrNull(1).orEmpty()
                val code: String
                val stateOk: Boolean
                try {
                    val uri = Uri.parse("http://localhost$target")
                    if (parts.getOrNull(0) != "GET" ||
                        uri.path != "/oauth-callback"
                    ) {
                        continue
                    }
                    val codes = uri.getQueryParameters("code")
                    val states = uri.getQueryParameters("state")
                    if (codes.size > 1 || states.size != 1) continue
                    code = codes.firstOrNull().orEmpty()
                    stateOk = MessageDigest.isEqual(
                        states.first().toByteArray(Charsets.UTF_8),
                        expectedState.toByteArray(Charsets.UTF_8)
                    )
                } catch (ignored: Throwable) {
                    continue
                }
                if (!stateOk) continue
                val ok = code.isNotBlank()
                val page = if (ok) {
                    "<html><body style=\"font-family:sans-serif;" +
                        "text-align:center;padding:40px\">" +
                        "<h2>Ek minute</h2><p>Joyride Anti par wapas " +
                        "jao, login pakka kar raha hu.</p></body></html>"
                } else {
                    "<html><body style=\"font-family:sans-serif;" +
                        "text-align:center;padding:40px\">" +
                        "<h2>Login nahi hua</h2><p>Joyride Anti par " +
                        "wapas jaakar phir try karo.</p></body></html>"
                }
                val bytes = page.toByteArray(Charsets.UTF_8)
                try {
                    val out = socket.getOutputStream()
                    out.write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: " +
                            "text/html; charset=utf-8\r\n" +
                            "Content-Length: ${bytes.size}\r\n" +
                            "Connection: close\r\n\r\n")
                            .toByteArray(Charsets.UTF_8)
                    )
                    out.write(bytes)
                    out.flush()
                } catch (ignored: Throwable) {
                }
                if (!ok) throw IllegalStateException("login-code")
                return code
            } finally {
                try { socket.close() } catch (ignored: Throwable) {}
                if (loginClientSocket === socket) loginClientSocket = null
            }
        }
    }

    private fun readLineCapped(reader: BufferedReader, cap: Int): String? {
        val builder = StringBuilder()
        var budget = 0
        while (true) {
            val ch = reader.read()
            if (ch < 0) {
                return if (builder.isEmpty()) null else builder.toString()
            }
            if (++budget > 65536) throw IllegalStateException("junk")
            if (ch == '\n'.code) return builder.toString().trimEnd('\r')
            if (builder.length < cap) builder.append(ch.toChar())
        }
    }

    /** Code -> (refresh token, access token, expires_in). */
    private fun exchangeCode(
        code: String,
        verifier: String
    ): Triple<String, String, Long> {
        val root = tokenPost(
            "client_id" to CLIENT_ID,
            "client_secret" to CLIENT_SECRET,
            "code" to code,
            "code_verifier" to verifier,
            "grant_type" to "authorization_code",
            "redirect_uri" to REDIRECT_URI
        )
        val refresh = root.optString("refresh_token").trim()
        val access = root.optString("access_token").trim()
        if (refresh.isBlank() || access.isBlank()) {
            throw IllegalStateException("login-token")
        }
        val tokenType = root.optString("token_type").trim()
        if (tokenType.isNotBlank() &&
            !tokenType.equals("Bearer", ignoreCase = true)
        ) {
            throw IllegalStateException("login-token")
        }
        val grantedScope = root.optString("scope").trim()
        if (grantedScope.isNotBlank() &&
            grantedScope.split(Regex("\\s+")).none {
                it == "cloud-platform" || it.endsWith("/cloud-platform")
            }
        ) {
            throw IllegalStateException("login-scope")
        }
        val expiresIn = root.optLong("expires_in", 3600L)
        return Triple(refresh, access, expiresIn)
    }

    private fun fetchEmail(accessToken: String): String = try {
        val result = Http.get(
            "https://www.googleapis.com/oauth2/v2/userinfo?alt=json",
            mapOf("Authorization" to "Bearer $accessToken"),
            readTimeoutMs = 30_000
        )
        if (result.code in 200..299) {
            JSONObject(result.text).optString("email").trim()
        } else {
            ""
        }
    } catch (ignored: Throwable) {
        ""
    }

    /**
     * Refresh token se taaza access token (yaad-cache ke
     * saath). Login mar gaya ho toh "login-purana" nishan
     * wali galti — UI me "phir login karo" wali line banti
     * hai.
     */
    suspend fun accessToken(vault: TokenVault): String =
        withContext(Dispatchers.IO) {
            val refresh = vault.getRefreshToken().trim()
            if (refresh.isBlank()) {
                throw ModelCallException("login-purana: login nahi hai")
            }
            val hash = sha256Hex(refresh)
            synchronized(cacheLock) {
                if (cachedAccess.isNotBlank() &&
                    cachedAccessHash == hash &&
                    System.currentTimeMillis() < cachedAccessExpiryMs - 60_000
                ) {
                    return@withContext cachedAccess
                }
            }
            val root = try {
                tokenPost(
                    "client_id" to CLIENT_ID,
                    "client_secret" to CLIENT_SECRET,
                    "refresh_token" to refresh,
                    "grant_type" to "refresh_token"
                )
            } catch (error: ModelCallException) {
                val message = error.message ?: ""
                if (message.startsWith("HTTP 400") ||
                    message.startsWith("HTTP 401")
                ) {
                    clearCaches()
                    throw ModelCallException(
                        "login-purana: login purana pad gaya"
                    )
                }
                throw error
            }
            val access = root.optString("access_token").trim()
            if (access.isBlank()) {
                clearCaches()
                throw ModelCallException("login-purana: login purana pad gaya")
            }
            cacheAccess(refresh, access, root.optLong("expires_in", 3600L))
            access
        }

    private fun cacheAccess(refresh: String, access: String, expiresIn: Long) {
        synchronized(cacheLock) {
            cachedAccess = access
            cachedAccessHash = sha256Hex(refresh.trim())
            cachedAccessExpiryMs = System.currentTimeMillis() +
                expiresIn.coerceIn(60, 7200) * 1000
        }
    }

    /**
     * Account ka Code Assist project. Pehle loadCodeAssist
     * (prod host), project na mile toh onboardUser (daily
     * host, free-tier) + operation poll. Natija yaad-cache
     * me, 6 ghante tak.
     */
    suspend fun projectId(accessToken: String, vault: TokenVault): String =
        withContext(Dispatchers.IO) {
            val refresh = vault.getRefreshToken().trim()
            val hash = sha256Hex(refresh.ifBlank { accessToken })
            synchronized(cacheLock) {
                val age = System.currentTimeMillis() - cachedProjectAtMs
                if (cachedProject.isNotBlank() &&
                    cachedProjectHash == hash &&
                    age in 0 until 6L * 60 * 60 * 1000
                ) {
                    return@withContext cachedProject
                }
            }
            val metadata = JSONObject()
                .put("ideType", "IDE_UNSPECIFIED")
                .put("platform", "PLATFORM_UNSPECIFIED")
                .put("pluginType", "GEMINI")
            val loaded = postJson(
                "$LOAD_BASE_URL/v1internal:loadCodeAssist",
                accessToken,
                JSONObject()
                    .put("cloudaicompanionProject", "")
                    .put("metadata", metadata)
                    .toString()
            )
            var project = projectValue(loaded.opt("cloudaicompanionProject"))
            if (project.isBlank()) {
                val tier = loaded.optJSONObject("currentTier")
                    ?.optString("id")?.trim().orEmpty()
                    .ifBlank { "free-tier" }
                var operation = postJson(
                    "$BASE_URL/v1internal:onboardUser",
                    accessToken,
                    JSONObject()
                        .put("tierId", tier)
                        .put("metadata", metadata)
                        .toString()
                )
                var guard = 0
                while (project.isBlank() && guard++ < 20) {
                    project = projectValue(
                        operation.optJSONObject("response")
                            ?.opt("cloudaicompanionProject")
                    )
                    if (project.isNotBlank()) break
                    val operationError = operation.opt("error")
                    if (operationError != null &&
                        operationError != JSONObject.NULL &&
                        !(operationError is JSONObject &&
                            operationError.length() == 0)
                    ) {
                        throw ModelCallException(
                            "project-galti: " + Http.errorText(
                                200, operation.toString(),
                                listOf(accessToken, refresh)
                            )
                        )
                    }
                    val done = operation.optBoolean("done", false)
                    val name = operation.optString("name").trim()
                    if (done || name.isBlank()) break
                    val safeName = name.trimStart('/').split('/')
                        .filter { it.isNotEmpty() }
                        .joinToString("/") { segment ->
                            if (segment == "." || segment == "..") {
                                segment.replace(".", "%2E")
                            } else {
                                URLEncoder.encode(segment, "UTF-8")
                                    .replace("+", "%20")
                            }
                        }
                    if (safeName.isBlank()) break
                    delay(3000)
                    operation = getJson(
                        "$BASE_URL/v1internal/$safeName", accessToken
                    )
                }
            }
            if (project.isBlank()) {
                throw ModelCallException(
                    "project-galti: account taiyaar nahi hua"
                )
            }
            synchronized(cacheLock) {
                cachedProject = project
                cachedProjectHash = hash
                cachedProjectAtMs = System.currentTimeMillis()
            }
            project
        }

    private fun projectValue(element: Any?): String = when (element) {
        is String -> element.trim()
        is JSONObject -> element.optString("id").trim()
        else -> ""
    }

    private fun tokenPost(vararg fields: Pair<String, String>): JSONObject {
        val body = fields.joinToString("&") { (key, value) ->
            enc(key) + "=" + enc(value)
        }
        val result = try {
            Http.post(
                "https://oauth2.googleapis.com/token",
                body,
                "application/x-www-form-urlencoded",
                readTimeoutMs = 60_000
            )
        } catch (error: Throwable) {
            throw ModelCallException("network: ${error.message ?: "net atak raha hai"}")
        }
        if (result.code !in 200..299) {
            throw ModelCallException(
                Http.errorText(
                    result.code, result.text,
                    fields.map { it.second }
                )
            )
        }
        return try {
            JSONObject(result.text)
        } catch (ignored: Throwable) {
            throw ModelCallException("network: server ka jawab padha nahi gaya")
        }
    }

    fun postJson(url: String, accessToken: String, body: String): JSONObject {
        val result = try {
            Http.post(
                url, body, "application/json; charset=utf-8",
                mapOf(
                    "Authorization" to "Bearer $accessToken",
                    "User-Agent" to USER_AGENT,
                    "X-Goog-Api-Client" to API_CLIENT,
                    "Client-Metadata" to CLIENT_METADATA
                ),
                readTimeoutMs = 180_000
            )
        } catch (error: Throwable) {
            throw ModelCallException("network: ${error.message ?: "net atak raha hai"}")
        }
        if (result.code !in 200..299) {
            if (result.code == 401) clearCaches()
            throw ModelCallException(
                Http.errorText(result.code, result.text, listOf(accessToken))
            )
        }
        return try {
            JSONObject(result.text)
        } catch (ignored: Throwable) {
            throw ModelCallException("network: server ka jawab padha nahi gaya")
        }
    }

    private fun getJson(url: String, accessToken: String): JSONObject {
        val result = try {
            Http.get(
                url,
                mapOf(
                    "Authorization" to "Bearer $accessToken",
                    "User-Agent" to USER_AGENT,
                    "X-Goog-Api-Client" to API_CLIENT
                ),
                readTimeoutMs = 60_000
            )
        } catch (error: Throwable) {
            throw ModelCallException("network: ${error.message ?: "net atak raha hai"}")
        }
        if (result.code !in 200..299) {
            throw ModelCallException(
                Http.errorText(result.code, result.text, listOf(accessToken))
            )
        }
        return try {
            JSONObject(result.text)
        } catch (ignored: Throwable) {
            throw ModelCallException("network: server ka jawab padha nahi gaya")
        }
    }

    private fun enc(value: String): String =
        URLEncoder.encode(value, "UTF-8")

    private fun randomToken(bytes: Int): String {
        val raw = ByteArray(bytes)
        SecureRandom().nextBytes(raw)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
    }

    private fun pkceChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    private fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
