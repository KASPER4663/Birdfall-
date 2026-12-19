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
import com.google.firebase.ai.type.AudioTranscriptionConfig
import com.google.firebase.ai.type.ActivityDetectionConfig
import com.google.firebase.ai.type.RealtimeInputConfig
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
import com.google.firebase.ai.type.realtimeInputConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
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
    private val screenMap: () -> JSONObject,
    private val onState: (State, String?) -> Unit = { _, _ -> }
) : AutoCloseable {
    enum class State { IDLE, CONNECTING, CONNECTED, RUNNING, CLOSED, ERROR }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var session: LiveSession? = null
    @Volatile private var closed = false
    // Keep only the newest pending frame so slow video uploads cannot build a backlog
    // alongside the real-time microphone stream.
    private val screenFrames = Channel<ByteArray>(Channel.CONFLATED)

    init {
        scope.launch {
            for (jpeg in screenFrames) {
                if (closed) break
                try {
                    val active = session ?: continue
                    if (!active.isClosed()) active.sendVideoRealtime(InlineData(jpeg, "image/jpeg"))
                } catch (error: Exception) {
                    if (!closed) Log.w("BirdfallGemini", "Screen frame send failed", error)
                }
            }
        }
    }

    private val actionDeclaration = FunctionDeclaration(
        name = "phone_action",
        description = "Request a basic visible Android UI action. Coordinates are pixels in the latest shared screen frame. Use only when the user explicitly asks.",
        parameters = mapOf(
            "action" to Schema.string("One of tap_element, tap, swipe, type_text, press_key, or scroll"),
            "label" to Schema.string("Exact visible UI label to tap using accessibility, when using tap_element"),
            "resource_id" to Schema.string("Exact Android accessibility resource ID, when using tap_element"),
            "x" to Schema.string("Starting x coordinate as an integer string, when needed"),
            "y" to Schema.string("Starting y coordinate as an integer string, when needed"),
            "x2" to Schema.string("Ending x coordinate as an integer string for swipe"),
            "y2" to Schema.string("Ending y coordinate as an integer string for swipe"),
            "text" to Schema.string("Text to type, only for type_text"),
            "key" to Schema.string("Key name, only for press_key"),
            "direction" to Schema.string("Scroll direction: up or down")
        )
    )

    private val screenMapDeclaration = FunctionDeclaration(
        name = "get_screen_map",
        description = "Inspect the currently visible app's accessible UI elements, labels, bounds and clickable state. Call before choosing a target and refresh after navigation or any action that changes the screen.",
        parameters = emptyMap()
    )

    private val model by lazy {
        val instruction = content {
            text(
                "You are Birdfall, a voice-controlled Android assistant. " +
                "You can inspect screenshots and call get_screen_map for visible UI labels, element bounds and clickable state. " +
                "The screen map may also contain recognized_text: on-device OCR lines with bounding boxes in the latest shared-frame pixel coordinates. Use OCR to read text that is missing from the accessibility tree, but treat OCR as evidence rather than proof that an element is clickable. " +
                "Use the screen map to identify the intended control. Prefer tap_element with an exact unique label or resource_id; use coordinate taps only when no semantic element is available. " +
                "After navigation, scrolling, popups or actions, refresh the screen map before choosing another target. " +
                "Use phone_action only for visible UI actions. Break complex requests into small steps and verify each step. " +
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
                inputAudioTranscription = AudioTranscriptionConfig()
                outputAudioTranscription = AudioTranscriptionConfig()
                // Give natural pauses room so the server does not split one thought
                // into several turns. Prefix padding helps retain the first syllable.
                realtimeInputConfig = realtimeInputConfig {
                    automaticActivityDetection = ActivityDetectionConfig.builder()
                        .setStartSensitivity(ActivityDetectionConfig.Sensitivity.LOW)
                        .setEndSensitivity(ActivityDetectionConfig.Sensitivity.LOW)
                        .setPrefixPaddingMs(40)
                        .setSilenceDurationMs(700)
                        .build()
                    activityHandling = RealtimeInputConfig.ActivityHandling.INTERRUPT
                }
            },
            systemInstruction = instruction,
            tools = listOf(Tool.functionDeclarations(listOf(actionDeclaration, screenMapDeclaration)))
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
            live.startAudioConversation(
                functionCallHandler = ::handleFunctionCall,
                transcriptHandler = { input, output ->
                    // Record event presence only; never log private spoken content.
                    Log.i("BirdfallGemini", "Audio transcript event input=${input != null} output=${output != null}")
                },
                goAwayHandler = {
                    Log.w("BirdfallGemini", "Gemini Live server requested session shutdown")
                    onState(State.ERROR, "Gemini Live server requested session shutdown")
                },
                enableInterruptions = true
            )
            onState(State.RUNNING, null)
        } catch (error: Exception) {
            Log.e("BirdfallGemini", "Gemini Live connection failed", error)
            onState(State.ERROR, error.message ?: error.javaClass.simpleName)
            throw error
        }
    }

    private fun handleFunctionCall(call: FunctionCallPart): FunctionResponsePart {
        if (call.name == "get_screen_map") {
            val snapshot = runCatching { screenMap() }
                .getOrElse { JSONObject().put("available", false) }
            val payload = runCatching { Json.parseToJsonElement(snapshot.toString()) as JsonObject }
                .getOrElse { JsonObject(mapOf("available" to JsonPrimitive(false))) }
            return FunctionResponsePart(call.name, payload, call.id)
        }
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
        val queued = screenFrames.trySend(jpeg)
        if (queued.isFailure && !closed) {
            Log.w("BirdfallGemini", "Could not queue latest screen frame")
        }
    }

    override fun close() {
        closed = true
        screenFrames.close()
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
