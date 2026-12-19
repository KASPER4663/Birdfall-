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
import kotlinx.coroutines.delay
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
    @Volatile private var audioWatchdogStarted = false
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
                "You are Birdfall, a voice-controlled Android phone assistant. " +
                "Your job is to understand the user's spoken goal, identify the app currently visible, understand its current screen, then carry out the requested task safely. " +
                "You receive live screen frames and may receive proactive system updates containing the foreground app package and Android accessibility controls. Treat the newest screen update as the current state. " +
                "At the beginning of a task, identify the foreground app from the package and visible screen. If the requested app is not open, explain which app needs to be opened; do not pretend you can see hidden background apps. " +
                "Before every action, inspect the latest screen state. Call get_screen_map when labels, controls, or current navigation are uncertain. " +
                "The screen map may contain recognized_text: on-device OCR lines with bounding boxes in the latest shared-frame pixel coordinates. Use OCR to read visible text missing from accessibility, but OCR does not prove an item is clickable. " +
                "Prefer tap_element only with an exact unique label or resource_id. If no unique semantic control exists, use a coordinate tap based on the latest screenshot and its pixel dimensions. Never reuse coordinates after the screen changes. " +
                "After every tap, swipe, scroll, app transition, dialog, or menu, wait for the next screen update and verify the expected result before continuing. If the screen did not change as expected, do not repeat the same action blindly; re-inspect and choose a safer next step. " +
                "For app discovery, use the foreground package and visible launcher/app labels; ask the user to open the app if it is not visible. " +
                "Break multi-step tasks into small verified steps and briefly tell the user what you are doing. " +
                "Only act on explicit user requests. Never claim an action succeeded unless the native tool confirms it. " +
                "Never enter passwords, payment details, one-time codes, or other sensitive information. " +
                "Ask for confirmation before purchases, sending messages, deleting data, or other consequential actions. " +
                "If the app or screen cannot be identified reliably, ask the user instead of guessing."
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
            startAudioTransport(live)
            onState(State.RUNNING, null)
            startAudioWatchdog()
        } catch (error: Exception) {
            Log.e("BirdfallGemini", "Gemini Live connection failed", error)
            onState(State.ERROR, error.message ?: error.javaClass.simpleName)
            throw error
        }
    }

    private suspend fun startAudioTransport(live: LiveSession) {
        live.startAudioConversation(
            functionCallHandler = ::handleFunctionCall,
            transcriptHandler = { input, output ->
                Log.i("BirdfallGemini", "Audio transcript event input=${input != null} output=${output != null}")
            },
            goAwayHandler = {
                Log.w("BirdfallGemini", "Gemini Live server sent a go-away notice")
                onState(State.ERROR, "Gemini Live server is preparing to disconnect")
            },
            enableInterruptions = true
        )
        Log.i("BirdfallGemini", "Audio transport started; active=${live.isAudioConversationActive()} closed=${live.isClosed()}")
    }

    private fun startAudioWatchdog() {
        if (audioWatchdogStarted) return
        audioWatchdogStarted = true
        scope.launch {
            var recoveryAttempts = 0
            while (!closed) {
                delay(1500)
                val active = session ?: break
                if (active.isClosed()) {
                    Log.w("BirdfallGemini", "Audio watchdog: live websocket is closed")
                    onState(State.ERROR, "Gemini Live connection closed")
                    break
                }
                val audioActive = runCatching { active.isAudioConversationActive() }.getOrDefault(false)
                if (audioActive) {
                    recoveryAttempts = 0
                    continue
                }
                Log.w("BirdfallGemini", "Audio watchdog: microphone conversation is inactive")
                if (recoveryAttempts >= 2) {
                    onState(State.ERROR, "Microphone capture stopped; reconnect required")
                    break
                }
                recoveryAttempts++
                try {
                    startAudioTransport(active)
                    onState(State.RUNNING, null)
                } catch (error: Exception) {
                    Log.e("BirdfallGemini", "Audio capture recovery attempt $recoveryAttempts failed", error)
                }
            }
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

    /**
     * Pushes a compact foreground-screen summary as system context. This gives
     * Gemini the Android app identity and semantic controls without waiting for
     * a tool call; screenshots remain the source for visual-only elements.
     */
    fun updateScreenContext(snapshot: JSONObject) {
        if (closed || !snapshot.optBoolean("available")) return
        val elements = snapshot.optJSONArray("elements") ?: return
        val compact = org.json.JSONArray()
        for (i in 0 until minOf(elements.length(), 36)) {
            val item = elements.optJSONObject(i) ?: continue
            val label = item.optString("label").take(90)
            val resourceId = item.optString("resource_id").take(120)
            if (label.isBlank() && resourceId.isBlank()) continue
            compact.put(JSONObject()
                .put("label", label)
                .put("resource_id", resourceId)
                .put("bounds", listOf(item.optInt("left"), item.optInt("top"),
                    item.optInt("right"), item.optInt("bottom")))
                .put("clickable", item.optBoolean("clickable"))
                .put("enabled", item.optBoolean("enabled")))
        }
        val contextText = "Live Android screen update (system context, not a user command): " +
            JSONObject().put("foreground_package", snapshot.optString("package"))
                .put("controls", compact).put("truncated", snapshot.optBoolean("truncated")).toString() +
            ". Use this to identify the current app and accessible controls. Confirm targets against the newest screenshot before acting."
        scope.launch {
            try {
                val active = session ?: return@launch
                if (!active.isClosed()) {
                    active.send(content("system") { text(contextText) }, turnComplete = false)
                }
            } catch (error: Exception) {
                if (!closed) Log.w("BirdfallGemini", "Could not update foreground screen context", error)
            }
        }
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
