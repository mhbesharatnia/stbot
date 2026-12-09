package com.stbot.util

import android.content.Context
import android.content.SharedPreferences

class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.getSharedPreferences("stbot_prefs", Context.MODE_PRIVATE)

    var openAiBaseUrl: String
        get() = sp.getString(KEY_BASE_URL, "https://api.openai.com/v1") ?: "https://api.openai.com/v1"
        set(value) = sp.edit().putString(KEY_BASE_URL, value.trim().trimEnd('/')).apply()

    var openAiApiKey: String
        get() = sp.getString(KEY_API_KEY, "") ?: ""
        set(value) = sp.edit().putString(KEY_API_KEY, value.trim()).apply()

    var openAiModel: String
        get() = sp.getString(KEY_MODEL, "gpt-4o-mini") ?: "gpt-4o-mini"
        set(value) = sp.edit().putString(KEY_MODEL, value.trim()).apply()

    var summaryInstructions: String
        get() = sp.getString(KEY_INSTRUCTIONS, "") ?: ""
        set(value) = sp.edit().putString(KEY_INSTRUCTIONS, value).apply()

    var defaultSttLang: String
        get() = sp.getString(KEY_STT_LANG, "fa") ?: "fa"
        set(value) = sp.edit().putString(KEY_STT_LANG, value).apply()

    var recordingsVisible: Boolean
        get() = sp.getBoolean(KEY_FIRST_RUN, true)
        set(value) = sp.edit().putBoolean(KEY_FIRST_RUN, value).apply()

    private companion object {
        const val KEY_BASE_URL = "openai_base_url"
        const val KEY_API_KEY = "openai_api_key"
        const val KEY_MODEL = "openai_model"
        const val KEY_INSTRUCTIONS = "summary_instructions"
        const val KEY_STT_LANG = "stt_lang"
        const val KEY_FIRST_RUN = "first_run"
    }
}
