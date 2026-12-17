package com.rudariflow.voice.text

import android.content.Context
import android.content.SharedPreferences

/** The setting defaults and valid values, as plain data (JVM-testable). */
data class PrefsData(
    val language: String = "auto",
    val autoStart: Boolean = true,
    val autoStopSeconds: Int = 0,
    val switchBack: Boolean = false,
    val dictionary: List<String> = emptyList(),
    val replacements: List<Replacement> = emptyList(),
    val swissSpelling: Boolean = true,
    val aiCleanup: Boolean = true,
) {
    companion object {
        val LANGUAGES = listOf("auto", "de", "en")
    }
}

/** SharedPreferences wrapper. Lists are stored as JSON strings via [MiniJson]. */
class Prefs(private val sp: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("rudariflow", Context.MODE_PRIVATE))

    private val d = PrefsData()

    var language: String
        get() = sp.getString(K_LANGUAGE, d.language).takeIf { it in PrefsData.LANGUAGES } ?: d.language
        set(v) = sp.edit().putString(K_LANGUAGE, if (v in PrefsData.LANGUAGES) v else d.language).apply()

    var autoStart: Boolean
        get() = sp.getBoolean(K_AUTO_START, d.autoStart)
        set(v) = sp.edit().putBoolean(K_AUTO_START, v).apply()

    /** 0 = off. */
    var autoStopSeconds: Int
        get() = sp.getInt(K_AUTO_STOP, d.autoStopSeconds).coerceAtLeast(0)
        set(v) = sp.edit().putInt(K_AUTO_STOP, v.coerceAtLeast(0)).apply()

    var switchBack: Boolean
        get() = sp.getBoolean(K_SWITCH_BACK, d.switchBack)
        set(v) = sp.edit().putBoolean(K_SWITCH_BACK, v).apply()

    var dictionary: List<String>
        get() = MiniJson.decodeStrings(sp.getString(K_DICTIONARY, null))
        set(v) = sp.edit().putString(K_DICTIONARY, MiniJson.encodeStrings(v)).apply()

    var replacements: List<Replacement>
        get() = MiniJson.decodeReplacements(sp.getString(K_REPLACEMENTS, null))
        set(v) = sp.edit().putString(K_REPLACEMENTS, MiniJson.encodeReplacements(v)).apply()

    /** ss in place of ß in every dictation. */
    var swissSpelling: Boolean
        get() = sp.getBoolean(K_SWISS_SPELLING, d.swissSpelling)
        set(v) = sp.edit().putBoolean(K_SWISS_SPELLING, v).apply()

    /** The AI correction after each dictation (the chip in the panel). */
    var aiCleanup: Boolean
        get() = sp.getBoolean(K_AI_CLEANUP, d.aiCleanup)
        set(v) = sp.edit().putBoolean(K_AI_CLEANUP, v).apply()

    fun snapshot() =
        PrefsData(language, autoStart, autoStopSeconds, switchBack, dictionary, replacements, swissSpelling, aiCleanup)

    private companion object {
        const val K_LANGUAGE = "language"
        const val K_AUTO_START = "autoStart"
        const val K_AUTO_STOP = "autoStopSeconds"
        const val K_SWITCH_BACK = "switchBack"
        const val K_DICTIONARY = "dictionary"
        const val K_REPLACEMENTS = "replacements"
        const val K_SWISS_SPELLING = "swissSpelling"
        const val K_AI_CLEANUP = "aiCleanup"
    }
}
