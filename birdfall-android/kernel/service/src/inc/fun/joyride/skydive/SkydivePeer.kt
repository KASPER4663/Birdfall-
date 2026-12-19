package inc.`fun`.joyride.skydive

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.atomic.AtomicBoolean
import inc.`fun`.joyride.GeminiLiveSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Firebase Gemini Live peer. Captures one screen image per second and sends it
 * alongside the live microphone conversation. UI actions are routed through the
 * existing Android AccessibilityService, never through shell or arbitrary intents.
 */
internal class SkydivePeer(
    private val owner: SkydiveForeground,
    private val task: String,
    private val permission: Intent,
    private var size: Pair<Int, Int>
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private val captureThread = HandlerThread("Birdfall-screen-capture").apply { start() }
    private val captureHandler = Handler(captureThread.looper)
    @Volatile private var closed = false
    @Volatile private var lastFrameAt = 0L
    @Volatile private var lastOcrAt = 0L
    @Volatile private var lastScreenContextSignature = ""
    @Volatile private var lastScreenContextAt = 0L
    @Volatile private var ocrSnapshot: JSONObject? = null
    private val ocrBusy = AtomicBoolean(false)
    private val textRecognizer = lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private var live: GeminiLiveSession? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    @Volatile private var reader: ImageReader? = null
    // Resize notifications can arrive before createVirtualDisplay() has returned,
    // and callback identity checks prevent retired ImageReaders from feeding frames.
    // and Samsung may emit several resize callbacks for one rotation. Keep the
    // newest request and apply it only after the display/reader pair is ready.
    private var pendingResize: Pair<Int, Int>? = null

    fun start() {
        scope.launch {
            try {
                val session = GeminiLiveSession(owner.applicationContext, ::performPhoneAction, ::currentScreenMap) { state, detail ->
                    Log.i("BirdfallGemini", "Live state=$state detail=${detail.orEmpty()}")
                }
                live = session
                val manager = owner.getSystemService(MediaProjectionManager::class.java)
                    ?: error("Screen capture service unavailable")
                projection = manager.getMediaProjection(Activity.RESULT_OK, permission)
                    ?: error("Screen capture permission expired")
                projection?.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        if (!closed) owner.end("Screen sharing stopped")
                    }

                    override fun onCapturedContentResize(width: Int, height: Int) {
                        if (!closed && width > 1 && height > 1) resize(width to height)
                    }
                }, main)
                createDisplay()
                session.connectAndStartAudio()
                if (!closed) owner.connected(true)
            } catch (error: Exception) {
                Log.e("BirdfallGemini", "Could not start Gemini Live", error)
                if (!closed) owner.end("Gemini connection failed: ${error.message ?: "Check Firebase AI Logic and App Check"}")
            }
        }
    }

    private fun createDisplay() {
        val width = size.first.coerceAtLeast(2)
        val height = size.second.coerceAtLeast(2)
        val density = owner.resources.configuration.densityDpi.coerceAtLeast(1)
        val nextReader = createReader(width, height)
        reader = nextReader
        display = projection?.createVirtualDisplay(
            "Birdfall screen",
            width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            nextReader.surface, null, captureHandler
        ) ?: run {
            nextReader.close()
            reader = null
            error("Could not create screen capture display")
        }
        // A content-resize callback may have raced display creation. Apply only
        // the latest dimensions now that both VirtualDisplay and ImageReader exist.
        pendingResize?.also { requested ->
            pendingResize = null
            resize(requested)
        }
    }

    private fun createReader(width: Int, height: Int): ImageReader {
        val nextReader = ImageReader.newInstance(width, height, android.graphics.PixelFormat.RGBA_8888, 3)
        nextReader.setOnImageAvailableListener({ source ->
            var frame: Bitmap? = null
            try {
                // ImageReader can deliver a queued callback after a resize swaps
                // surfaces. Never acquire from or process a retired reader.
                if (closed || source !== reader) return@setOnImageAvailableListener
                val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
                image.use {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastFrameAt < 950 || closed || source !== reader) return@use
                    lastFrameAt = now
                    val plane = it.planes.firstOrNull() ?: return@use
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    require(pixelStride > 0 && rowStride > 0) { "Invalid screen frame layout" }
                    val paddedWidth = rowStride / pixelStride
                    require(paddedWidth >= it.width) { "Screen frame stride is smaller than its width" }
                    val raw = Bitmap.createBitmap(paddedWidth, it.height, Bitmap.Config.ARGB_8888)
                    try {
                        raw.copyPixelsFromBuffer(plane.buffer)
                        frame = if (paddedWidth != it.width)
                            Bitmap.createBitmap(raw, 0, 0, it.width, it.height)
                        else raw
                    } finally {
                        if (frame !== raw && !raw.isRecycled) raw.recycle()
                    }
                }
                val captured = frame ?: return@setOnImageAvailableListener
                frame = null
                // ML Kit bitmap copying and recognition are deliberately kept off
                // the UI thread so continuous screen analysis cannot freeze One UI.
                analyzeFrameText(captured)
                if (!main.post {
                    try {
                        if (closed || source !== reader) return@post
                        owner.observe()
                        val epoch = owner.generation
                        if (epoch >= 0 && owner.frame(epoch, SystemClock.elapsedRealtime(), captured.width, captured.height)) {
                            scheduleScreenContextUpdate()
                            live?.sendScreenFrame(captured)
                        }
                    } catch (error: Throwable) {
                        Log.e("BirdfallGemini", "Screen frame delivery failed", error)
                        if (!closed) owner.end("Screen capture failed: ${error.javaClass.simpleName}")
                    } finally {
                        if (!captured.isRecycled) captured.recycle()
                    }
                }) {
                    if (!captured.isRecycled) captured.recycle()
                }
            } catch (error: Throwable) {
                Log.e("BirdfallGemini", "Screen frame capture failed", error)
                frame?.let { if (!it.isRecycled) it.recycle() }
                if (!closed) main.post {
                    if (!closed) owner.end("Screen capture failed: ${error.javaClass.simpleName}")
                }
            }
        }, captureHandler)
        return nextReader
    }

    private fun scheduleScreenContextUpdate() {
        if (closed) return
        val now = SystemClock.elapsedRealtime()
        // Accessibility traversal is performed on Android's main thread.
        // Limit it to one sample every 2.5 seconds instead of every video frame.
        if (now - lastScreenContextAt < 2500L) return
        lastScreenContextAt = now
        scope.launch {
            if (!closed) publishScreenContext()
        }
    }

    private fun publishScreenContext() {
        if (closed) return
        val snapshot = currentScreenMap()
        if (!snapshot.optBoolean("available")) return
        val signature = buildString {
            append(snapshot.optString("package"))
            append('|')
            append(snapshot.optJSONArray("elements")?.toString().orEmpty())
        }
        if (signature == lastScreenContextSignature) return
        val now = SystemClock.elapsedRealtime()
        // Avoid flooding the live conversation during animations or rapid layout churn.
        if (lastScreenContextAt != 0L && now - lastScreenContextAt < 700L) return
        lastScreenContextSignature = signature
        lastScreenContextAt = now
        live?.updateScreenContext(snapshot)
    }

    private fun currentScreenMap(): JSONObject {
        if (closed) return JSONObject().put("available", false)
        // AccessibilityService window/tree access is safest on Android's main
        // thread. Gemini may request this tool from its realtime callback thread.
        val snapshot = if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching { SkydiveWindows.instance?.screenMap() }
                .getOrNull() ?: JSONObject().put("available", false)
        } else {
            val latch = CountDownLatch(1)
            var result = JSONObject().put("available", false)
            if (main.post {
                try {
                    if (!closed) {
                        result = runCatching { SkydiveWindows.instance?.screenMap() }
                            .getOrNull() ?: JSONObject().put("available", false)
                    }
                } finally {
                    latch.countDown()
                }
            }) {
                if (!latch.await(2, TimeUnit.SECONDS)) {
                    Log.w("BirdfallGemini", "Screen map request timed out waiting for Android main thread")
                }
            }
            result
        }
        val ocr = ocrSnapshot
        if (ocr != null && SystemClock.elapsedRealtime() - lastOcrAt < 3000L) {
            snapshot.put("recognized_text", ocr)
        }
        return snapshot
    }

    private fun analyzeFrameText(bitmap: Bitmap) {
        val now = SystemClock.elapsedRealtime()
        if (closed || now - lastOcrAt < 900L || !ocrBusy.compareAndSet(false, true)) return
        lastOcrAt = now
        val copy = runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
        if (copy == null) {
            ocrBusy.set(false)
            return
        }
        try {
            textRecognizer.value.process(InputImage.fromBitmap(copy, 0))
                .addOnSuccessListener { vision ->
                    val lines = org.json.JSONArray()
                    vision.textBlocks.forEach { block ->
                        block.lines.forEach { line ->
                            val bounds = line.boundingBox ?: return@forEach
                            if (line.text.isNotBlank() && lines.length() < 80) {
                                lines.put(JSONObject()
                                    .put("text", line.text.take(120))
                                    .put("left", bounds.left).put("top", bounds.top)
                                    .put("right", bounds.right).put("bottom", bounds.bottom))
                            }
                        }
                    }
                    ocrSnapshot = JSONObject()
                        .put("frame_width", bitmap.width)
                        .put("frame_height", bitmap.height)
                        .put("lines", lines)
                }
                .addOnFailureListener { error ->
                    Log.w("BirdfallVision", "On-device text recognition failed", error)
                }
                .addOnCompleteListener {
                    if (!copy.isRecycled) copy.recycle()
                    ocrBusy.set(false)
                }
        } catch (error: Exception) {
            if (!copy.isRecycled) copy.recycle()
            ocrBusy.set(false)
            Log.w("BirdfallVision", "Could not start on-device text recognition", error)
        }
    }

    private fun performPhoneAction(action: String, args: JSONObject): JSONObject {
        if (closed) return JSONObject().put("success", false).put("message", "Session is closed")
        val latch = CountDownLatch(1)
        var result = JSONObject().put("success", false).put("message", "Action timed out")
        main.post {
            try {
                owner.observe()
                val epoch = owner.generation
                if (epoch < 0) {
                    result = JSONObject().put("success", false).put("message", "No safe app window is available")
                    latch.countDown()
                    return@post
                }
                val params = JSONObject().put("input_window", epoch)
                val method = when (action) {
                    "tap" -> {
                        params.put("x", args.optInt("x", -1)).put("y", args.optInt("y", -1))
                        "click"
                    }
                    "tap_element" -> {
                        params.put("label", args.optString("label"))
                            .put("resource_id", args.optString("resource_id"))
                        "tap_element"
                    }
                    "swipe" -> {
                        params.put("x", args.optInt("x", -1)).put("y", args.optInt("y", -1))
                            .put("to_x", args.optInt("x2", -1)).put("to_y", args.optInt("y2", -1))
                        "drag"
                    }
                    "scroll" -> {
                        val x = args.optInt("x", size.first / 2)
                        val y = args.optInt("y", size.second / 2)
                        val delta = (size.second * 0.28).toInt()
                        val direction = args.optString("direction", "down")
                        val toY = if (direction == "up") (y - delta).coerceAtLeast(0)
                            else (y + delta).coerceAtMost(size.second - 1)
                        params.put("x", x).put("y", y).put("to_x", x).put("to_y", toY)
                        "drag"
                    }
                    "type_text" -> {
                        params.put("text", args.optString("text"))
                        "type_text"
                    }
                    "press_key" -> {
                        params.put("key", args.optString("key"))
                        "press_key"
                    }
                    else -> {
                        result = JSONObject().put("success", false).put("message", "Unsupported action")
                        latch.countDown()
                        return@post
                    }
                }
                owner.dispatch(method, params) { ok ->
                    result = JSONObject().put("success", ok)
                        .put("message", if (ok) "Action completed" else "Android rejected the action")
                    latch.countDown()
                }
            } catch (error: Exception) {
                result = JSONObject().put("success", false).put("message", "Action failed safely")
                latch.countDown()
            }
        }
        latch.await(6, TimeUnit.SECONDS)
        return result
    }

    fun resize(next: Pair<Int, Int>) {
        // All size/display/reader mutations are serialized on the main thread.
        // MediaProjection can report the same size repeatedly, especially during
        // Samsung One UI transitions; resizing an already-resized/released display
        // can throw IllegalStateException.
        main.post {
            if (closed) return@post
            val width = next.first.coerceAtLeast(2)
            val height = next.second.coerceAtLeast(2)
            val normalized = width to height
            if (normalized == size) return@post

            val currentDisplay = display
            val oldReader = reader
            if (currentDisplay == null || oldReader == null) {
                pendingResize = normalized
                return@post
            }

            var replacement: ImageReader? = null
            try {
                val density = owner.resources.configuration.densityDpi.coerceAtLeast(1)
                replacement = createReader(width, height)
                // Re-check lifecycle immediately before touching platform objects.
                if (closed || display !== currentDisplay || reader !== oldReader) {
                    replacement.close()
                    return@post
                }
                currentDisplay.resize(width, height, density)
                currentDisplay.setSurface(replacement.surface)
                reader = replacement
                size = normalized
                replacement = null
                runCatching { oldReader.close() }
                    .onFailure { Log.w("BirdfallGemini", "Old screen reader cleanup failed", it) }
            } catch (error: Throwable) {
                replacement?.let { runCatching { it.close() } }
                Log.e("BirdfallGemini", "Could not resize screen stream to ${width}x${height}", error)
                if (!closed) owner.end("Screen sharing could not resize: ${error.javaClass.simpleName}")
            }
        }
    }

    fun interrupt() {
        // Gemini Live's voice activity detection handles conversational barge-in.
    }

    override fun close() {
        closed = true
        runCatching { live?.close() }
        live = null
        if (textRecognizer.isInitialized()) runCatching { textRecognizer.value.close() }
        main.post {
            runCatching { display?.release() }
            display = null
            runCatching { reader?.close() }
            reader = null
            runCatching { projection?.stop() }
            projection = null
            captureThread.quitSafely()
        }
        scope.cancel()
    }
}
