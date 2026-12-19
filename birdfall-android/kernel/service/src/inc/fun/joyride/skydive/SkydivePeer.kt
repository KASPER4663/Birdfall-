package inc.`fun`.joyride.skydive

import android.content.Intent
import android.media.projection.MediaProjection
import android.util.Log
import inc.`fun`.joyride.GeminiLiveSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Provider adapter retained under the existing service-facing name so the
 * foreground/accessibility lifecycle stays stable while transport moves to Gemini.
 *
 * The first migration slice enables Gemini Live audio. Video-frame streaming and
 * native action tools are intentionally separate follow-up slices; no fake
 * screen-control capability is advertised by this audio-only adapter.
 */
internal class SkydivePeer(
    private val owner: SkydiveForeground,
    private val task: String,
    @Suppress("UNUSED_PARAMETER") permission: Intent,
    @Suppress("UNUSED_PARAMETER") size: Pair<Int, Int>
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var closed = false
    private var live: GeminiLiveSession? = null

    fun start() {
        scope.launch {
            try {
                val session = GeminiLiveSession(owner.applicationContext) { state, detail ->
                    Log.i("BirdfallGemini", "Live state=$state detail=${detail.orEmpty()}")
                }
                live = session
                session.connectAndStartAudio()
                if (!closed) owner.connected(true)
            } catch (error: Exception) {
                Log.e("BirdfallGemini", "Could not start Gemini Live", error)
                if (!closed) owner.end("Gemini connection failed: ${error.message ?: "Check Firebase AI Logic and App Check"}")
            }
        }
    }

    fun resize(@Suppress("UNUSED_PARAMETER") next: Pair<Int, Int>) {
        // Audio-only migration slice. Video transport is implemented separately.
    }

    fun interrupt() {
        // Live API barge-in is handled by server VAD in the configured session.
    }

    override fun close() {
        closed = true
        runCatching { live?.close() }
        live = null
        scope.cancel()
    }
}
