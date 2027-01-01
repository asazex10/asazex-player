package com.asazex.player

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import com.asazex.player.ui.PlainDialogs
import androidx.appcompat.app.AppCompatActivity
import com.asazex.player.data.AppSettings
import com.asazex.player.data.PersonalizeStore
import com.asazex.player.ui.PersonalizeUi
import com.asazex.player.util.PersonalizeLogic
import com.asazex.player.data.VaultAccountStore
import com.asazex.player.data.VideoRepository
import com.asazex.player.data.WatchedStore
import com.asazex.player.util.SettingsLogic

/**
 * v2.9 Settings screen, structured in sections (List / Player /
 * Decoder / Audio / Subtitle / General) with NS. Player's own design.
 * Every row writes through AppSettings and takes effect in the app.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var settings: AppSettings
    private lateinit var content: LinearLayout

    /** v3.1: null = top-level list, otherwise the open section key. */
    private var currentSection: String? = null

    private val isBengali: Boolean get() = settings.appLanguage == "bn"

    private val exportLauncher =
        registerForActivityResult(
            ActivityResultContracts.CreateDocument("application/json")
        ) { uri ->
            if (uri == null) return@registerForActivityResult
            try {
                val json = SettingsLogic.exportJson(settings.exportMap())
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(
                    this, "সেটিংস সেভ হয়েছে (Settings saved)", Toast.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                Toast.makeText(
                    this, "সেভ করা যায়নি (Could not save)", Toast.LENGTH_LONG
                ).show()
            }
        }

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            try {
                val text = contentResolver.openInputStream(uri)
                    ?.bufferedReader(Charsets.UTF_8)?.readText().orEmpty()
                val values = SettingsLogic.importJson(text)
                val applied = settings.importMap(values)
                val message = if (applied > 0) {
                    "${applied}টি সেটিংস নেওয়া হয়েছে (${applied} settings imported)"
                } else {
                    "এই ফাইলে সেটিংস পাওয়া যায়নি (No settings found)"
                }
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                if (applied > 0) buildContent()
            } catch (e: Exception) {
                Toast.makeText(
                    this, "ফাইল পড়া যায়নি (Could not read file)",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    // v4.7 পিছনের ছবি: pick from the gallery, copied into the app.
    private val backgroundLauncher =
        registerForActivityResult(
            ActivityResultContracts.GetContent()
        ) { uri ->
            if (uri == null) return@registerForActivityResult
            Thread {
                val ok = PersonalizeStore(this).saveBackground(uri)
                runOnUiThread {
                    Toast.makeText(
                        this,
                        if (ok) {
                            "পিছনের ছবি বসানো হয়েছে, হোমে গিয়ে দেখো"
                        } else {
                            "ছবিটা বসানো যায়নি, অন্য ছবি দিয়ে চেষ্টা করো"
                        },
                        Toast.LENGTH_LONG
                    ).show()
                    if (ok) buildContent()
                }
            }.start()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        settings = AppSettings(this)
        content = findViewById(R.id.settingsContent)
        findViewById<View>(R.id.settingsBack).setOnClickListener { goBack() }
        onBackPressedDispatcher.addCallback(
            this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = goBack()
            }
        )
        applyThemeBackground()
        buildContent()
    }

    override fun onResume() {
        super.onResume()
        // Refresh row states (e.g. Private Folder PIN set/removed in the
        // vault) when coming back; the open section is kept.
        if (::content.isInitialized) buildContent()
    }

    private fun goBack() {
        if (currentSection != null) {
            currentSection = null
            buildContent()
        } else {
            finish()
        }
    }

    private fun applyThemeBackground() {
        val root = findViewById<View>(R.id.settingsRoot)
        when (settings.theme) {
            SettingsLogic.THEME_BLACK -> root.setBackgroundColor(Color.BLACK)
            SettingsLogic.THEME_BLUE -> root.setBackgroundColor(
                Color.parseColor("#0A1F44")
            )
            else -> root.setBackgroundResource(R.drawable.bg_home_gradient)
        }
    }

    private fun buildContent() {
        content.removeAllViews()
        findViewById<TextView>(R.id.settingsTitle).text =
            if (isBengali) "সেটিংস" else "Settings"
        when (currentSection) {
            null -> topLevel()
            "list" -> listSection()
            "player" -> playerSection()
            "decoder" -> decoderSection()
            "audio" -> audioSection()
            "subtitle" -> subtitleSection()
            "general" -> generalSection()
            "development" -> developmentSection()
            "language" -> languageSection()
        }
    }

    /** v3.1 top-level icon rows; tapping opens that section's page. */
    private fun topLevel() {
        topRow(
            R.drawable.ic_outline_list, "List", "তালিকা", "list"
        )
        topRow(
            R.drawable.ic_outline_player, "Player", "ভিডিও চালানো", "player"
        )
        topRow(
            R.drawable.ic_outline_decoder, "Decoder",
            "ভিডিও চালানোর ইঞ্জিন", "decoder"
        )
        topRow(R.drawable.ic_outline_audio, "Audio", "শব্দ", "audio")
        topRow(
            R.drawable.ic_outline_subtitle, "Subtitle", "লেখা", "subtitle"
        )
        topRow(
            R.drawable.ic_outline_general, "General", "সাধারণ", "general"
        )
        topRow(
            R.drawable.ic_outline_code, "Development", "ডেভেলপমেন্ট",
            "development"
        )
        topRow(
            R.drawable.ic_outline_language, "App Language",
            "অ্যাপের ভাষা", "language",
            value = if (isBengali) "বাংলা" else "English"
        )
        // v4.1 added tools; same row style, nothing rearranged.
        topRowAction(
            R.drawable.ic_outline_files, "Duplicate files",
            "একই ফাইল দুইবার"
        ) {
            startActivity(
                Intent(this, ToolsActivity::class.java).putExtra(
                    ToolsActivity.EXTRA_MODE, ToolsActivity.MODE_DUPLICATES
                )
            )
        }
        topRowAction(
            R.drawable.ic_outline_storage, "Storage",
            "জায়গা কত বাকি"
        ) {
            startActivity(
                Intent(this, ToolsActivity::class.java).putExtra(
                    ToolsActivity.EXTRA_MODE, ToolsActivity.MODE_STORAGE
                )
            )
        }
        // v4.6 বাচ্চা লক প্লাস; same row style, nothing rearranged.
        topRowAction(
            R.drawable.ic_outline_kids, "Kids Lock Plus",
            "বাচ্চা লক প্লাস"
        ) {
            startActivity(KidsActivity.setupIntent(this))
        }
        // v4.7 নিজের মতো সাজানো: opt-in only, default look unchanged.
        topRowAction(
            R.drawable.ic_outline_theme, "Background photo",
            "পিছনের ছবি"
        ) {
            showBackgroundPhotoDialog()
        }
        topRowAction(
            R.drawable.ic_outline_general, "Accent colour",
            "রঙ বদলাও"
        ) {
            showAccentDialog()
        }
    }

    /** v4.7: pick / remove the home background photo. */
    private fun showBackgroundPhotoDialog() {
        val store = PersonalizeStore(this)
        val labels = if (store.hasBackground) {
            arrayOf("অন্য ছবি বাছো", "ছবি মুছো (আগের মতো হবে)")
        } else {
            arrayOf("গ্যালারি থেকে ছবি বাছো")
        }
        PlainDialogs.show(
            this, "পিছনের ছবি",
            message = "হোম পর্দার পিছনে তোমার ছবি থাকবে, লেখা পড়া যায় " +
                "এমনভাবে ছবির উপর হালকা অন্ধকার থাকবে।",
            items = labels.toList(),
            actions = listOf(PlainDialogs.Action(getString(R.string.cancel))),
            onItem = { which ->
                if (store.hasBackground && which == 1) {
                    store.clearBackground()
                    Toast.makeText(
                        this, "পিছনের ছবি মোছা হয়েছে, আগের মতো হলো",
                        Toast.LENGTH_SHORT
                    ).show()
                    buildContent()
                } else {
                    backgroundLauncher.launch("image/*")
                }
            }
        )
    }

    /** v4.7: accent colour; নীল is the original look. */
    private fun showAccentDialog() {
        val labels = PersonalizeLogic.ACCENT_THEMES.map {
            "${it.bengaliName} (${it.englishName})" +
                if (it.isDefault) " — আগের রঙ" else ""
        }
        pickFrom(
            "রঙ বদলাও", labels,
            PersonalizeLogic.accentIndex(settings.accentKey)
        ) { which ->
            settings.accentKey =
                PersonalizeLogic.ACCENT_THEMES[which].key
            Toast.makeText(
                this,
                "রঙ বদলে ${PersonalizeLogic.ACCENT_THEMES[which].bengaliName} হলো",
                Toast.LENGTH_SHORT
            ).show()
            buildContent()
        }
    }

    /** v4.1: top-level row that opens another screen directly. */
    private fun topRowAction(
        iconRes: Int, title: String, subtitle: String,
        onClick: () -> Unit
    ) {
        val row = rowShell()
        row.addView(ImageView(this).apply {
            setImageResource(iconRes)
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                marginEnd = dp(18)
            }
        })
        rowTexts(row, title, subtitle, null)
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_right)
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
        })
        row.setOnClickListener { onClick() }
    }

    private fun topRow(
        iconRes: Int, title: String, subtitle: String, section: String,
        value: String? = null
    ) {
        val row = rowShell()
        row.addView(ImageView(this).apply {
            setImageResource(iconRes)
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                marginEnd = dp(18)
            }
        })
        rowTexts(row, title, subtitle, value)
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_right)
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
        })
        row.setOnClickListener {
            currentSection = section
            buildContent()
        }
    }

    private fun developmentSection() {
        sectionHeader("Development", "ডেভেলপমেন্ট")
        val info = try {
            packageManager.getPackageInfo(packageName, 0)
        } catch (e: Exception) {
            null
        }
        val versionCode = if (info == null) {
            "?"
        } else if (android.os.Build.VERSION.SDK_INT >=
            android.os.Build.VERSION_CODES.P
        ) {
            info.longVersionCode.toString()
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toString()
        }
        actionRow(
            "Version",
            "NS. Player v" + (info?.versionName ?: "?") +
                " (code " + versionCode + ")"
        ) {
            AlertDialog.Builder(this)
                .setTitle("NS. Player")
                .setMessage(
                    "Version: " + (info?.versionName ?: "?") +
                        "\nVersion code: " + versionCode +
                        "\nPackage: " + packageName
                )
                .setPositiveButton(R.string.ok, null)
                .show()
        }
        actionRow(
            "Reset settings",
            "সব সেটিংস আগের মতো করে দেবে (Privacy আর অ্যাডমিন থাকবে)"
        ) {
            AlertDialog.Builder(this)
                .setTitle("Reset settings")
                .setMessage(
                    "সব সেটিংস মুছে আগের (ডিফল্ট) অবস্থায় ফিরে যাবে। " +
                        "Privacy ফোল্ডারের ফাইল, পাসওয়ার্ড, অ্যাডমিন আর " +
                        "প্লেলিস্ট মুছবে না।"
                )
                .setPositiveButton("Reset") { _, _ ->
                    settings.resetSettings()
                    applyThemeBackground()
                    buildContent()
                    Toast.makeText(
                        this, "সেটিংস রিসেট হয়েছে", Toast.LENGTH_LONG
                    ).show()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun languageSection() {
        sectionHeader("App Language", "অ্যাপের ভাষা")
        choiceRow(
            "বাংলা (Bengali)", "সেটিংসের শিরোনাম বাংলায় দেখাবে",
            if (isBengali) "✓" else ""
        ) {
            settings.appLanguage = "bn"
            buildContent()
        }
        choiceRow(
            "English", "Settings headers in English",
            if (isBengali) "" else "✓"
        ) {
            settings.appLanguage = "en"
            buildContent()
        }
    }

    // ----- Sections -----

    /** v4.0: clear every NEW label / red badge in one go. */
    private fun markAllVideosWatched() {
        Thread {
            val count = try {
                val videos = VideoRepository.queryAllVideos(contentResolver)
                WatchedStore(this).markAllWatched(
                    videos.map { Triple(it.id, it.relativePath, it.title) }
                )
            } catch (e: Exception) {
                -1
            }
            runOnUiThread {
                Toast.makeText(
                    this,
                    if (count >= 0) {
                        "হয়ে গেছে — ${count}টি ভিডিও দেখা হয়েছে ধরা হলো"
                    } else {
                        "করা যায়নি, আবার চেষ্টা করো"
                    },
                    Toast.LENGTH_LONG
                ).show()
            }
        }.start()
    }

    private fun listSection() {
        sectionHeader("List", "তালিকা")
        switchRow(
            "Floating Play button", "নীল Play বোতাম দেখাও",
            settings.showFab
        ) { settings.showFab = it }
        choiceRow(
            "NEW badge", "না-দেখা ভিডিওতে NEW, ফোল্ডারে লাল সংখ্যা",
            "Unseen videos"
        ) {
            android.app.AlertDialog.Builder(this)
                .setTitle("NEW badge")
                .setMessage(
                    "যে ভিডিও এখনো একবারও দেখা হয়নি, তাতে NEW লেখা " +
                        "থাকবে। ফোল্ডারের উপরের লাল সংখ্যা হলো ওই " +
                        "ফোল্ডারে না-দেখা ভিডিওর সংখ্যা। একটা ভিডিও " +
                        "দেখলেই NEW চলে যাবে আর সংখ্যা এক কমে যাবে।"
                )
                .setPositiveButton("ঠিক আছে", null)
                .show()
        }
        choiceRow(
            "সব ভিডিও দেখা হয়েছে ধরো",
            "সব ফোল্ডারের লাল সংখ্যা আর NEW মুছে যাবে",
            ""
        ) {
            PlainDialogs.show(
                this, "সব ভিডিও দেখা হয়েছে ধরো",
                message = "সব ভিডিও দেখা হয়েছে বলে ধরা হবে। সব ফোল্ডারের " +
                    "লাল সংখ্যা আর ভিডিওর NEW লেখা মুছে যাবে। " +
                    "এরপর নতুন ভিডিও এলে আবার NEW আর লাল সংখ্যা আসবে।",
                actions = listOf(
                    PlainDialogs.Action("হ্যাঁ, ধরো", primary = true) {
                        markAllVideosWatched()
                    },
                    PlainDialogs.Action(getString(R.string.cancel))
                )
            )
        }
        choiceRow(
            "Default view", "ভিডিও তালিকা কীভাবে দেখাবে",
            if (settings.gridMode) "Grid" else "List"
        ) {
            pickFrom(
                "Default view", listOf("List", "Grid"),
                if (settings.gridMode) 1 else 0
            ) { which ->
                settings.gridMode = which == 1
                buildContent()
            }
        }
        val hidden = settings.hiddenFolders.sorted()
        choiceRow(
            "Hidden folders", "লুকানো ফোল্ডার (ফোল্ডারে লম্বা চাপ দিলে লুকাবে)",
            if (hidden.isEmpty()) "None" else "${hidden.size} hidden"
        ) {
            if (hidden.isEmpty()) {
                Toast.makeText(
                    this,
                    "কোনো ফোল্ডার লুকানো নেই। হোমে ফোল্ডারে লম্বা চাপ দিলে লুকাবে।",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                PlainDialogs.show(
                    this, "Hidden folders — tap to show again",
                    items = hidden,
                    actions = listOf(
                        PlainDialogs.Action(getString(R.string.cancel))
                    ),
                    onItem = { which ->
                        settings.unhideFolder(hidden[which])
                        Toast.makeText(
                            this, "${hidden[which]} আবার দেখাবে",
                            Toast.LENGTH_SHORT
                        ).show()
                        buildContent()
                    }
                )
            }
        }
    }

    private fun playerSection() {
        sectionHeader("Player", "ভিডিও চালানো")
        val resumeLabels = listOf(
            "Ask (START OVER pill)", "Always resume", "Never resume"
        )
        choiceRow(
            "Resume", "যেখানে থামিয়েছিলে সেখান থেকে চালু",
            resumeLabels[SettingsLogic.RESUME_MODES.indexOf(settings.resumeMode)]
        ) {
            pickFrom(
                "Resume", resumeLabels,
                SettingsLogic.RESUME_MODES.indexOf(settings.resumeMode)
            ) { which ->
                settings.resumeMode = SettingsLogic.RESUME_MODES[which]
                buildContent()
            }
        }
        switchRow(
            "Background Play", "স্ক্রিন বন্ধ করলেও শব্দ চলবে",
            settings.backgroundPlay
        ) { settings.backgroundPlay = it }
        switchRow(
            "Picture-in-Picture", "ছোট জানালায় ভিডিও চলবে",
            settings.pipEnabled
        ) { settings.pipEnabled = it }
        val orientationLabels = listOf("Auto", "Portrait", "Landscape")
        choiceRow(
            "Screen orientation", "স্ক্রিন কোন দিকে ঘুরবে",
            orientationLabels[settings.rotationMode]
        ) {
            pickFrom(
                "Screen orientation", orientationLabels, settings.rotationMode
            ) { which ->
                settings.rotationMode = which
                buildContent()
            }
        }
        val aspectLabels = listOf("Fit to screen", "Crop", "Stretch")
        choiceRow(
            "Default aspect ratio", "ভিডিও স্ক্রিনে কীভাবে বসবে",
            aspectLabels[SettingsLogic.ASPECTS.indexOf(settings.defaultAspect)]
        ) {
            pickFrom(
                "Default aspect ratio", aspectLabels,
                SettingsLogic.ASPECTS.indexOf(settings.defaultAspect)
            ) { which ->
                settings.defaultAspect = SettingsLogic.ASPECTS[which]
                buildContent()
            }
        }
        switchRow(
            "Brightness gesture", "বাঁদিকে টানলে উজ্জ্বলতা বদলাবে",
            settings.gestureBrightness
        ) { settings.gestureBrightness = it }
        switchRow(
            "Volume gesture", "ডানদিকে টানলে শব্দ বদলাবে",
            settings.gestureVolume
        ) { settings.gestureVolume = it }
        switchRow(
            "Seek gesture", "আড়াআড়ি টানলে ভিডিও এগোবে-পিছোবে",
            settings.gestureSeek
        ) { settings.gestureSeek = it }
        switchRow(
            "Double-tap seek", "দুইবার ট্যাপে এগোনো-পিছোনো",
            settings.gestureDoubleTap
        ) { settings.gestureDoubleTap = it }
        choiceRow(
            "Fast seek", "ডাবল ট্যাপে কত সেকেন্ড এগোবে",
            "${settings.fastSeekSeconds} seconds"
        ) {
            pickFrom(
                "Fast seek",
                SettingsLogic.FAST_SEEK_SECONDS.map { "$it seconds" },
                SettingsLogic.FAST_SEEK_SECONDS.indexOf(settings.fastSeekSeconds)
            ) { which ->
                settings.fastSeekSeconds =
                    SettingsLogic.FAST_SEEK_SECONDS[which]
                buildContent()
            }
        }
        switchRow(
            "Kids Lock", "লক করলে খুলতে লম্বা চাপ লাগবে, ছুঁলে ঢেউ দেখাবে",
            settings.kidsLock
        ) { settings.kidsLock = it }
        // v4.6: বাচ্চা লক প্লাস extends Kids Lock — parent picks the
        // allowed videos/folder and a PIN; only those play.
        actionRow(
            "Kids Lock Plus",
            "বাচ্চা লক প্লাস — বাছাই করা ভিডিওই চলবে, PIN দিয়ে বের হওয়া"
        ) {
            startActivity(KidsActivity.setupIntent(this))
        }
        switchRow(
            "Sleep guard",
            "ঘুম পাহারা — ফোন উল্টালে/ঢাকলে ৫ সেকেন্ডে ভিডিও থামবে",
            settings.sleepGuard
        ) { settings.sleepGuard = it }
        switchRow(
            "Sleep guard auto-resume",
            "ঢাকা সরলে নিজে নিজে চলবে (বন্ধ থাকলে আগে জিজ্ঞেস করবে)",
            settings.sleepGuardAutoResume
        ) { settings.sleepGuardAutoResume = it }
    }

    private fun decoderSection() {
        sectionHeader("Decoder", "ভিডিও চালানোর ইঞ্জিন")
        val labels = listOf(
            "HW (hardware)", "HW+ (hardware plus)", "SW (software)"
        )
        choiceRow(
            "Default decoder", "পরের বার ভিডিও খুললে কাজ করবে",
            labels[SettingsLogic.DECODERS.indexOf(settings.decoder)]
        ) {
            pickFrom(
                "Default decoder", labels,
                SettingsLogic.DECODERS.indexOf(settings.decoder)
            ) { which ->
                settings.decoder = SettingsLogic.DECODERS[which]
                buildContent()
            }
        }
    }

    private fun audioSection() {
        sectionHeader("Audio", "শব্দ")
        switchRow(
            "Volume Boost", "শব্দ ২০০% পর্যন্ত বাড়ানো যাবে",
            settings.volumeBoostOn
        ) { settings.volumeBoostOn = it }
        boostRow()
        choiceRow(
            "Preferred audio language", "কোন ভাষার শব্দ আগে আসবে",
            SettingsLogic.languageLabel(settings.preferredAudioLang)
        ) {
            pickLanguage(settings.preferredAudioLang) { code ->
                settings.preferredAudioLang = code
                buildContent()
            }
        }
        switchRow(
            "Fade on seeking", "এগোনো-পিছোনোর সময় শব্দ ধীরে কমে-বাড়ে",
            settings.fadeOnSeek
        ) { settings.fadeOnSeek = it }
    }

    private fun subtitleSection() {
        sectionHeader("Subtitle", "লেখা")
        switchRow(
            "Subtitles on by default", "ভিডিও খুললেই লেখা দেখাবে",
            settings.subtitleEnabled
        ) { settings.subtitleEnabled = it }
        val sizeLabels = listOf("Small", "Medium", "Large", "Extra large")
        val sizes = listOf(14f, 18f, 22f, 26f)
        choiceRow(
            "Text size", "লেখার আকার",
            sizeLabels[sizes.indexOf(settings.subtitleSizeSp).coerceAtLeast(0)]
        ) {
            pickFrom(
                "Text size", sizeLabels,
                sizes.indexOf(settings.subtitleSizeSp).coerceAtLeast(0)
            ) { which ->
                settings.subtitleSizeSp = sizes[which]
                buildContent()
            }
        }
        val colorLabels = listOf("White", "Yellow", "Cyan", "Green")
        val colors = listOf(Color.WHITE, Color.YELLOW, Color.CYAN, Color.GREEN)
        choiceRow(
            "Text colour", "লেখার রং",
            colorLabels[colors.indexOf(settings.subtitleColor).coerceAtLeast(0)]
        ) {
            pickFrom(
                "Text colour", colorLabels,
                colors.indexOf(settings.subtitleColor).coerceAtLeast(0)
            ) { which ->
                settings.subtitleColor = colors[which]
                buildContent()
            }
        }
        switchRow(
            "Text background", "লেখার পেছনে কালো ছায়া",
            settings.subtitlePanel
        ) { settings.subtitlePanel = it }
        choiceRow(
            "Preferred subtitle language", "কোন ভাষার লেখা আগে আসবে",
            SettingsLogic.languageLabel(settings.preferredSubLang)
        ) {
            pickLanguage(settings.preferredSubLang) { code ->
                settings.preferredSubLang = code
                buildContent()
            }
        }
    }

    private fun generalSection() {
        sectionHeader("General", "সাধারণ")
        val themeLabels = listOf("Dark navy", "Black", "Blue")
        choiceRow(
            "Theme", "অ্যাপের রং",
            themeLabels[SettingsLogic.THEMES.indexOf(settings.theme)]
        ) {
            pickFrom(
                "Theme", themeLabels,
                SettingsLogic.THEMES.indexOf(settings.theme)
            ) { which ->
                settings.theme = SettingsLogic.THEMES[which]
                applyThemeBackground()
                buildContent()
            }
        }
        switchRow(
            "Quit button", "হোম মেনুতে অ্যাপ বন্ধ করার বোতাম",
            settings.quitButton
        ) { settings.quitButton = it }
        actionRow("Export settings", "সেটিংস ফাইলে সেভ করে রাখো") {
            exportLauncher.launch("ns-player-settings.json")
        }
        actionRow("Import settings", "সেভ করা সেটিংস ফাইল থেকে নাও") {
            importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }
        // v3.2 Private Folder PIN: state only here; setting/changing/
        // removing happens in the vault after unlocking (PIN or password),
        // so nobody can change the PIN from Settings alone.
        val vaultAccount = VaultAccountStore(this)
        actionRow(
            "Private Folder PIN",
            when {
                !vaultAccount.hasAccount ->
                    "আগে Privacy অ্যাকাউন্ট খুলো, তারপর PIN সেট করা যাবে"
                vaultAccount.hasPin ->
                    "PIN সেট করা আছে — বদলাতে বা মুছতে চাপ দাও"
                else ->
                    "PIN সেট করা নেই — ৪ সংখ্যার PIN সেট করতে চাপ দাও"
            }
        ) {
            startActivity(
                Intent(this, VaultActivity::class.java)
                    .putExtra(VaultActivity.EXTRA_MANAGE_PIN, true)
            )
        }
        actionRow("Admin Panel", "তোমার ফোনগুলোর অ্যাডমিন প্যানেল") {
            startActivity(Intent(this, AdminActivity::class.java))
        }
        val versionName = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) {
            null
        }
        actionRow(
            getString(R.string.about),
            "NS. Player v" + (versionName ?: "2.9")
        ) {
            AlertDialog.Builder(this)
                .setTitle(R.string.about)
                .setMessage(
                    "NS. Player v" + (versionName ?: "2.9") +
                        "\nA free Android video gallery and player app."
                )
                .setPositiveButton(R.string.ok, null)
                .show()
        }
    }

    // ----- Row builders (own design, section structure) -----

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun sectionHeader(title: String, subtitle: String) {
        val header = TextView(this).apply {
            text = if (isBengali) subtitle else title
            setTextColor(PersonalizeUi.lightColor(this@SettingsActivity))
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(20), dp(26), dp(20), dp(6))
        }
        content.addView(header)
    }

    private fun rowShell(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(16), dp(12))
            isClickable = true
            isFocusable = true
            val ripple = android.util.TypedValue()
            theme.resolveAttribute(
                android.R.attr.selectableItemBackground, ripple, true
            )
            setBackgroundResource(ripple.resourceId)
        }
        content.addView(row)
        return row
    }

    private fun rowTexts(
        row: LinearLayout, title: String, subtitle: String, value: String?
    ) {
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        // App Language: Bengali puts the Bengali line first.
        texts.addView(TextView(this).apply {
            text = if (isBengali) subtitle else title
            setTextColor(Color.parseColor("#F5F8FB"))
            textSize = 16f
        })
        texts.addView(TextView(this).apply {
            text = if (isBengali) title else subtitle
            setTextColor(Color.parseColor("#93A1B0"))
            textSize = 13f
        })
        row.addView(texts)
        if (value != null) {
            row.addView(TextView(this).apply {
                text = value
                setTextColor(PersonalizeUi.lightColor(this@SettingsActivity))
                textSize = 14f
                gravity = Gravity.END
            })
        }
    }

    private fun switchRow(
        title: String, subtitle: String, checked: Boolean,
        onChange: (Boolean) -> Unit
    ) {
        val row = rowShell()
        rowTexts(row, title, subtitle, null)
        val toggle = Switch(this).apply {
            // v4.7: switch follows the accent (default blue as before).
            val accent = settings.accent
            if (!accent.isDefault) {
                val tint = android.content.res.ColorStateList.valueOf(
                    Color.parseColor(accent.accentHex)
                )
                thumbTintList = tint
                trackTintList = tint
            }
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
        }
        row.addView(toggle)
        row.setOnClickListener { toggle.isChecked = !toggle.isChecked }
    }

    private fun choiceRow(
        title: String, subtitle: String, value: String, onClick: () -> Unit
    ) {
        val row = rowShell()
        rowTexts(row, title, subtitle, value)
        row.setOnClickListener { onClick() }
    }

    private fun actionRow(title: String, subtitle: String, onClick: () -> Unit) {
        val row = rowShell()
        rowTexts(row, title, subtitle, null)
        row.setOnClickListener { onClick() }
    }

    private fun boostRow() {
        val row = rowShell()
        row.isClickable = false
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        val valueText = TextView(this).apply {
            text = "Boost level: ${settings.volumeBoostPercent}%"
            setTextColor(Color.parseColor("#F5F8FB"))
            textSize = 16f
        }
        texts.addView(valueText)
        texts.addView(TextView(this).apply {
            text = "শব্দ কতটা বাড়বে (১০০% = স্বাভাবিক)"
            setTextColor(Color.parseColor("#93A1B0"))
            textSize = 13f
        })
        val seek = SeekBar(this).apply {
            val accent = settings.accent
            if (!accent.isDefault) {
                progressTintList =
                    android.content.res.ColorStateList.valueOf(
                        Color.parseColor(accent.accentHex)
                    )
                thumbTintList = progressTintList
            }
            max = 100
            progress = settings.volumeBoostPercent - 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(
                    bar: SeekBar?, progress: Int, fromUser: Boolean
                ) {
                    settings.volumeBoostPercent = 100 + progress
                    valueText.text =
                        "Boost level: ${settings.volumeBoostPercent}%"
                }

                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        texts.addView(seek)
        row.addView(texts)
    }

    private fun pickFrom(
        title: String, labels: List<String>, current: Int,
        onPick: (Int) -> Unit
    ) {
        PlainDialogs.show(
            this, title,
            items = labels,
            checkedIndex = current.coerceIn(0, labels.size - 1),
            actions = listOf(PlainDialogs.Action(getString(R.string.cancel))),
            onItem = { which -> onPick(which) }
        )
    }

    private fun pickLanguage(current: String, onPick: (String) -> Unit) {
        val labels = SettingsLogic.LANGUAGES.map { it.second }
        val index = SettingsLogic.LANGUAGES.indexOfFirst { it.first == current }
        pickFrom("Language", labels, index.coerceAtLeast(0)) { which ->
            onPick(SettingsLogic.LANGUAGES[which].first)
        }
    }
}
