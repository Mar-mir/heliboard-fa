#!/usr/bin/env python3
"""Apply the HeliBoard FA changes to a pristine HeliBoard checkout.

Every replacement is exact and counted: if upstream changes and a pattern no
longer matches, the build fails loudly instead of silently shipping a
half-patched keyboard.

Usage: apply_patch.py <path-to-heliboard-checkout>
"""
import pathlib
import sys

ROOT = pathlib.Path(sys.argv[1]).resolve()

FA_SUBTYPE = "fa§KeyboardLayoutSet=MAIN:farsi|SYMBOLS:symbols_arabic,NoShiftKey"
EN_SUBTYPE = "en-US§SupportTouchPositionCorrection,TrySuppressingImeSwitcher"


def patch(rel_path: str, replacements: list[tuple[str, str, int]]) -> None:
    path = ROOT / rel_path
    text = path.read_text(encoding="utf-8")
    for old, new, expected in replacements:
        count = text.count(old)
        if count != expected:
            raise SystemExit(
                f"PATCH FAILED in {rel_path}: expected {expected} occurrence(s), "
                f"found {count} of:\n{old!r}"
            )
        text = text.replace(old, new)
    path.write_text(text, encoding="utf-8")
    print(f"patched {rel_path}")


# --- App identity: install side by side with the original HeliBoard, arm64 only
patch("app/build.gradle.kts", [
    ('applicationId = "helium314.keyboard"',
     'applicationId = "ir.rashad.heliboardfa"', 1),
    ('targetSdk = 37', 'targetSdk = 35', 1),
    ('abiFilters.addAll(listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64"))',
     'abiFilters.addAll(listOf("arm64-v8a"))', 1),
    ('versionName = "4.3-beta2"',
     'versionName = "4.3-beta2-fa7"', 1),
    ('            applicationIdSuffix = ".debug"\n', '', 2),
    ('output.outputFileName = "HeliBoard_${defaultConfig.versionName}-${variant.buildType}.apk"',
     'output.outputFileName = "HeliBoardFA_${defaultConfig.versionName}-${variant.buildType}.apk"', 1),
    ('''    buildTypes {
        release {
            isMinifyEnabled = true''',
     '''    signingConfigs {
        create("release") {
            storeFile = file(System.getenv("KEYSTORE_PATH") ?: "missing.keystore")
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = "heliboardfa"
            keyPassword = System.getenv("KEYSTORE_PASSWORD")
            storeType = "PKCS12"
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true''', 1),
    ('''            // and for better performance in case users want to install a debug APK
            isMinifyEnabled = true''',
     '''            // and for better performance in case users want to install a debug APK
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true''', 1),
])

patch("app/src/main/res/values/donottranslate.xml", [
    ('<string name="english_ime_name" translatable="false">HeliBoard</string>',
     '<string name="english_ime_name" translatable="false">HeliBoard FA</string>', 1),
])
patch("app/src/main/res/values/clip_provider.xml", [
    ("helium314.keyboard.clipprovider", "ir.rashad.heliboardfa.clipprovider", 1),
])
patch("app/src/main/res/values/gesture_data.xml", [
    ("helium314.keyboard.provider", "ir.rashad.heliboardfa.provider", 1),
])

# --- Microphone permission + permission activity (no INTERNET permission is added)
patch("app/src/main/AndroidManifest.xml", [
    ('<uses-permission android:name="android.permission.READ_CONTACTS" />',
     '<uses-permission android:name="android.permission.READ_CONTACTS" />\n'
     '    <uses-permission android:name="android.permission.RECORD_AUDIO" />', 1),
    ("    </application>",
     '        <activity android:name="helium314.keyboard.latin.voice.VoicePermissionActivity"\n'
     '                android:theme="@android:style/Theme.Translucent.NoTitleBar"\n'
     '                android:excludeFromRecents="true"\n'
     '                android:exported="false" />\n'
     "    </application>", 1),
])

# --- Defaults: only Persian + English enabled, Persian selected, language key shown
patch("app/src/main/java/helium314/keyboard/latin/settings/Defaults.kt", [
    ("import helium314.keyboard.latin.common.Constants.Separators\n"
     "import helium314.keyboard.latin.common.Constants.Subtype.ExtraValue\n", "", 1),
    ("const val PREF_THEME_KEY_BORDERS = false",
     "const val PREF_THEME_KEY_BORDERS = true", 1),
    ("const val PREF_VIBRATE_ON = false",
     "const val PREF_VIBRATE_ON = true", 1),
    ("const val PREF_SAVE_SUBTYPE_PER_APP = false",
     "const val PREF_SAVE_SUBTYPE_PER_APP = true", 1),
    ("const val PREF_SHOW_LANGUAGE_SWITCH_KEY = false",
     "const val PREF_SHOW_LANGUAGE_SWITCH_KEY = true", 1),
    ('''    const val PREF_ADDITIONAL_SUBTYPES = "de${Separators.SET}${ExtraValue.KEYBOARD_LAYOUT_SET}=MAIN:qwerty${Separators.SETS}" +
            "fr${Separators.SET}${ExtraValue.KEYBOARD_LAYOUT_SET}=MAIN:qwertz${Separators.SETS}" +
            "hu${Separators.SET}${ExtraValue.KEYBOARD_LAYOUT_SET}=MAIN:qwerty"''',
     '    const val PREF_ADDITIONAL_SUBTYPES = ""', 1),
    ('const val PREF_ENABLED_SUBTYPES = ""',
     f'const val PREF_ENABLED_SUBTYPES = "{FA_SUBTYPE};{EN_SUBTYPE}"', 1),
    ('const val PREF_SELECTED_SUBTYPE = ""',
     f'const val PREF_SELECTED_SUBTYPE = "{FA_SUBTYPE}"', 1),
])

