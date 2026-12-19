package inc.`fun`.joyride

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.annotation.RequiresPermission
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.FunctionCallPart
import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.FunctionResponsePart
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.InlineData
import com.google.firebase.ai.type.LiveSession
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.liveGenerationConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Firebase AI Logic Gemini Live transport. Phone actions are always delegated
 * to the native permission-checked accessibility layer supplied by the host.
 */
@OptIn(PublicPreviewAPI::class)
class GeminiLiveSession(
    context: Context,
    private val phoneAction: (String, JSONObject) -> JSONObject,
    private val onState: (State, String?) -> Unit = { _, _ -> }
) : AutoCloseable {
    enum class State { IDLE, CONNECTING, CONNECTED, RUNNING, CLOSED, ERROR }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var session: LiveSession? = null
    @Volatile private var closed = false

    private val actionDeclaration = FunctionDeclaration(
        name = "phone_action",
        description = "Request a basic visible Android UI action. Coordinates are pixels in the latest shared screen frame. Use only when the user explicitly asks.",
        parameters = mapOf(
            "action" to Schema.string("One of tap, swipe, type_text, press_key, or scroll"),
            "x" to Schema.string("Starting x coordinate as an integer string, when needed"),
            "y" to Schema.string("Starting y coordinate as an integer string, when needed"),
            "x2" to Schema.string("Ending x coordinate as an integer string for swipe"),
            "y2" to Schema.string("Ending y coordinate as an integer string for swipe"),
            "text" to Schema.string("Text to type, only for type_text"),
            "key" to Schema.string("Key name, only for press_key"),
            "direction" to Schema.string("Scroll direction: up or down")
        )
    )

    private val model by lazy {
        val instruction = content {
            text(
                "You are Birdfall, a voice-controlled Android assistant. " +
                "You can inspect the user's shared screen and request visible UI actions using phone_action. " +
                "Only act on explicit user requests. Never claim an action succeeded unless the native tool confirms it. " +
                "Never enter passwords, payment details, one-time codes, or other sensitive information. " +
                "Ask for confirmation before purchases, sending messages, deleting data, or other consequential actions. " +
                "If the screen is unclear, ask the user instead of guessing."
            )
        }
        Firebase.ai(backend = GenerativeBackend.googleAI(), useLimitedUseAppCheckTokens = true).liveModel(
            modelName = "gemini-4-live",
            generationConfig = liveGenerationConfig {
                responseModality = ResponseModality.AUDIO
                speechConfig = SpeechConfig(voice = Voice("FENRIR"))
            },
            systemInstruction = instruction,
            tools = listOf(Tool.functionDeclarations(listOf(actionDeclaration)))
        )
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    suspend fun connectAndStartAudio() {
        check(!closed) { "Session is closed" }
        onState(State.CONNECTING, null)
        try {
            val live = withContext(Dispatchers.IO) { model.connect() }
            if (closed) {
                live.close()
                return
            }
            session = live
            onState(State.CONNECTED, null)
            live.startAudioConversation(::handleFunctionCall, enableInterruptions = true)
            onState(State.RUNNING, null)
        } catch (error: Exception) {
            Log.e("BirdfallGemini", "Gemini Live connection failed", error)
            onState(State.ERROR, error.message ?: error.javaClass.simpleName)
            throw error
        }
    }

    private fun handleFunctionCall(call: FunctionCallPart): FunctionResponsePart {
        if (call.name != "phone_action") {
            return FunctionResponsePart(call.name, JsonObject(mapOf("success" to JsonPrimitive(false),
                "message" to JsonPrimitive("Unsupported action"))), call.id)
        }
        val args = JSONObject()
        call.args.forEach { (key, value) ->
            runCatching { args.put(key, if (value is JsonPrimitive) value.content else value.toString()) }
        }
        val action = args.optString("action")
        val result = runCatching { phoneAction(action, args) }
            .getOrElse { JSONObject().put("success", false).put("message", "Native action failed") }
        return FunctionResponsePart(call.name, JsonObject(mapOf(
            "success" to JsonPrimitive(result.optBoolean("success")),
            "message" to JsonPrimitive(result.optString("message", "Action completed"))
        )), call.id)
    }

    fun sendScreenFrame(bitmap: Bitmap) {
        if (closed || session == null) return
        val jpeg = runCatching {
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 72, it) }.toByteArray()
        }.getOrElse {
            Log.w("BirdfallGemini", "Screen frame compression failed", it)
            return
        }
        scope.launch {
            try {
                session?.sendVideoRealtime(InlineData(jpeg, "image/jpeg"))
            } catch (error: Exception) {
                Log.w("BirdfallGemini", "Screen frame send failed", error)
            }
        }
    }

    override fun close() {
        closed = true
        val live = session
        session = null
        if (live == null) {
            scope.cancel()
        } else {
            scope.launch {
                try {
                    runCatching { live.stopAudioConversation() }
                    runCatching { live.close() }
                } finally {
                    scope.cancel()
                }
            }
        }
        onState(State.CLOSED, null)
    }
}
