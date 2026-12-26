// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import helium314.keyboard.latin.utils.DeviceProtectedUtils
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import kotlin.concurrent.thread

/**
 * Built-in offline voice typing for HeliBoard FA, powered by tinyasr.
 *
 * Tap the microphone key in the bottom row to start, tap again to finish.
 * The recognition language follows the current keyboard layout ("fa" or "en").
 * Live partial text is shown as composing text; committed sentences are
 * written into the editor as they become final.
 */
object VoiceDictation {
    private const val TAG = "VoiceDictation"
    private const val SAMPLE_RATE = 16000
    private const val CHUNK_SAMPLES = 5120 // 320 ms, tinyasr's streaming chunk
    private const val MAX_RECORDING_MS = 10 * 60 * 1000L

    private enum class State { IDLE, LOADING, RECORDING, STOPPING }

    private data class Word(val text: String, val join: Boolean)

    @Volatile
    private var state = State.IDLE

    @Volatile
    private var stopRequested = false

    private var modelsPtr = 0L
    private val mainHandler = Handler(Looper.getMainLooper())

    // Set while the microphone permission activity is open.
    private var pendingService: WeakReference<InputMethodService>? = null
    private var pendingLang = "fa"

    val isRecording: Boolean get() = state == State.RECORDING || state == State.LOADING