# --- Fallback default subtypes are also exactly Persian + English
patch("app/src/main/java/helium314/keyboard/latin/utils/SubtypeSettings.kt", [
    ('''    private fun getDefaultEnabledSubtypes(): List<InputMethodSubtype> {
        if (systemSubtypes.isNotEmpty()) return systemSubtypes
        val subtypes = systemLocales.mapNotNull { locale ->
            val subtypesOfLocale = resourceSubtypesByLocale[locale]
            // get best match
                ?: LocaleUtils.getBestMatch(locale, resourceSubtypesByLocale.keys) {it}?.let { resourceSubtypesByLocale[it] }
            subtypesOfLocale?.firstOrNull()
        }
        if (subtypes.isEmpty()) {
            // hardcoded fallback to en-US for weird cases
            systemSubtypes.add(resourceSubtypesByLocale[Locale.US]!!.first())
        } else {
            systemSubtypes.addAll(subtypes)
        }
        return systemSubtypes
    }''',
     '''    private fun getDefaultEnabledSubtypes(): List<InputMethodSubtype> {
        // HeliBoard FA: the default writing languages are Persian and English only,
        // independent of the system locales.
        if (systemSubtypes.isNotEmpty()) return systemSubtypes
        resourceSubtypesByLocale[Locale("fa")]?.firstOrNull()?.let { systemSubtypes.add(it) }
        resourceSubtypesByLocale[Locale.US]?.firstOrNull()?.let { systemSubtypes.add(it) }
        return systemSubtypes
    }''', 1),
])

# --- Voice key lives in the main keyboard, not in the toolbar
patch("app/src/main/java/helium314/keyboard/latin/utils/ToolbarUtils.kt", [
    ("val default = listOf(SETTINGS, VOICE, CLIPBOARD, UNDO, REDO, SELECT_WORD, COPY, PASTE, LEFT, RIGHT)",
     "val default = listOf(SETTINGS, CLIPBOARD, UNDO, REDO, SELECT_WORD, COPY, PASTE, LEFT, RIGHT)", 1),
])

# --- Wire the voice key to built-in tinyasr dictation instead of an external IME
patch("app/src/main/java/helium314/keyboard/latin/LatinIME.java", [
    ("import helium314.keyboard.settings.SettingsActivity2;",
     "import helium314.keyboard.latin.voice.VoiceDictation;\n"
     "import helium314.keyboard.settings.SettingsActivity2;", 1),
    ('''        if (KeyCode.VOICE_INPUT == event.getKeyCode()) {
            mRichImm.switchToShortcutIme(this);
        }''',
     '''        if (KeyCode.VOICE_INPUT == event.getKeyCode()) {
            // HeliBoard FA: built-in offline voice typing (tinyasr), language
            // follows the current layout. No external voice IME is involved.
            final String voiceLang = "fa".equals(mRichImm.getCurrentSubtypeLocale().getLanguage()) ? "fa" : "en";
            VoiceDictation.INSTANCE.toggle(this, voiceLang, mSettings.getCurrent().mShowsVoiceInputKey);
        }''', 1),
    ('''    public void onCreate() {
        mSettings.startListener();''',
     '''    public void onCreate() {
        VoiceDictation.INSTANCE.applyFaDefaults(this);
        mSettings.startListener();''', 1),
    ('''    public void onFinishInputView(final boolean finishingInput) {
        StatsUtils.onFinishInputView();''',
     '''    public void onFinishInputView(final boolean finishingInput) {
        VoiceDictation.INSTANCE.stop();
        StatsUtils.onFinishInputView();''', 1),
    ('''    public void onDestroy() {
        mClipboardHistoryManager.onDestroy();''',
     '''    public void onDestroy() {
        VoiceDictation.INSTANCE.stop();
        mClipboardHistoryManager.onDestroy();''', 1),
])

# --- Link the tinyasr JNI bridge + prebuilt Rust static library into libjni_latinime
patch("app/src/main/jni/Android.mk", [
    ("""LOCAL_MODULE := libjni_latinime_common_static""",
     """LOCAL_MODULE := libjni_latinime_common_static""", 1),
    ("""######################################
include $(CLEAR_VARS)

# All code in LOCAL_WHOLE_STATIC_LIBRARIES will be built into this shared library.
LOCAL_WHOLE_STATIC_LIBRARIES := libjni_latinime_common_static""",
     """######################################
# tinyasr (Rust) prebuilt static library, placed here by the build workflow
include $(CLEAR_VARS)
LOCAL_MODULE := tinyasr_prebuilt
LOCAL_SRC_FILES := voice/prebuilt/$(TARGET_ARCH_ABI)/libtinyasr.a
include $(PREBUILT_STATIC_LIBRARY)

######################################
include $(CLEAR_VARS)

LOCAL_C_INCLUDES += $(LOCAL_PATH)/voice
LOCAL_SRC_FILES := voice/tinyasr_jni.cpp

# All code in LOCAL_WHOLE_STATIC_LIBRARIES will be built into this shared library.
LOCAL_WHOLE_STATIC_LIBRARIES := libjni_latinime_common_static tinyasr_prebuilt
LOCAL_LDLIBS := -llog -lm -ldl""", 1),
])

print("All HeliBoard FA patches applied.")
