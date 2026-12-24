package inc.`fun`.joyride.antigravity

import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Antigravity dimag: Google login ke access token + account
 * project ke saath Code Assist v1internal par model call.
 * Body lapeti hui {model, project, user_prompt_id, request}
 * jati hai, jawab bhi lapeta {response:{candidates...}}
 * aata hai — Kiwi app wala hi raasta.
 *
 * Model kataar: user ka chuna model pehle, phir
 * gemini-2.5-flash, gemini-2.5-pro, gemini-4-hydrogen.
 * Model na mile wali galti par agla model aazmaya jata hai;
 * baaki galti (quota, login, network) asal shabdon me UI
 * tak jati hai, chhupti nahi.
 */
object AntiClient {

    data class Reply(val text: String, val model: String)

    suspend fun ask(
        vault: TokenVault,
        systemPrompt: String,
        userText: String,
        screenshotJpegBase64: String?
    ): Reply = withContext(Dispatchers.IO) {
        val access = GoogleLogin.accessToken(vault)
        val project = GoogleLogin.projectId(access, vault)
        val chosen = vault.getModel().trim()
        val models = mutableListOf<String>()
        if (chosen.isNotBlank()) models.add(chosen)
        for (model in GoogleLogin.MODEL_FALLBACKS) {
            if (model !in models) models.add(model)
        }
        var lastError: ModelCallException? = null
        for (model in models) {
            try {
                val text = callModel(
                    access, project, model,
                    systemPrompt, userText, screenshotJpegBase64
                )
                if (text.isBlank()) {
                    throw ModelCallException(
                        "khaali-jawab: model ne khaali jawab diya ($model)"
                    )
                }
                return@withContext Reply(text, model)
            } catch (error: ModelCallException) {
                lastError = error
                if (!isModelMissing(error.message ?: "")) throw error
                // Model account par nahi mila — agla aazmao.
            }
        }
        throw lastError ?: ModelCallException("khaali-jawab: koi model nahi chala")
    }

    private fun isModelMissing(message: String): Boolean {
        val lower = message.lowercase()
        return ("not found" in lower || "not supported" in lower ||
            "unknown model" in lower || "invalid model" in lower ||
            "model_not_found" in lower) &&
            "quota" !in lower
    }

    private fun callModel(
        access: String,
        project: String,
        model: String,
        systemPrompt: String,
        userText: String,
        screenshotJpegBase64: String?
    ): String {
        val parts = JSONArray()
        parts.put(JSONObject().put("text", userText))
        if (!screenshotJpegBase64.isNullOrBlank()) {
            parts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", screenshotJpegBase64)
                )
            )
        }
        val inner = JSONObject()
            .put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", systemPrompt))
                )
            )
            .put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", parts)
                )
            )
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.2)
                    .put("maxOutputTokens", 1024)
            )
        val wrapped = JSONObject()
            .put("model", model)
            .put("project", project)
            .put("user_prompt_id", UUID.randomUUID().toString())
            .put("request", inner)
        val root = GoogleLogin.postJson(
            GoogleLogin.BASE_URL + "/v1internal:generateContent",
            access,
            wrapped.toString()
        )
        val response = root.optJSONObject("response") ?: root
        val error = response.optJSONObject("error")
            ?: root.optJSONObject("error")
        if (error != null) {
            throw ModelCallException(
                "server-galti: " + error.optString("message")
                    .trim().ifBlank { error.toString().take(300) }
            )
        }
        val candidates = response.optJSONArray("candidates")
        if (candidates == null || candidates.length() == 0) {
            val block = response.optJSONObject("promptFeedback")
                ?.optString("blockReason")?.trim().orEmpty()
            throw ModelCallException(
                if (block.isNotBlank()) {
                    "rok-diya: jawab udhar se rok diya gaya ($block)"
                } else {
                    "khaali-jawab: model ka jawab khaali aaya ($model)"
                }
            )
        }
        val candidate = candidates.optJSONObject(0)
            ?: throw ModelCallException("khaali-jawab: jawab padha nahi gaya")
        val outParts = candidate.optJSONObject("content")
            ?.optJSONArray("parts")
        val text = StringBuilder()
        if (outParts != null) {
            for (i in 0 until outParts.length()) {
                val part = outParts.optJSONObject(i) ?: continue
                if (part.optBoolean("thought", false)) continue
                val piece = part.optString("text")
                if (piece.isNotEmpty()) text.append(piece)
            }
        }
        return text.toString().trim()
    }
}