    /**
     * Called from LatinIME when the voice key is pressed.
     * @param lang recognition language, "fa" or "en" (from the current layout)
     * @param allowed false for password / no-microphone fields
     */
    @Synchronized
    fun toggle(service: InputMethodService, lang: String, allowed: Boolean) {
        when (state) {
            State.RECORDING -> {
                stopRequested = true
                state = State.STOPPING
            }
            State.LOADING, State.STOPPING -> toast(service, msg(lang, loading = true))
            State.IDLE -> {
                if (!allowed) {
                    toast(service, if (lang == "fa") "تایپ صوتی در این فیلد مجاز نیست" else "Voice typing is not available in this field")
                    return
                }
                if (service.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    pendingService = WeakReference(service)
                    pendingLang = lang
                    val intent = Intent(service, VoicePermissionActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    service.startActivity(intent)
                    return
                }
                startLocked(service, lang)
            }
        }
    }

    /** Stops dictation if running (keyboard hidden, subtype changed, service destroyed). */
    @Synchronized
    fun stop() {
        if (state == State.RECORDING) {
            stopRequested = true
            state = State.STOPPING
        } else if (state == State.LOADING) {
            stopRequested = true // recording loop will exit as soon as it starts
        }
    }

    fun onPermissionResult(granted: Boolean) {
        val service = pendingService?.get()
        pendingService = null
        if (service == null) return
        if (!granted) {
            toast(service, if (pendingLang == "fa") "برای تایپ صوتی اجازهٔ میکروفون لازم است" else "Microphone permission is needed for voice typing")
            return
        }
        synchronized(this) {
            if (state == State.IDLE) startLocked(service, pendingLang)
        }
    }

    /**
     * One-time HeliBoard FA defaults for existing installs (fresh installs get
     * them from Defaults): keypress vibration, key borders, remember language
     * per app, and no voice key in the toolbar (it lives in the bottom row).
     */
    fun applyFaDefaults(context: Context) {
        try {
            val prefs = DeviceProtectedUtils.getSharedPreferences(context)
            if (prefs.getBoolean("fa_defaults_v2", false)) return
            val edit = prefs.edit()
            edit.putBoolean("vibrate_on", true)
            edit.putBoolean("theme_key_borders", true)
            edit.putBoolean("save_subtype_per_app", true)
            for (key in listOf("toolbar_keys", "pinned_toolbar_keys")) {
                val value = prefs.getString(key, null) ?: continue
                edit.putString(key, value.replace("VOICE:true", "VOICE:false"))
            }
            edit.putBoolean("fa_defaults_v2", true)
            edit.apply()
        } catch (e: Exception) {
            Log.e(TAG, "applyFaDefaults failed", e)
        }
    }

    private var bannerView: View? = null

    /** Listening banner overlaid at the top of the keyboard (toolbar area). */
    private fun showBanner(serviceRef: WeakReference<InputMethodService>, text: String) {
        mainHandler.post {
            val service = serviceRef.get() ?: return@post
            try {
                val decor = service.window?.window?.decorView as? ViewGroup ?: return@post
                hideBannerLocked()
                val density = service.resources.displayMetrics.density
                val banner = TextView(service).apply {
                    this.text = text
                    setTextColor(Color.WHITE)
                    textSize = 15f
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        cornerRadius = 24f * density
                        setColor(0xE6C62828.toInt())
                    }
                    setPadding((20 * density).toInt(), (8 * density).toInt(), (20 * density).toInt(), (8 * density).toInt())
                    elevation = 8f * density
                }
                val params = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    topMargin = (10 * density).toInt()
                }
                decor.addView(banner, params)
                bannerView = banner
                banner.animate().alpha(0.55f).setDuration(650).withEndAction {
                    banner.animate().alpha(1f).setDuration(650).start()
                }.start()
            } catch (e: Exception) {
                Log.e(TAG, "banner failed", e)
            }
        }
    }

    private fun hideBannerLocked() {
        try {
            (bannerView?.parent as? ViewGroup)?.removeView(bannerView)
        } catch (_: Exception) {}
        bannerView = null
    }

    private fun hideBanner() {
        mainHandler.post { hideBannerLocked() }
    }

    private fun startLocked(service: InputMethodService, lang: String) {
        state = State.LOADING
        stopRequested = false
        val serviceRef = WeakReference(service)
        val appContext = service.applicationContext
        thread(name = "tinyasr-dictation", isDaemon = true) {
            runDictation(appContext, serviceRef, lang)
        }
    }

    private fun runDictation(context: Context, serviceRef: WeakReference<InputMethodService>, lang: String) {
        var sessionPtr = 0L
        var recorder: AudioRecord? = null
        val editor = EditorSync(serviceRef)
        // Start recording immediately and buffer the audio while the model
        // loads, so the first words are not lost.
        val preBuffer = mutableListOf<FloatArray>()
        var buffering = true
        val bufferThread = thread(name = "tinyasr-prebuffer", isDaemon = true) {
            try {
                val rec = createRecorder()
                if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                    recorder = rec
                    rec.startRecording()
                    val shorts = ShortArray(CHUNK_SAMPLES)
                    while (buffering && !stopRequested && preBuffer.size < 60) {
                        val read = rec.read(shorts, 0, shorts.size)
                        if (read > 0) {
                            synchronized(preBuffer) {
                                preBuffer.add(FloatArray(read) { shorts[it] / 32768f })
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "pre-buffer failed", e)
            }
        }
        try {
            if (!TinyAsrNative.ensureLoaded()) {
                fail(serviceRef, lang, "native library missing")
                return
            }
            if (modelsPtr == 0L) {
                showBanner(serviceRef, msg(lang, loading = true))
                val (asrFile, vadFile) = extractModels(context)
                val error = arrayOfNulls<String>(1)
                modelsPtr = TinyAsrNative.nativeLoad(asrFile.absolutePath, vadFile.absolutePath, error)
                if (modelsPtr == 0L) {
                    fail(serviceRef, lang, "model load failed: ${error[0]}")
                    return
                }
            }
            val error = arrayOfNulls<String>(1)
            sessionPtr = TinyAsrNative.nativeSessionNew(modelsPtr, lang, error)
            if (sessionPtr == 0L) {
                fail(serviceRef, lang, "session failed: ${error[0]}")
                return
            }

            buffering = false
            bufferThread.join(2000)
            val rec = recorder
            if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                fail(serviceRef, lang, "microphone unavailable")
                return
            }
            synchronized(this) { if (state == State.LOADING) state = State.RECORDING }
            showBanner(serviceRef, if (lang == "fa") "🎙 در حال گوش دادن… صحبت کنید" else "🎙 Listening… speak now")
            editor.begin()
            synchronized(preBuffer) {
                for (chunk in preBuffer) {
                    editor.onEvents(TinyAsrNative.nativeSessionPush(sessionPtr, chunk), final = false)
                }
                preBuffer.clear()
            }

            val shorts = ShortArray(CHUNK_SAMPLES)
            val startedAt = System.currentTimeMillis()
            while (!stopRequested && System.currentTimeMillis() - startedAt < MAX_RECORDING_MS) {
                val read = rec.read(shorts, 0, shorts.size)
                if (read < 0) {
                    Log.e(TAG, "AudioRecord.read error $read")
                    break
                }
                if (read == 0) continue
                val pcm = FloatArray(read) { shorts[it] / 32768f }
                val json = TinyAsrNative.nativeSessionPush(sessionPtr, pcm)
                editor.onEvents(json, final = false)
            }

            rec.stop()
            val finalJson = TinyAsrNative.nativeSessionFinish(sessionPtr)
            editor.onEvents(finalJson, final = true)
        } catch (e: Exception) {
            Log.e(TAG, "dictation failed", e)
            fail(serviceRef, lang, e.message ?: e.javaClass.simpleName)
        } finally {
            buffering = false
            hideBanner()
            try { recorder?.release() } catch (_: Exception) {}
            if (sessionPtr != 0L) TinyAsrNative.nativeSessionFree(sessionPtr)
            synchronized(this) {
                state = State.IDLE
                stopRequested = false
            }
        }
    }

    private fun createRecorder(): AudioRecord? {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) return null
        val bufferSize = maxOf(minBuffer, CHUNK_SAMPLES * 2 * 4)
        return try {
            @Suppress("MissingPermission") // checked in toggle() before starting
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, bufferSize
            )
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord creation failed", e)
            null
        }
    }

    /** Copies the model assets to internal storage on first use. */
    private fun extractModels(context: Context): Pair<File, File> {
        val dir = File(context.filesDir, "voice").apply { mkdirs() }
        val asr = extractAsset(context, "voice/en-fa.tzf", File(dir, "en-fa.tzf"))
        val vad = extractAsset(context, "voice/silero_vad.onnx", File(dir, "silero_vad.onnx"))
        return asr to vad
    }

    private fun extractAsset(context: Context, asset: String, target: File): File {
        if (target.exists() && target.length() > 0) return target
        val tmp = File(target.parentFile, target.name + ".tmp")
        context.assets.open(asset).use { input ->
            FileOutputStream(tmp).use { out -> input.copyTo(out, 64 * 1024) }
        }
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        Log.i(TAG, "extracted $asset -> ${target.absolutePath} (${target.length()} bytes)")
        return target
    }

    private fun msg(lang: String, loading: Boolean): String =
        if (lang == "fa") "در حال آماده‌سازی مدل صوتی…" else "Preparing the voice model…"

    private fun fail(serviceRef: WeakReference<InputMethodService>, lang: String, reason: String) {
        Log.e(TAG, "voice typing failed: $reason")
        postToast(serviceRef, if (lang == "fa") "تایپ صوتی انجام نشد" else "Voice typing failed")
    }

    private fun toast(service: InputMethodService, text: String) {
        Toast.makeText(service, text, Toast.LENGTH_SHORT).show()
    }

    private fun postToast(serviceRef: WeakReference<InputMethodService>, text: String) {
        mainHandler.post { serviceRef.get()?.let { toast(it, text) } }
    }

    /**
     * Keeps the editor in sync with tinyasr events: committed words are written
     * for good, the partial tail is shown as composing text.
     * All editor operations run on the main thread.
     */
    private class EditorSync(private val serviceRef: WeakReference<InputMethodService>) {
        private val committedWords = mutableListOf<Word>()
        private var partialWords = listOf<Word>()
        private var basePrefix = ""       // leading space when dictating after existing text
        private var writtenToEditor = ""  // prefix of fullText() already committed to the editor

        fun begin() {
            mainHandler.post {
                val ic = serviceRef.get()?.currentInputConnection ?: return@post
                val before = ic.getTextBeforeCursor(1, 0)
                basePrefix = if (!before.isNullOrEmpty() && !before.last().isWhitespace()) " " else ""
            }
        }

        fun onEvents(json: String, final: Boolean) {
            if (json.isBlank() || json == "[]") {
                if (final) finish()
                return
            }
            var sawCommit = false
            try {
                val events = JSONArray(json)
                for (i in 0 until events.length()) {
                    val event = events.getJSONObject(i)
                    when (event.optString("type")) {
                        "commit" -> {
                            committedWords += parseWords(event.optJSONArray("words"))
                            sawCommit = true
                        }
                        "partial" -> {
                            partialWords = parseWords(event.optJSONArray("open")) +
                                    parseWords(event.optJSONArray("tail"))
                        }
                        "replace" -> {
                            committedWords.clear()
                            committedWords += parseWords(event.optJSONArray("words"))
                            partialWords = emptyList()
                            sawCommit = true
                        }
                        // "eou" needs no editor action
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "bad tinyasr JSON: $json", e)
            }
            if (final) finish() else update(sawCommit)
        }

        private fun parseWords(array: JSONArray?): List<Word> {
            if (array == null) return emptyList()
            return (0 until array.length()).map { i ->
                val w: JSONObject = array.getJSONObject(i)
                Word(w.optString("text"), w.optBoolean("join", false))
            }.filter { it.text.isNotEmpty() }
        }

        private fun joinWords(words: List<Word>): String {
            val sb = StringBuilder()
            for ((index, word) in words.withIndex()) {
                if (index > 0 && !word.join && !sb.endsWith(" ") && !sb.endsWith("\n")) sb.append(' ')
                sb.append(word.text)
            }
            return sb.toString()
        }

        private fun fullText(): String {
            val body = joinWords(committedWords + partialWords)
            return if (body.isEmpty()) "" else basePrefix + body
        }

        private fun update(sawCommit: Boolean) {
            val text = fullText()
            val committedText = if (committedWords.isEmpty()) "" else basePrefix + joinWords(committedWords)
            mainHandler.post {
                val ic = serviceRef.get()?.currentInputConnection ?: return@post
                if (sawCommit && committedText.isNotEmpty()) {
                    // Write the final part for good, keeping a separating space
                    // when a partial tail follows it.
                    val target = committedText + if (partialWords.isNotEmpty()) " " else ""
                    if (target.startsWith(writtenToEditor) && target.length > writtenToEditor.length) {
                        ic.commitText(target.substring(writtenToEditor.length), 1)
                        writtenToEditor = target
                    }
                }
                val composing = if (text.startsWith(writtenToEditor)) text.substring(writtenToEditor.length) else text
                ic.setComposingText(composing, 1)
            }
        }

        private fun finish() {
            val text = fullText()
            mainHandler.post {
                val ic = serviceRef.get()?.currentInputConnection ?: return@post
                if (text.isEmpty()) {
                    ic.setComposingText("", 1)
                    ic.finishComposingText()
                    return@post
                }
                val remainder = if (text.startsWith(writtenToEditor)) text.substring(writtenToEditor.length) else text
                val withSpace = if (remainder.isNotEmpty() && !remainder.endsWith(" ") && !remainder.endsWith("\n")) {
                    remainder + " "
                } else remainder
                if (withSpace.isNotEmpty()) ic.commitText(withSpace, 1) else ic.finishComposingText()
                writtenToEditor = text
            }
        }
    }
}
