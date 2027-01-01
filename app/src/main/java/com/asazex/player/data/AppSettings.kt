package com.asazex.player.data

import android.content.Context
import android.graphics.Color
import com.asazex.player.util.PersonalizeLogic
import com.asazex.player.util.SettingsLogic

/**
 * v2.9 Settings storage. New settings live in "app_settings"; settings
 * that already existed keep their original preference files and keys so
 * nothing the user already chose changes:
 *  - "ui" (grid_mode, sort) from MainActivity
 *  - "player_tools" (background, rotation, decoder, subtitle style)
 *    from PlayerActivity
 * Defaults are exactly the pre-v2.9 behaviour.
 */
class AppSettings(context: Context) {

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val uiPrefs = app.getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)
    private val playerPrefs =
        app.getSharedPreferences(PREFS_PLAYER, Context.MODE_PRIVATE)

    // ----- List -----
    var showFab: Boolean
        get() = prefs.getBoolean(KEY_SHOW_FAB, true)
        set(v) = prefs.edit().putBoolean(KEY_SHOW_FAB, v).apply()

    var newBadgeDays: Int
        get() = SettingsLogic.validNewBadgeDays(prefs.getInt(KEY_NEW_DAYS, 7))
        set(v) = prefs.edit()
            .putInt(KEY_NEW_DAYS, SettingsLogic.validNewBadgeDays(v)).apply()

    var gridMode: Boolean
        get() = uiPrefs.getBoolean(KEY_GRID, false)
        set(v) = uiPrefs.edit().putBoolean(KEY_GRID, v).apply()

    var sortOrdinal: Int
        get() = uiPrefs.getInt(KEY_SORT, 0)
        set(v) = uiPrefs.edit().putInt(KEY_SORT, v.coerceIn(0, 2)).apply()

    // ----- v3.1 View / Sort dialog -----
    /** "all_folders" (incl. hidden), "files" (flat), "folders". */
    var viewMode: String
        get() = prefs.getString(KEY_VIEW_MODE, null)
            ?.takeIf { it in VIEW_MODES } ?: VIEW_FOLDERS
        set(v) = prefs.edit()
            .putString(KEY_VIEW_MODE, if (v in VIEW_MODES) v else VIEW_FOLDERS)
            .apply()

    /** title/date/played/status/length/size/resolution/path/framerate/type */
    var sortField: String
        get() = prefs.getString(KEY_SORT_FIELD, null)
            ?.takeIf { it in SORT_FIELDS } ?: legacySortField()
        set(v) {
            val field = if (v in SORT_FIELDS) v else SORT_DATE
            prefs.edit().putString(KEY_SORT_FIELD, field).apply()
            // Keep the legacy ordinal in step for photo sorting etc.
            sortOrdinal = when (field) {
                SORT_TITLE -> 1
                SORT_SIZE -> 2
                else -> 0
            }
        }

    private fun legacySortField(): String = when (sortOrdinal) {
        1 -> SORT_TITLE
        2 -> SORT_SIZE
        else -> SORT_DATE
    }

    /** true = Oldest / A-Z first, false = Newest / Z-A first. */
    var sortAscending: Boolean
        get() = prefs.getBoolean(KEY_SORT_ASC, false)
        set(v) = prefs.edit().putBoolean(KEY_SORT_ASC, v).apply()

    var showDuration: Boolean
        get() = prefs.getBoolean(KEY_SHOW_DURATION, true)
        set(v) = prefs.edit().putBoolean(KEY_SHOW_DURATION, v).apply()

    var showNewLabel: Boolean
        get() = prefs.getBoolean(KEY_SHOW_NEW_LABEL, true)
        set(v) = prefs.edit().putBoolean(KEY_SHOW_NEW_LABEL, v).apply()

    var showVideoInfo: Boolean
        get() = prefs.getBoolean(KEY_SHOW_VIDEO_INFO, false)
        set(v) = prefs.edit().putBoolean(KEY_SHOW_VIDEO_INFO, v).apply()

    var showSrtBadge: Boolean
        get() = prefs.getBoolean(KEY_SHOW_SRT, true)
        set(v) = prefs.edit().putBoolean(KEY_SHOW_SRT, v).apply()

    var showResumeBar: Boolean
        get() = prefs.getBoolean(KEY_SHOW_RESUME_BAR, true)
        set(v) = prefs.edit().putBoolean(KEY_SHOW_RESUME_BAR, v).apply()

    var hiddenFolders: Set<String>
        get() = prefs.getStringSet(KEY_HIDDEN_FOLDERS, emptySet()) ?: emptySet()
        set(v) = prefs.edit().putStringSet(KEY_HIDDEN_FOLDERS, v).apply()

    fun hideFolder(name: String) {
        hiddenFolders = hiddenFolders + name
    }

    fun unhideFolder(name: String) {
        hiddenFolders = hiddenFolders.filter {
            SettingsLogic.normalizeFolderName(it) !=
                SettingsLogic.normalizeFolderName(name)
        }.toSet()
    }

    // ----- Player -----
    var resumeMode: String
        get() = SettingsLogic.validResumeMode(prefs.getString(KEY_RESUME_MODE, null))
        set(v) = prefs.edit()
            .putString(KEY_RESUME_MODE, SettingsLogic.validResumeMode(v)).apply()

    var backgroundPlay: Boolean
        get() = playerPrefs.getBoolean(KEY_BACKGROUND, false)
        set(v) = playerPrefs.edit().putBoolean(KEY_BACKGROUND, v).apply()

    var pipEnabled: Boolean
        get() = prefs.getBoolean(KEY_PIP, true)
        set(v) = prefs.edit().putBoolean(KEY_PIP, v).apply()

    /** 0 auto, 1 portrait, 2 landscape — same values PlayerActivity used. */
    var rotationMode: Int
        get() = SettingsLogic.validOrientation(playerPrefs.getInt(KEY_ROTATION, 0))
        set(v) = playerPrefs.edit()
            .putInt(KEY_ROTATION, SettingsLogic.validOrientation(v)).apply()

    var defaultAspect: String
        get() = SettingsLogic.validAspect(prefs.getString(KEY_ASPECT, null))
        set(v) = prefs.edit()
            .putString(KEY_ASPECT, SettingsLogic.validAspect(v)).apply()

    var gestureBrightness: Boolean
        get() = prefs.getBoolean(KEY_G_BRIGHTNESS, true)
        set(v) = prefs.edit().putBoolean(KEY_G_BRIGHTNESS, v).apply()

    var gestureVolume: Boolean
        get() = prefs.getBoolean(KEY_G_VOLUME, true)
        set(v) = prefs.edit().putBoolean(KEY_G_VOLUME, v).apply()

    var gestureSeek: Boolean
        get() = prefs.getBoolean(KEY_G_SEEK, true)
        set(v) = prefs.edit().putBoolean(KEY_G_SEEK, v).apply()

    var gestureDoubleTap: Boolean
        get() = prefs.getBoolean(KEY_G_DOUBLE_TAP, true)
        set(v) = prefs.edit().putBoolean(KEY_G_DOUBLE_TAP, v).apply()

    var kidsLock: Boolean
        get() = prefs.getBoolean(KEY_KIDS_LOCK, false)
        set(v) = prefs.edit().putBoolean(KEY_KIDS_LOCK, v).apply()

    // ----- v4.6 ঘুম পাহারা (sleep guard) -----
    /** Face-down/covered 5s pauses + dims. No camera, no eye check. */
    var sleepGuard: Boolean
        get() = prefs.getBoolean(KEY_SLEEP_GUARD, false)
        set(v) = prefs.edit().putBoolean(KEY_SLEEP_GUARD, v).apply()

    /** true = resume by itself when uncovered; false = ask first. */
    var sleepGuardAutoResume: Boolean
        get() = prefs.getBoolean(KEY_SLEEP_GUARD_AUTO, true)
        set(v) = prefs.edit().putBoolean(KEY_SLEEP_GUARD_AUTO, v).apply()

    var fastSeekSeconds: Int
        get() = SettingsLogic.validFastSeekSeconds(
            prefs.getInt(KEY_FAST_SEEK, 10)
        )
        set(v) = prefs.edit()
            .putInt(KEY_FAST_SEEK, SettingsLogic.validFastSeekSeconds(v)).apply()

    // ----- Decoder -----
    var decoder: String
        get() = SettingsLogic.validDecoder(playerPrefs.getString(KEY_DECODER, null))
        set(v) = playerPrefs.edit()
            .putString(KEY_DECODER, SettingsLogic.validDecoder(v)).apply()

    // ----- Audio -----
    var volumeBoostOn: Boolean
        get() = prefs.getBoolean(KEY_BOOST_ON, false)
        set(v) = prefs.edit().putBoolean(KEY_BOOST_ON, v).apply()

    var volumeBoostPercent: Int
        get() = SettingsLogic.validBoostPercent(prefs.getInt(KEY_BOOST_PCT, 150))
        set(v) = prefs.edit()
            .putInt(KEY_BOOST_PCT, SettingsLogic.validBoostPercent(v)).apply()

    var preferredAudioLang: String
        get() = SettingsLogic.validLanguage(prefs.getString(KEY_AUDIO_LANG, null))
        set(v) = prefs.edit()
            .putString(KEY_AUDIO_LANG, SettingsLogic.validLanguage(v)).apply()

    var fadeOnSeek: Boolean
        get() = prefs.getBoolean(KEY_FADE_SEEK, false)
        set(v) = prefs.edit().putBoolean(KEY_FADE_SEEK, v).apply()

    // ----- Subtitle -----
    var subtitleEnabled: Boolean
        get() = prefs.getBoolean(KEY_SUB_ENABLED, true)
        set(v) = prefs.edit().putBoolean(KEY_SUB_ENABLED, v).apply()

    var subtitleSizeSp: Float
        get() = playerPrefs.getFloat(KEY_SUB_SIZE, 18f)
        set(v) = playerPrefs.edit().putFloat(KEY_SUB_SIZE, v).apply()

    var subtitleColor: Int
        get() = playerPrefs.getInt(KEY_SUB_COLOR, Color.WHITE)
        set(v) = playerPrefs.edit().putInt(KEY_SUB_COLOR, v).apply()

    var subtitlePanel: Boolean
        get() = playerPrefs.getBoolean(KEY_SUB_PANEL, true)
        set(v) = playerPrefs.edit().putBoolean(KEY_SUB_PANEL, v).apply()

    var preferredSubLang: String
        get() = SettingsLogic.validLanguage(prefs.getString(KEY_SUB_LANG, null))
        set(v) = prefs.edit()
            .putString(KEY_SUB_LANG, SettingsLogic.validLanguage(v)).apply()

    // ----- General -----
    var theme: String
        get() = SettingsLogic.validTheme(prefs.getString(KEY_THEME, null))
        set(v) = prefs.edit()
            .putString(KEY_THEME, SettingsLogic.validTheme(v)).apply()

    // ----- v4.7 নিজের মতো সাজানো: accent colour (রঙ বদলাও) -----
    /** Default "blue" is exactly the pre-v4.7 look. */
    var accentKey: String
        get() = PersonalizeLogic.validAccentKey(
            prefs.getString(KEY_ACCENT, null)
        )
        set(v) = prefs.edit()
            .putString(KEY_ACCENT, PersonalizeLogic.validAccentKey(v))
            .apply()

    val accent: PersonalizeLogic.AccentTheme
        get() = PersonalizeLogic.accentFor(accentKey)

    var quitButton: Boolean
        get() = prefs.getBoolean(KEY_QUIT, false)
        set(v) = prefs.edit().putBoolean(KEY_QUIT, v).apply()

    /** v3.1 App Language: "bn" or "en" (settings headers/rows). */
    var appLanguage: String
        get() = if (prefs.getString(KEY_APP_LANGUAGE, null) == "bn") "bn" else "en"
        set(v) = prefs.edit()
            .putString(KEY_APP_LANGUAGE, if (v == "bn") "bn" else "en").apply()

    /**
     * v3.1 Development > Reset settings. Clears only the three settings
     * preference files; Privacy vault, admin, playlists and resume
     * positions live elsewhere and are untouched.
     */
    fun resetSettings() {
        prefs.edit().clear().apply()
        uiPrefs.edit().clear().apply()
        playerPrefs.edit().clear().apply()
    }

    // ----- Export / Import -----

    fun exportMap(): Map<String, Any?> = mapOf(
        "show_fab" to showFab,
        "new_badge_days" to newBadgeDays,
        "grid_mode" to gridMode,
        "sort" to sortOrdinal,
        "resume_mode" to resumeMode,
        "background" to backgroundPlay,
        "pip_enabled" to pipEnabled,
        "rotation" to rotationMode,
        "default_aspect" to defaultAspect,
        "gesture_brightness" to gestureBrightness,
        "gesture_volume" to gestureVolume,
        "gesture_seek" to gestureSeek,
        "gesture_double_tap" to gestureDoubleTap,
        "kids_lock" to kidsLock,
        "fast_seek_seconds" to fastSeekSeconds,
        "decoder" to decoder,
        "volume_boost_on" to volumeBoostOn,
        "volume_boost_percent" to volumeBoostPercent,
        "preferred_audio_lang" to preferredAudioLang,
        "fade_on_seek" to fadeOnSeek,
        "subtitle_enabled" to subtitleEnabled,
        "sub_text_size" to subtitleSizeSp,
        "sub_text_color" to subtitleColor,
        "sub_panel" to subtitlePanel,
        "preferred_sub_lang" to preferredSubLang,
        "theme" to theme,
        "accent" to accentKey,
        "quit_button" to quitButton,
        "hidden_folders" to hiddenFolders.sorted()
    )

    /** Apply an imported map; returns how many settings were applied. */
    fun importMap(values: Map<String, Any>): Int {
        var applied = 0
        for ((key, value) in values) {
            val ok = when (key) {
                "show_fab" -> (value as? Boolean)?.let { showFab = it; true }
                "new_badge_days" -> (value as? Number)?.let {
                    newBadgeDays = it.toInt(); true
                }
                "grid_mode" -> (value as? Boolean)?.let { gridMode = it; true }
                "sort" -> (value as? Number)?.let { sortOrdinal = it.toInt(); true }
                "resume_mode" -> (value as? String)?.let { resumeMode = it; true }
                "background" -> (value as? Boolean)?.let {
                    backgroundPlay = it; true
                }
                "pip_enabled" -> (value as? Boolean)?.let { pipEnabled = it; true }
                "rotation" -> (value as? Number)?.let {
                    rotationMode = it.toInt(); true
                }
                "default_aspect" -> (value as? String)?.let {
                    defaultAspect = it; true
                }
                "gesture_brightness" -> (value as? Boolean)?.let {
                    gestureBrightness = it; true
                }
                "gesture_volume" -> (value as? Boolean)?.let {
                    gestureVolume = it; true
                }
                "gesture_seek" -> (value as? Boolean)?.let {
                    gestureSeek = it; true
                }
                "gesture_double_tap" -> (value as? Boolean)?.let {
                    gestureDoubleTap = it; true
                }
                "kids_lock" -> (value as? Boolean)?.let { kidsLock = it; true }
                "fast_seek_seconds" -> (value as? Number)?.let {
                    fastSeekSeconds = it.toInt(); true
                }
                "decoder" -> (value as? String)?.let { decoder = it; true }
                "volume_boost_on" -> (value as? Boolean)?.let {
                    volumeBoostOn = it; true
                }
                "volume_boost_percent" -> (value as? Number)?.let {
                    volumeBoostPercent = it.toInt(); true
                }
                "preferred_audio_lang" -> (value as? String)?.let {
                    preferredAudioLang = it; true
                }
                "fade_on_seek" -> (value as? Boolean)?.let {
                    fadeOnSeek = it; true
                }
                "subtitle_enabled" -> (value as? Boolean)?.let {
                    subtitleEnabled = it; true
                }
                "sub_text_size" -> (value as? Number)?.let {
                    subtitleSizeSp = it.toFloat(); true
                }
                "sub_text_color" -> (value as? Number)?.let {
                    subtitleColor = it.toInt(); true
                }
                "sub_panel" -> (value as? Boolean)?.let {
                    subtitlePanel = it; true
                }
                "preferred_sub_lang" -> (value as? String)?.let {
                    preferredSubLang = it; true
                }
                "theme" -> (value as? String)?.let { theme = it; true }
                "accent" -> (value as? String)?.let {
                    accentKey = it; true
                }
                "quit_button" -> (value as? Boolean)?.let { quitButton = it; true }
                "hidden_folders" -> (value as? List<*>)?.let { list ->
                    hiddenFolders =
                        list.filterIsInstance<String>().toSet(); true
                }
                else -> null
            }
            if (ok == true) applied++
        }
        return applied
    }

    companion object {
        private const val PREFS = "app_settings"
        private const val PREFS_UI = "ui"
        private const val PREFS_PLAYER = "player_tools"

        private const val KEY_SHOW_FAB = "show_fab"
        private const val KEY_NEW_DAYS = "new_badge_days"
        private const val KEY_GRID = "grid_mode"
        private const val KEY_SORT = "sort"
        private const val KEY_HIDDEN_FOLDERS = "hidden_folders"
        private const val KEY_RESUME_MODE = "resume_mode"
        private const val KEY_BACKGROUND = "background"
        private const val KEY_PIP = "pip_enabled"
        private const val KEY_ROTATION = "rotation"
        private const val KEY_ASPECT = "default_aspect"
        private const val KEY_G_BRIGHTNESS = "gesture_brightness"
        private const val KEY_G_VOLUME = "gesture_volume"
        private const val KEY_G_SEEK = "gesture_seek"
        private const val KEY_G_DOUBLE_TAP = "gesture_double_tap"
        private const val KEY_KIDS_LOCK = "kids_lock"
        private const val KEY_SLEEP_GUARD = "sleep_guard"
        private const val KEY_SLEEP_GUARD_AUTO = "sleep_guard_auto_resume"
        private const val KEY_FAST_SEEK = "fast_seek_seconds"
        private const val KEY_DECODER = "decoder"
        private const val KEY_BOOST_ON = "volume_boost_on"
        private const val KEY_BOOST_PCT = "volume_boost_percent"
        private const val KEY_AUDIO_LANG = "preferred_audio_lang"
        private const val KEY_FADE_SEEK = "fade_on_seek"
        private const val KEY_SUB_ENABLED = "subtitle_enabled"
        private const val KEY_SUB_SIZE = "sub_text_size"
        private const val KEY_SUB_COLOR = "sub_text_color"
        private const val KEY_SUB_PANEL = "sub_panel"
        private const val KEY_SUB_LANG = "preferred_sub_lang"
        private const val KEY_THEME = "theme"
        private const val KEY_ACCENT = "accent_key"
        private const val KEY_QUIT = "quit_button"
        private const val KEY_VIEW_MODE = "view_mode"
        private const val KEY_SORT_FIELD = "sort_field"
        private const val KEY_SORT_ASC = "sort_ascending"
        private const val KEY_SHOW_DURATION = "show_duration"
        private const val KEY_SHOW_NEW_LABEL = "show_new_label"
        private const val KEY_SHOW_VIDEO_INFO = "show_video_info"
        private const val KEY_SHOW_SRT = "show_srt_badge"
        private const val KEY_SHOW_RESUME_BAR = "show_resume_bar"
        private const val KEY_APP_LANGUAGE = "app_language"

        const val VIEW_ALL_FOLDERS = "all_folders"
        const val VIEW_FILES = "files"
        const val VIEW_FOLDERS = "folders"
        val VIEW_MODES = listOf(VIEW_ALL_FOLDERS, VIEW_FILES, VIEW_FOLDERS)

        const val SORT_TITLE = "title"
        const val SORT_DATE = "date"
        const val SORT_PLAYED = "played"
        const val SORT_STATUS = "status"
        const val SORT_LENGTH = "length"
        const val SORT_SIZE = "size"
        const val SORT_RESOLUTION = "resolution"
        const val SORT_PATH = "path"
        const val SORT_FRAMERATE = "framerate"
        const val SORT_TYPE = "type"
        val SORT_FIELDS = listOf(
            SORT_TITLE, SORT_DATE, SORT_PLAYED, SORT_STATUS, SORT_LENGTH,
            SORT_SIZE, SORT_RESOLUTION, SORT_PATH, SORT_FRAMERATE, SORT_TYPE
        )
    }
}
