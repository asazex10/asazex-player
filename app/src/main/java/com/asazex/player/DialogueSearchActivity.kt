package com.asazex.player

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Spannable
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.asazex.player.data.AppSettings
import com.asazex.player.data.DialogueIndex
import com.asazex.player.util.DialogueLogic
import com.asazex.player.util.SettingsLogic
import com.asazex.player.util.ThumbnailLoader
import java.util.concurrent.Executors

/**
 * v4.8 ভিডিওর ভেতরে কথা খোঁজা, in the existing design (same
 * gradient, title, rows and blue buttons as Tools/Clip/GIF —
 * nothing rearranged). Dialogue comes from sidecar .srt/.vtt
 * files and embedded text subtitle tracks; videos without
 * subtitle text are found by title only. No AI transcription,
 * and Privacy videos are never indexed — the screen says both.
 * Tapping a result opens the player at that exact time.
 */
class DialogueSearchActivity : AppCompatActivity() {

    private lateinit var queryBox: EditText
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var results: LinearLayout

    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var cancelled = false
    @Volatile private var indexing = false
    private var index: List<DialogueLogic.IndexedVideo> = emptyList()

    private val permissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { loadIndex(force = false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_dialogue)
        // v4.7 accent colour for primary buttons (default = unchanged).
        com.asazex.player.ui.PersonalizeUi.tintAccentButtons(
            findViewById(android.R.id.content), this
        )
        queryBox = findViewById(R.id.dialogueQuery)
        progress = findViewById(R.id.dialogueProgress)
        status = findViewById(R.id.dialogueStatus)
        results = findViewById(R.id.dialogueResults)
        findViewById<View>(R.id.dialogueBack)
            .setOnClickListener { finish() }
        findViewById<View>(R.id.dialogueSearchButton)
            .setOnClickListener { runSearch() }
        findViewById<View>(R.id.dialogueReindexButton)
            .setOnClickListener { loadIndex(force = true) }
        queryBox.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                runSearch()
                true
            } else {
                false
            }
        }
        applyThemeBackground()
        val permission = if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (ContextCompat.checkSelfPermission(this, permission) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            loadIndex(force = false)
        } else {
            status.text = "ভিডিও পড়ার অনুমতি দিলে কথা খোঁজা যাবে।"
            permissionLauncher.launch(permission)
        }
    }

    override fun onDestroy() {
        cancelled = true
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun applyThemeBackground() {
        val root = findViewById<View>(R.id.dialogueRoot)
        when (AppSettings(this).theme) {
            SettingsLogic.THEME_BLACK -> root.setBackgroundColor(Color.BLACK)
            SettingsLogic.THEME_BLUE -> root.setBackgroundColor(
                Color.parseColor("#0A1F44")
            )
            else -> root.setBackgroundResource(R.drawable.bg_home_gradient)
        }
    }

    /** Cached index when fresh; otherwise a background scan. */
    private fun loadIndex(force: Boolean) {
        if (indexing) return
        indexing = true
        progress.visibility = View.VISIBLE
        progress.progress = 0
        status.text = "সূচি তৈরি হচ্ছে…"
        executor.execute {
            val cached = if (force) null else DialogueIndex.loadCached(this)
            val built = cached ?: DialogueIndex.build(
                context = this,
                onProgress = { done, total ->
                    runOnUiThread {
                        if (!isFinishing && total > 0) {
                            progress.progress = done * 100 / total
                            status.text =
                                "সূচি তৈরি হচ্ছে… $done / $total ভিডিও"
                        }
                    }
                },
                isCancelled = { cancelled }
            )
            runOnUiThread {
                indexing = false
                progress.visibility = View.GONE
                if (isFinishing) return@runOnUiThread
                if (built == null) {
                    status.text = "সূচি তৈরি বন্ধ হয়েছে। আবার চেষ্টা করো।"
                    return@runOnUiThread
                }
                index = built
                val stats = DialogueIndex.statsOf(built)
                status.text = "মোট ${stats.videos} ভিডিও, " +
                    "${stats.withDialogue}টিতে সাবটাইটেলের কথা পাওয়া গেছে " +
                    "(${stats.lines} লাইন)। কথা লিখে খোঁজো।"
                if (queryBox.text.isNotBlank()) runSearch()
            }
        }
    }

    private fun runSearch() {
        val query = queryBox.text.toString().trim()
        results.removeAllViews()
        if (query.isEmpty()) {
            Toast.makeText(this, "আগে কথা লিখো", Toast.LENGTH_SHORT).show()
            return
        }
        if (indexing) {
            Toast.makeText(
                this, "সূচি তৈরি শেষ হলে খোঁজা যাবে", Toast.LENGTH_SHORT
            ).show()
            return
        }
        val hits = DialogueLogic.search(index, query)
        if (hits.isEmpty()) {
            status.text = "\"$query\" পাওয়া যায়নি। সাবটাইটেল থাকা " +
                "ভিডিওতেই কথা মিলবে; নাহলে শুধু নামে খুঁজবে।"
            return
        }
        status.text = "${hits.size} জায়গায় পাওয়া গেছে। " +
            "চাপ দিলে ওই সময় থেকে ভিডিও চলবে।"
        for (hit in hits) results.addView(resultRow(hit))
    }

    /** Existing list-row style: thumbnail, title, time, line. */
    private fun resultRow(hit: DialogueLogic.Hit): View {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
            isClickable = true
            isFocusable = true
            setOnClickListener { openHit(hit) }
        }
        val thumb = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(84), dp(52))
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.parseColor("#1B2735"))
        }
        ThumbnailLoader.loadAny(
            contentResolver, Uri.parse(hit.video.uri),
            "v${hit.video.id}", hit.video.id, thumb
        )
        row.addView(thumb)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = dp(12) }
        }
        texts.addView(TextView(this).apply {
            text = hit.video.title
            setTextColor(Color.parseColor("#F5F8FB"))
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        texts.addView(TextView(this).apply {
            text = if (hit.isTitle) {
                DialogueLogic.sourceLabel(DialogueLogic.Source.TITLE)
            } else {
                "${DialogueLogic.timeText(hit.startMs)}  •  " +
                    DialogueLogic.sourceLabel(hit.video.source)
            }
            setTextColor(Color.parseColor("#55A7FF"))
            textSize = 13f
        })
        if (!hit.isTitle) {
            texts.addView(TextView(this).apply {
                text = highlighted(hit)
                setTextColor(Color.parseColor("#F5F8FB"))
                textSize = 14f
            })
        }
        row.addView(texts)
        return row
    }

    /** Matched words highlighted in the existing accent colour. */
    private fun highlighted(hit: DialogueLogic.Hit): CharSequence {
        val span = SpannableString(hit.line)
        val start = hit.matchStart.coerceIn(0, hit.line.length)
        val end = hit.matchEnd.coerceIn(start, hit.line.length)
        if (end > start) {
            span.setSpan(
                BackgroundColorSpan(Color.parseColor("#2B8FFF")),
                start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            span.setSpan(
                ForegroundColorSpan(Color.WHITE),
                start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        return span
    }

    private fun openHit(hit: DialogueLogic.Hit) {
        val intent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(
                PlayerActivity.EXTRA_VIDEO_IDS,
                longArrayOf(hit.video.id)
            )
            putExtra(
                PlayerActivity.EXTRA_URIS,
                arrayOf(hit.video.uri)
            )
            putExtra(
                PlayerActivity.EXTRA_TITLES,
                arrayOf(hit.video.title)
            )
            putExtra(
                PlayerActivity.EXTRA_PATHS,
                arrayOf(hit.video.relativePath)
            )
            putExtra(PlayerActivity.EXTRA_INDEX, 0)
            putExtra(
                PlayerActivity.EXTRA_MEDIA_TYPE,
                PlayerActivity.MEDIA_VIDEO
            )
            putExtra(
                PlayerActivity.EXTRA_START_MS,
                DialogueLogic.seekTargetMs(
                    hit.startMs, hit.video.durationMs
                )
            )
        }
        startActivity(intent)
    }
}
