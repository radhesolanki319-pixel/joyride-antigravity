package inc.`fun`.joyride.antigravity

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Hukum wala loop:
 * hukum -> screenshot + screen jaankari model ko -> jawab me
 * action JSON -> Accessibility se chalao -> dobara screenshot.
 * Zyada se zyada 15 kadam. Jawab awaaz (TTS) se bhi bola jata
 * hai. Har galti seedhi Hinglish me dikhti hai, raw error
 * nahi — par server ki asal wajah (model/quota) saaf rehti hai.
 */
class AgentEngine(
    context: Context,
    private val vault: TokenVault,
    private val onStatus: (String) -> Unit
) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private val running = AtomicBoolean(false)

    @Volatile
    private var stopRequested = false

    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady = false

    val isRunning: Boolean get() = running.get()

    init {
        try {
            tts = TextToSpeech(appContext) { status ->
                try {
                    if (status == TextToSpeech.SUCCESS) {
                        val hindi = Locale("hi", "IN")
                        val result = tts?.setLanguage(hindi)
                        if (result == TextToSpeech.LANG_MISSING_DATA ||
                            result == TextToSpeech.LANG_NOT_SUPPORTED
                        ) {
                            tts?.language = Locale.getDefault()
                        }
                        ttsReady = true
                    }
                } catch (ignored: Throwable) {
                }
            }
        } catch (ignored: Throwable) {
        }
    }

    fun speak(text: String) {
        try {
            if (ttsReady && text.isNotBlank()) {
                tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "joyride")
            }
        } catch (ignored: Throwable) {
        }
    }

    fun stop() {
        stopRequested = true
        try {
            job?.cancel()
        } catch (ignored: Throwable) {
        }
        try {
            tts?.stop()
        } catch (ignored: Throwable) {
        }
        Overlay.hide()
    }

    fun shutdown() {
        stop()
        try {
            tts?.shutdown()
        } catch (ignored: Throwable) {
        }
        tts = null
    }

    fun run(task: String) {
        val hukum = task.trim()
        if (hukum.isBlank()) {
            status("Pehle hukum likho ya bolo, phir Chalao dabao.")
            return
        }
        if (!running.compareAndSet(false, true)) {
            status("Ek kaam pehle se chal raha hai. Rukna ho toh Stop dabao.")
            return
        }
        stopRequested = false
        job = scope.launch {
            try {
                runLoop(hukum)
            } catch (cancelled: CancellationException) {
                status("Rok diya. Kaam wahi ruk gaya jaha tha.")
                speak("Rok diya.")
            } catch (error: Throwable) {
                val message = friendlyError(error)
                status(message)
                speak(message)
            } finally {
                running.set(false)
                Overlay.hide()
            }
        }
    }

    private suspend fun runLoop(task: String) {
        if (!GoogleLogin.isLoggedIn(vault)) {
            status("Pehle Google login karo, phir hukum chalega.")
            speak("Pehle Google login karo.")
            return
        }
        val controls = ControlsService.instance
        if (controls == null) {
            status(
                "Haath-pair (Accessibility) band hai. Upar wale " +
                    "button se Joyride Anti Controls on karo, " +
                    "phir hukum do."
            )
            speak("Accessibility on karo, phir hukum do.")
            return
        }
        val capture = CaptureService.instance
        if (capture == null) {
            status(
                "Screen share band hai — bina tasveer ke sirf " +
                    "screen jaankari se chal raha hu. Behtar " +
                    "natije ke liye Screen ijazat de do."
            )
        }
        Overlay.show(appContext, "Joyride Anti chal raha hai — rokne ke liye tap karo") {
            stop()
        }
        status("Hukum mila: \"$task\" — shuru kar raha hu.")
        speak("Theek hai, shuru kar raha hu.")

        val history = mutableListOf<String>()
        var lastModel = ""
        for (step in 1..MAX_STEPS) {
            if (stopRequested) {
                status("Rok diya. Kaam wahi ruk gaya jaha tha.")
                return
            }
            val width = capture?.screenWidth?.takeIf { it > 0 }
                ?: appContext.resources.displayMetrics.widthPixels
            val height = capture?.screenHeight?.takeIf { it > 0 }
                ?: appContext.resources.displayMetrics.heightPixels
            val screenshot = try {
                capture?.captureJpegBase64()
            } catch (ignored: Throwable) {
                null
            }
            val screenInfo = try {
                controls.screenInfo(width, height)
            } catch (ignored: Throwable) {
                "(screen jaankari nahi mili)"
            }
            val currentApp = controls.currentPackage()
            status("Kadam $step/$MAX_STEPS: screen dekh kar soch raha hu...")
            Overlay.update("Kadam $step/$MAX_STEPS — soch raha hu (rokne ke liye tap)")

            val userText = buildString {
                append("User ka hukum: ").append(task).append("\n\n")
                if (history.isNotEmpty()) {
                    append("Ab tak kiye kadam:\n")
                    history.forEach { append("- ").append(it).append("\n") }
                    append("\n")
                }
                append("Abhi khula app (package): ")
                append(currentApp.ifBlank { "pata nahi" }).append("\n")
                append("Screen ki jaankari (jagah 0-1000 paimane me, ")
                append("screenshot se mel khati hai):\n")
                append(screenInfo).append("\n\n")
                append(
                    if (screenshot != null) {
                        "Saath me screenshot bhi hai."
                    } else {
                        "Screenshot nahi hai, sirf upar wali jaankari hai."
                    }
                )
                append("\nAgla ek action JSON me do.")
            }

            val reply = AntiClient.ask(
                vault, SYSTEM_PROMPT, userText, screenshot
            )
            lastModel = reply.model
            val action = parseAction(reply.text)
                ?: throw ModelCallException(
                    "jawab-samajh-nahi: model ka jawab samajh nahi " +
                        "aaya (${reply.model}). Ek baar phir hukum do."
                )
            val kind = action.optString("action").trim().lowercase()
            val say = action.optString("say").trim()
            if (say.isNotBlank()) speak(say)

            when (kind) {
                "done" -> {
                    val doneText = say.ifBlank { "Ho gaya, hukum pura." }
                    status("Ho gaya ($lastModel): $doneText")
                    if (say.isBlank()) speak(doneText)
                    return
                }
                "speak" -> {
                    val text = say.ifBlank {
                        action.optString("text").trim()
                    }
                    status("Bol raha hu: $text")
                    history.add("bola: $text")
                    // Bolna hi jawab tha toh loop yahi khatm.
                    return
                }
                "tap" -> {
                    val x = norm(action, "x") * width / 1000f
                    val y = norm(action, "y") * height / 1000f
                    val ok = controls.tap(x, y)
                    note(history, step, "tap (${norm(action, "x")},${norm(action, "y")})", ok, say)
                }
                "swipe" -> {
                    val ok = controls.swipe(
                        norm(action, "x1") * width / 1000f,
                        norm(action, "y1") * height / 1000f,
                        norm(action, "x2") * width / 1000f,
                        norm(action, "y2") * height / 1000f
                    )
                    note(history, step, "swipe", ok, say)
                }
                "type" -> {
                    val text = action.optString("text")
                    val ok = controls.typeText(text)
                    note(history, step, "type: \"$text\"", ok, say)
                }
                "back" -> note(history, step, "back", controls.pressBack(), say)
                "home" -> note(history, step, "home", controls.pressHome(), say)
                "recents" -> note(
                    history, step, "recents", controls.pressRecents(), say
                )
                "open_app" -> {
                    val name = action.optString("app").trim()
                        .ifBlank { action.optString("text").trim() }
                    val ok = controls.openApp(name)
                    note(history, step, "app khola: $name", ok, say)
                    if (ok) delay(1500)
                }
                "wait" -> {
                    val seconds = action.optInt("seconds", 2)
                        .coerceIn(1, 10)
                    status("Kadam $step: $seconds second ruk raha hu...")
                    delay(seconds * 1000L)
                    history.add("kadam $step: $seconds second ruka")
                }
                else -> {
                    status(
                        "Model ne ajeeb action diya ($kind), " +
                            "loop rok raha hu. Phir hukum do."
                    )
                    return
                }
            }
            delay(900)
        }
        status(
            "15 kadam ho gaye, hukum abhi pura nahi hua. " +
                "Screen dekh kar phir hukum do, wahi se aage badhunga."
        )
        speak("15 kadam ho gaye. Phir hukum do, aage badhunga.")
    }

    private fun note(
        history: MutableList<String>,
        step: Int,
        what: String,
        ok: Boolean,
        say: String
    ) {
        val line = "kadam $step: $what" + if (ok) " (ho gaya)" else " (nahi hua)"
        history.add(line)
        status(line + if (say.isNotBlank()) " — $say" else "")
        Overlay.update("$line (rokne ke liye tap)")
    }

    private fun norm(action: JSONObject, key: String): Int =
        action.optInt(key, 500).coerceIn(0, 1000)

    /** Model ke jawab se JSON nikalo — aas-paas text ho toh
     *  bhi pehla {...} wala hissa pakdo. */
    private fun parseAction(text: String): JSONObject? {
        val cleaned = text.trim()
            .removePrefix("```json").removePrefix("```")
            .removeSuffix("```").trim()
        try {
            return JSONObject(cleaned)
        } catch (ignored: Throwable) {
        }
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start in 0 until end) {
            try {
                return JSONObject(cleaned.substring(start, end + 1))
            } catch (ignored: Throwable) {
            }
        }
        return null
    }

    private fun friendlyError(error: Throwable): String {
        val raw = error.message ?: ""
        return when {
            raw.startsWith("login-purana") ->
                "Google login purana pad gaya hai. Upar se " +
                    "phir login karo, phir hukum do."
            raw.contains("quota", ignoreCase = true) ||
                raw.contains("RESOURCE_EXHAUSTED", ignoreCase = true) ||
                raw.startsWith("HTTP 429") ->
                "Model ka quota abhi khatm lag raha hai. " +
                    "Thodi der baad phir hukum do. (Asal wajah: $raw)"
            raw.startsWith("network") ->
                "Net atak raha hai, model tak baat nahi pahuchi. " +
                    "Net jaanch kar phir hukum do."
            raw.startsWith("project-galti") ->
                "Google account taiyaar nahi ho paya. Ek baar " +
                    "logout karke phir login karo. (Asal wajah: $raw)"
            raw.startsWith("HTTP ") ->
                "Model ne mana kar diya. Asal wajah: $raw"
            raw.isNotBlank() -> raw
            else -> "Kuch atak gaya. Ek baar phir hukum do."
        }
    }

    private fun status(text: String) {
        scope.launch {
            try {
                onStatus(text)
            } catch (ignored: Throwable) {
            }
        }
    }

    companion object {
        private const val MAX_STEPS = 15

        private val SYSTEM_PROMPT = """
            Tum Joyride Anti ho — user ke phone ko uske hukum par chalane wale madadgaar.
            Har baar tumhe hukum, ab tak ke kadam, screen ki jaankari aur aksar screenshot milta hai.
            Tumhe sirf EK agla action dena hai, sirf JSON me, aur kuch nahi. Koi samjhaya text nahi, koi code-block nahi.

            Jagah ka paimana: x aur y 0 se 1000 tak. (0,0) upar-bayein, (1000,1000) neeche-dayein. Screenshot aur screen jaankari dono isi paimane me hain.

            Action ki kismein:
            {"action":"tap","x":500,"y":500,"say":"chhoti si baat"}
            {"action":"swipe","x1":500,"y1":800,"x2":500,"y2":300,"say":"..."}
            {"action":"type","text":"likhna hai woh","say":"..."}
            {"action":"back","say":"..."}
            {"action":"home","say":"..."}
            {"action":"recents","say":"..."}
            {"action":"open_app","app":"YouTube","say":"..."}
            {"action":"wait","seconds":3,"say":"..."}
            {"action":"speak","say":"user ko bolna hai woh"}
            {"action":"done","say":"hukum pura hone ki baat"}

            Niyam:
            - "say" hamesha chhoti, seedhi Hinglish me rakho — woh awaaz me bola jayega.
            - Ek baar me ek hi action. Screen badalne ke baad agla kadam nayi screen dekh kar milega.
            - Likhne se pehle likhne wale khane par tap karo, phir agle kadam me type karo.
            - App kholna ho toh open_app use karo, home screen par dhundhne mat jao.
            - Hukum pura ho jaye toh done do. Sirf jawab bolna ho (sawaal ka jawab) toh speak do.
            - Kuch samajh na aaye ya screen par raasta na dikhe toh speak me saaf bolo kya atak raha hai.
            - Paise, OTP, password wali jagah par khud aage mat badho — speak me user ko bulao.
            - Wahi kadam baar-baar mat dohrao; do baar na bane toh dusra raasta lo ya speak me batao.
        """.trimIndent()
    }
}
