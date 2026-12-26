// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

/**
 * Thin JNI wrapper around the tinyasr C API.
 * The native code lives in app/src/main/jni/voice/tinyasr_jni.cpp and is linked
 * into libjni_latinime together with the prebuilt Rust static library.
 */
object TinyAsrNative {
    @Volatile
    private var loaded = false

    fun ensureLoaded(): Boolean {
        if (loaded) return true
        return try {
            // libjni_latinime is normally already loaded by JniUtils; loading again is a no-op.
            System.loadLibrary("jni_latinime")
            loaded = true
            true
        } catch (e: UnsatisfiedLinkError) {
            false
        }
    }

    /** Loads the recognizer + VAD models from disk. Returns a native handle, or 0 on failure. */
    external fun nativeLoad(asrPath: String, vadPath: String, errorOut: Array<String?>): Long

    external fun nativeFreeModels(modelsPtr: Long)

    /** Starts a live session for one language ("fa" or "en"). Returns a native handle, or 0. */
    external fun nativeSessionNew(modelsPtr: Long, lang: String, errorOut: Array<String?>): Long

    /** Feeds 16 kHz mono float PCM; returns a JSON array of commit/partial/eou events. */
    external fun nativeSessionPush(sessionPtr: Long, pcm: FloatArray): String

    /** Ends the session input; returns the final JSON array of events. */
    external fun nativeSessionFinish(sessionPtr: Long): String

    external fun nativeSessionFree(sessionPtr: Long)
}
