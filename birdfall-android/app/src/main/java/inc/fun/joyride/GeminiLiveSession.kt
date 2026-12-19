package inc.`fun`.joyride

import android.Manifest
import android.content.Context
import android.util.Log
import androidx.annotation.RequiresPermission
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.LiveSession
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.liveGenerationConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Firebase AI Logic Gemini Live audio transport.
 *
 * This class deliberately owns only the model connection and microphone/audio
 * conversation. Android screen capture and accessibility actions remain in the
 * native service layer and are connected in subsequent integration steps.
 */
@OptIn(PublicPreviewAPI::class)
class GeminiLiveSession(
    context: Context,
    private val onState: (State, String?) -> Unit = { _, _ -> }
) : AutoCloseable {
    enum class State { IDLE, CONNECTING, CONNECTED, RUNNING, CLOSED, ERROR }

    private val appContext = context.applicationContext
    @Volatile private var session: LiveSession? = null
    @Volatile private var closed = false

    private val model by lazy {
        val instruction = content {
            text(
                "You are Birdfall, a helpful Android voice assistant. " +
                "Speak naturally and concisely. Never claim to have tapped, typed, " +
                "opened, or changed anything unless a permitted native phone action " +
                "has actually confirmed it. Ask before sensitive or irreversible actions."
            )
        }
        Firebase.ai(backend = GenerativeBackend.googleAI()).liveModel(
            modelName = "gemini-4-live",
            generationConfig = liveGenerationConfig {
                responseModality = ResponseModality.AUDIO
                speechConfig = SpeechConfig(voice = Voice("FENRIR"))
            },
            systemInstruction = instruction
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
            live.startAudioConversation()
            onState(State.RUNNING, null)
        } catch (error: Exception) {
            Log.e("BirdfallGemini", "Gemini Live connection failed", error)
            onState(State.ERROR, error.message ?: error.javaClass.simpleName)
            throw error
        }
    }

    override fun close() {
        closed = true
        val live = session
        session = null
        runCatching { live?.close() }
        onState(State.CLOSED, null)
    }
}
