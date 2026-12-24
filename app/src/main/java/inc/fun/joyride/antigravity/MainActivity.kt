package inc.`fun`.joyride.antigravity

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Joyride Anti ki main screen: Google login, haath-pair
 * (Accessibility) + screen ijazat, hukum likhna/bolna,
 * Chalao/Stop, aur har kadam ka haal. Saari galti seedhi
 * Hinglish me, app kabhi band nahi hoga.
 */
class MainActivity : Activity() {

    private lateinit var vault: TokenVault
    private lateinit var engine: AgentEngine
    private lateinit var statusView: TextView
    private lateinit var loginView: TextView
    private lateinit var taskInput: EditText
    private lateinit var modelInput: EditText
    private var speech: SpeechRecognizer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            vault = TokenVault(this)
            engine = AgentEngine(this, vault) { text -> showStatus(text) }
            buildUi()
            refreshLoginLine()
            showStatus(
                "Taiyaar hu. Pehle Google login, Accessibility " +
                    "aur Screen ijazat de do, phir hukum do."
            )
        } catch (error: Throwable) {
            try {
                val fallback = TextView(this)
                fallback.text = "Kuch atak gaya. App band karke phir kholo."
                fallback.setPadding(48, 48, 48, 48)
                setContentView(fallback)
            } catch (ignored: Throwable) {
            }
        }
    }

    override fun onResume() {
        super.onResume()
        try {
            refreshLoginLine()
        } catch (ignored: Throwable) {
        }
    }

    override fun onDestroy() {
        try {
            speech?.destroy()
        } catch (ignored: Throwable) {
        }
        try {
            engine.shutdown()
        } catch (ignored: Throwable) {
        }
        super.onDestroy()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }
        fun title(text: String, size: Float, bold: Boolean = false): TextView =
            TextView(this).apply {
                this.text = text
                textSize = size
                setTextColor(0xFFFFFFFF.toInt())
                if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, 12, 0, 12)
            }
        fun button(text: String, action: () -> Unit): Button =
            Button(this).apply {
                this.text = text
                isAllCaps = false
                setOnClickListener {
                    try {
                        action()
                    } catch (error: Throwable) {
                        showStatus("Yeh nahi ho paya. Ek baar phir try karo.")
                    }
                }
            }
        fun row(vararg buttons: Button): LinearLayout =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                for (item in buttons) {
                    addView(
                        item,
                        LinearLayout.LayoutParams(
                            0,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            1f
                        )
                    )
                }
            }

        root.addView(title("Joyride Anti", 28f, bold = true))
        root.addView(
            title(
                "Google login wala dimag, phone chalane wale " +
                    "haath-pair. Hukum do, kaam screen par hoga.",
                15f
            )
        )

        loginView = title("", 15f)
        root.addView(loginView)
        root.addView(
            row(
                button("Google login karo") { startGoogleLogin() },
                button("Logout") { logout() }
            )
        )

        root.addView(title("Ijazat (ek baar deni hai)", 18f, bold = true))
        root.addView(
            button("1. Haath-pair on karo (Accessibility)") {
                openAccessibilitySettings()
            }
        )
        root.addView(
            button("2. Screen ijazat do (screenshot ke liye)") {
                askScreenPermission()
            }
        )
        root.addView(
            button("3. Upar patti ki ijazat (chaaho toh)") {
                askOverlayPermission()
            }
        )
        root.addView(
            button("Screen share band karo") {
                CaptureService.stop(this)
                showStatus("Screen share band kar diya.")
            }
        )

        root.addView(title("Model (khaali chhodo toh apne aap)", 18f, bold = true))
        modelInput = EditText(this).apply {
            hint = GoogleLogin.DEFAULT_MODEL
            setText(vault.getModel())
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF8FA8C8.toInt())
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
        }
        root.addView(modelInput)
        root.addView(
            button("Model rakho") {
                vault.putModel(modelInput.text.toString())
                val chosen = vault.getModel()
                showStatus(
                    if (chosen.isBlank()) {
                        "Model apne aap wala rahega: " +
                            GoogleLogin.MODEL_FALLBACKS.joinToString(", ")
                    } else {
                        "Model rakha: $chosen (na mile toh agla apne aap)"
                    }
                )
            }
        )

        root.addView(title("Hukum", 18f, bold = true))
        taskInput = EditText(this).apply {
            hint = "Jaise: YouTube kholo aur lofi gaana chalao"
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF8FA8C8.toInt())
            minLines = 2
            gravity = Gravity.TOP
        }
        root.addView(taskInput)
        root.addView(
            row(
                button("Bol kar hukum do") { startListening() },
                button("Chalao") {
                    engine.run(taskInput.text.toString())
                },
                button("Stop") {
                    engine.stop()
                    showStatus("Rok diya.")
                }
            )
        )

        root.addView(title("Haal", 18f, bold = true))
        statusView = TextView(this).apply {
            textSize = 15f
            setTextColor(0xFFD6E6FF.toInt())
            setPadding(0, 8, 0, 8)
        }
        root.addView(statusView)

        val scroll = ScrollView(this)
        scroll.addView(root)
        setContentView(scroll)
    }

    private fun showStatus(text: String) {
        try {
            runOnUiThread {
                val old = statusView.text?.toString().orEmpty()
                val joined = if (old.isBlank()) text else "$text\n\n$old"
                statusView.text = joined.take(4000)
            }
        } catch (ignored: Throwable) {
        }
    }

    private fun refreshLoginLine() {
        try {
            val email = vault.getEmail()
            val loginText = if (GoogleLogin.isLoggedIn(vault)) {
                "Google login: laga hai" +
                    if (email.isBlank()) "" else " ($email)"
            } else {
                "Google login: nahi laga — pehle login karo"
            }
            val controlsText = if (ControlsService.isConnected) {
                "Haath-pair: on hai"
            } else {
                "Haath-pair: band hai"
            }
            val captureText = if (CaptureService.isReady) {
                "Screen: share chal raha hai"
            } else {
                "Screen: share band hai"
            }
            loginView.text = "$loginText\n$controlsText\n$captureText"
        } catch (ignored: Throwable) {
        }
    }

    private fun startGoogleLogin() {
        showStatus("Browser me Google login khul raha hai...")
        GoogleLogin.startLogin(this, vault) { ok, message ->
            showStatus(message)
            refreshLoginLine()
            if (ok) engine.speak("Google login lag gaya.")
        }
    }

    private fun logout() {
        val ok = GoogleLogin.logout(vault)
        showStatus(
            if (ok) {
                "Logout ho gaya. Login phir se karna hoga."
            } else {
                "Logout pura nahi hua. Ek baar phir try karo."
            }
        )
        refreshLoginLine()
    }

    private fun openAccessibilitySettings() {
        showStatus(
            "Accessibility me \"Joyride Anti Controls\" on karo, " +
                "phir wapas aao."
        )
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (ignored: Throwable) {
            showStatus("Settings nahi khula. Haath se Settings > Accessibility kholo.")
        }
    }

    private fun askScreenPermission() {
        try {
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    REQUEST_NOTIFICATIONS
                )
            }
            val manager = getSystemService(MediaProjectionManager::class.java)
            @Suppress("DEPRECATION")
            startActivityForResult(
                manager.createScreenCaptureIntent(),
                REQUEST_SCREEN
            )
        } catch (ignored: Throwable) {
            showStatus("Screen ijazat wali khidki nahi khuli. Phir try karo.")
        }
    }

    private fun askOverlayPermission() {
        try {
            if (Overlay.canShow(this)) {
                showStatus("Upar patti ki ijazat pehle se hai.")
                return
            }
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            showStatus("Waha Joyride Anti ko ijazat de kar wapas aao.")
        } catch (ignored: Throwable) {
            showStatus("Ijazat wali khidki nahi khuli. Bina patti ke bhi chalega.")
        }
    }

    private fun startListening() {
        try {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(
                    arrayOf(Manifest.permission.RECORD_AUDIO),
                    REQUEST_MIC
                )
                showStatus("Mic ki ijazat de do, phir bol kar hukum do.")
                return
            }
            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                showStatus("Is phone par bol-sunna nahi mila. Hukum likh do.")
                return
            }
            speech?.destroy()
            val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            speech = recognizer
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    showStatus("Sun raha hu... hukum bolo.")
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    showStatus("Awaaz saaf nahi aayi. Phir bolo ya likh do.")
                }

                override fun onResults(results: Bundle?) {
                    val heard = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    if (heard.isBlank()) {
                        showStatus("Kuch suna nahi. Phir bolo ya likh do.")
                    } else {
                        taskInput.setText(heard)
                        showStatus("Suna: \"$heard\" — chala raha hu.")
                        engine.run(heard)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            }
            recognizer.startListening(intent)
        } catch (ignored: Throwable) {
            showStatus("Bol-sunna nahi chala. Hukum likh do.")
        }
    }

    @Deprecated("Framework wala raasta rakha hai, androidx nahi hai")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        try {
            if (requestCode == REQUEST_SCREEN) {
                if (resultCode == RESULT_OK && data != null) {
                    CaptureService.start(this, resultCode, data)
                    showStatus(
                        "Screen ijazat mil gayi. Ab hukum do, " +
                            "screenshot ke saath chalega."
                    )
                } else {
                    showStatus(
                        "Screen ijazat nahi mili. Bina screenshot " +
                            "ke bhi chalega, par natija kamzor hoga."
                    )
                }
                refreshLoginLine()
            }
        } catch (ignored: Throwable) {
            showStatus("Screen ijazat me kuch atak gaya. Phir try karo.")
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        try {
            if (requestCode == REQUEST_MIC &&
                grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            ) {
                startListening()
            }
        } catch (ignored: Throwable) {
        }
    }

    companion object {
        private const val REQUEST_SCREEN = 101
        private const val REQUEST_MIC = 102
        private const val REQUEST_NOTIFICATIONS = 103

        @Suppress("unused")
        private val CONTROLS_COMPONENT =
            ComponentName::class.java
    }
}
