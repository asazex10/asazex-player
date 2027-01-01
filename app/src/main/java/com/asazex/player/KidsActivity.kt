package com.asazex.player

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import com.asazex.player.ui.PlainDialogs
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.asazex.player.data.KidsStore
import com.asazex.player.data.VideoRepository
import com.asazex.player.model.VideoItem
import com.asazex.player.util.KidsSleepLogic
import com.asazex.player.util.PinLogic
import com.asazex.player.util.ThumbnailLoader
import java.util.concurrent.Executors

/**
 * v4.6 বাচ্চা লক প্লাস, reached from Settings (under the existing
 * Kids Lock switch, plus a top-level row in the same style).
 * Design unchanged: same shell, same video rows, same blue buttons.
 *
 * Setup mode (parent): set a separate 4-digit parent PIN, tick the
 * videos and/or whole folders a child may watch, then start.
 * Locked mode (child): only the allowed videos are listed; tapping
 * one plays it inside the allowed list only. Back is blocked,
 * system bars are hidden and Android screen-pinning (lock task)
 * is requested when the phone allows it. Exit: long-press the
 * top-end corner, then the parent PIN.
 *
 * Honest limit: without device-owner control an app cannot fully
 * block the Home button; screen pinning helps where available and
 * the setup screen says so plainly.
 */
class KidsActivity : AppCompatActivity() {

    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var store: KidsStore
    private var lockedMode = false
    private var allVideos: List<VideoItem> = emptyList()
    private var wrongPinTries = 0
    private var pinWaitUntilMs = 0L

    private lateinit var setupBox: LinearLayout
    private lateinit var listLabel: TextView
    private lateinit var emptyText: TextView
    private lateinit var list: RecyclerView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_kids)
        // v4.7 accent colour for primary buttons (default = unchanged).
        com.asazex.player.ui.PersonalizeUi.tintAccentButtons(
            findViewById(android.R.id.content), this
        )
        store = KidsStore(this)
        lockedMode = intent.getBooleanExtra(EXTRA_LOCKED, false)

        setupBox = findViewById(R.id.kidsSetupBox)
        listLabel = findViewById(R.id.kidsListLabel)
        emptyText = findViewById(R.id.kidsEmpty)
        list = findViewById(R.id.kidsList)
        list.layoutManager = LinearLayoutManager(this)

        val title = findViewById<TextView>(R.id.kidsTitle)
        val note = findViewById<TextView>(R.id.kidsNote)
        val back = findViewById<ImageButton>(R.id.kidsBack)

        if (lockedMode) {
            title.text = "বাচ্চাদের ভিডিও"
            note.text = "যে ভিডিও দেখতে চাও, সেটায় চাপ দাও।"
            back.visibility = View.GONE
            setupBox.visibility = View.GONE
            listLabel.text = "তোমার ভিডিও"
            val corner = findViewById<View>(R.id.kidsExitCorner)
            corner.visibility = View.VISIBLE
            corner.setOnLongClickListener {
                showExitPinDialog()
                true
            }
            // Back never leaves kids mode; only corner + PIN does.
            onBackPressedDispatcher.addCallback(
                this, object : OnBackPressedCallback(true) {
                    override fun handleOnBackPressed() {
                        Toast.makeText(
                            this@KidsActivity,
                            "বড়দের PIN ছাড়া বের হওয়া যাবে না",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            )
            hideSystemBars()
            tryStartLockTask()
        } else {
            title.text = "বাচ্চা লক প্লাস"
            note.text = "বাচ্চা শুধু বাছাই করা ভিডিওগুলোই দেখতে পাবে। " +
                "বের হতে উপরের ডান কোণে লম্বা চাপ দিয়ে বড়দের PIN লাগবে। " +
                "সত্যি কথা: ফোনের Home বোতাম অ্যাপ পুরোপুরি আটকাতে পারে না; " +
                "ফোনে স্ক্রিন পিন করার ব্যবস্থা থাকলে সেটা চালু করার চেষ্টা করা হবে।"
            back.setOnClickListener { finish() }
            listLabel.text = "ভিডিও বেছে নাও (চাপ দিলে টিক পড়বে)"
            buildSetupBox()
        }

        emptyText.visibility = View.VISIBLE
        emptyText.text = "ভিডিও খুঁজছি…"
        loadVideos()
    }

    override fun onResume() {
        super.onResume()
        if (lockedMode) hideSystemBars()
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    // ----- Setup mode -----

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun blueButton(text: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setBackgroundResource(R.drawable.bg_button_blue)
            isClickable = true
            isFocusable = true
            setPadding(dp(22), dp(10), dp(22), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
            setOnClickListener { onClick() }
        }

    private fun sectionLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(Color.parseColor("#55A7FF"))
        textSize = 15f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setPadding(0, dp(14), 0, dp(4))
    }

    private fun buildSetupBox() {
        setupBox.removeAllViews()
        setupBox.addView(sectionLabel("বড়দের PIN"))
        val pinState = TextView(this).apply {
            text = if (store.hasPin) {
                "PIN বসানো আছে। বদলাতে চাইলে নিচের বোতামে চাপ দাও।"
            } else {
                "এখনো PIN বসানো হয়নি। আগে ৪ সংখ্যার PIN বসাও।"
            }
            setTextColor(Color.parseColor("#F5F8FB"))
            textSize = 14f
        }
        setupBox.addView(pinState)
        setupBox.addView(
            blueButton(if (store.hasPin) "PIN বদলাও" else "PIN বসাও") {
                showSetPinDialog()
            }
        )

        setupBox.addView(sectionLabel("পুরো ফোল্ডার অনুমতি দাও"))
        val folderBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            id = R.id.kidsFolderBox
        }
        setupBox.addView(folderBox)
        buildFolderRows(folderBox)

        setupBox.addView(
            blueButton("বাচ্চা লক চালু করো") { startKidsMode() }
        )
    }

    private fun buildFolderRows(folderBox: LinearLayout) {
        folderBox.removeAllViews()
        val folders = KidsSleepLogic.foldersByCount(
            allVideos.map { it.bucketName }
        )
        if (folders.isEmpty()) {
            folderBox.addView(TextView(this).apply {
                text = "ভিডিও পাওয়া গেলে ফোল্ডারের নাম এখানে আসবে।"
                setTextColor(Color.parseColor("#93A1B0"))
                textSize = 13f
            })
            return
        }
        for ((name, count) in folders) {
            val allowed = store.allowedFolders.any {
                it.equals(name, ignoreCase = true)
            }
            val row = TextView(this).apply {
                text = (if (allowed) "☑ " else "☐ ") +
                    name + "  (" + count + "টি ভিডিও)"
                setTextColor(
                    Color.parseColor(if (allowed) "#55A7FF" else "#F5F8FB")
                )
                textSize = 15f
                setPadding(0, dp(8), 0, dp(8))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    store.allowedFolders =
                        KidsSleepLogic.toggleFolder(store.allowedFolders, name)
                    buildFolderRows(folderBox)
                    refreshList()
                }
            }
            folderBox.addView(row)
        }
    }

    private fun showSetPinDialog() {
        val pinInput = EditText(this).apply {
            hint = "নতুন ৪ সংখ্যার PIN"
            inputType = InputType.TYPE_CLASS_NUMBER or
                InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(
                android.text.InputFilter.LengthFilter(PinLogic.PIN_LENGTH)
            )
        }
        val confirmInput = EditText(this).apply {
            hint = "আবার একই PIN"
            inputType = InputType.TYPE_CLASS_NUMBER or
                InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(
                android.text.InputFilter.LengthFilter(PinLogic.PIN_LENGTH)
            )
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(pinInput)
            addView(confirmInput)
        }
        PlainDialogs.show(
            this, "বড়দের PIN বসাও",
            message = "এই PIN দিয়ে বাচ্চা লক থেকে বের হওয়া যাবে। " +
                "Privacy-র PIN থেকে আলাদা রাখা ভালো।",
            content = box,
            actions = listOf(
                PlainDialogs.Action("বসাও", primary = true) {
                val pin = PinLogic.sanitizeInput(pinInput.text.toString())
                val confirm =
                    PinLogic.sanitizeInput(confirmInput.text.toString())
                when (PinLogic.validateNewPin(pin, confirm)) {
                    PinLogic.PinError.NONE -> {
                        if (store.setPin(pin)) {
                            Toast.makeText(
                                this, "PIN বসানো হয়েছে", Toast.LENGTH_SHORT
                            ).show()
                            buildSetupBox()
                        }
                    }
                    PinLogic.PinError.MISMATCH -> Toast.makeText(
                        this, "দুইবার একই PIN দাও", Toast.LENGTH_LONG
                    ).show()
                    else -> Toast.makeText(
                        this, "PIN হবে ঠিক ৪টা সংখ্যা", Toast.LENGTH_LONG
                    ).show()
                }
                },
                PlainDialogs.Action("বাতিল")
            )
        )
    }

    private fun allowedVideos(): List<VideoItem> = allVideos.filter {
        KidsSleepLogic.isAllowed(
            it.id, it.bucketName, store.allowedIds, store.allowedFolders
        )
    }

    private fun startKidsMode() {
        val error = KidsSleepLogic.canStartKidsMode(
            store.hasPin, allowedVideos().size
        )
        if (error != KidsSleepLogic.KidsStartError.NONE) {
            Toast.makeText(
                this, KidsSleepLogic.kidsStartMessage(error),
                Toast.LENGTH_LONG
            ).show()
            return
        }
        startActivity(
            Intent(this, KidsActivity::class.java)
                .putExtra(EXTRA_LOCKED, true)
        )
        finish()
    }

    // ----- Locked mode -----

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, list)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    /** Screen pinning where the phone allows it; never crash. */
    private fun tryStartLockTask() {
        try {
            val am = getSystemService(Context.ACTIVITY_SERVICE)
                as ActivityManager
            if (am.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_NONE) {
                startLockTask()
            }
        } catch (e: Exception) {
            // Pinning refused: immersive + back-block still apply.
        }
    }

    private fun showExitPinDialog() {
        val now = System.currentTimeMillis()
        if (now < pinWaitUntilMs) {
            val leftSec = ((pinWaitUntilMs - now) / 1000L) + 1
            Toast.makeText(
                this,
                "অনেকবার ভুল PIN হয়েছে। " + leftSec + " সেকেন্ড পরে আবার চেষ্টা করো।",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val pinInput = EditText(this).apply {
            hint = "বড়দের PIN"
            inputType = InputType.TYPE_CLASS_NUMBER or
                InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(
                android.text.InputFilter.LengthFilter(PinLogic.PIN_LENGTH)
            )
            gravity = Gravity.CENTER
        }
        PlainDialogs.show(
            this, "বাচ্চা লক থেকে বের হও",
            content = pinInput,
            actions = listOf(
                PlainDialogs.Action("বের হও", primary = true) {
                val pin = PinLogic.sanitizeInput(pinInput.text.toString())
                if (store.verifyPin(pin)) {
                    wrongPinTries = 0
                    try {
                        stopLockTask()
                    } catch (e: Exception) {
                        // Was not pinned; nothing to stop.
                    }
                    finish()
                } else {
                    wrongPinTries++
                    val wait = KidsSleepLogic.pinWaitMs(wrongPinTries)
                    if (wait > 0) {
                        pinWaitUntilMs = System.currentTimeMillis() + wait
                        wrongPinTries = 0
                    }
                    Toast.makeText(
                        this, "PIN ভুল হয়েছে", Toast.LENGTH_LONG
                    ).show()
                }
                },
                PlainDialogs.Action("বাতিল")
            )
        )
    }

    private fun playAllowed(videos: List<VideoItem>, index: Int) {
        // Only the allowed list goes to the player, so next/previous
        // can never reach a video the parent did not allow.
        val intent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(
                PlayerActivity.EXTRA_VIDEO_IDS,
                videos.map { it.id }.toLongArray()
            )
            putExtra(
                PlayerActivity.EXTRA_URIS,
                videos.map { it.uri.toString() }.toTypedArray()
            )
            putExtra(
                PlayerActivity.EXTRA_TITLES,
                videos.map { it.title }.toTypedArray()
            )
            putExtra(
                PlayerActivity.EXTRA_PATHS,
                videos.map { it.relativePath }.toTypedArray()
            )
            putExtra(PlayerActivity.EXTRA_INDEX, index)
            putExtra(PlayerActivity.EXTRA_MEDIA_TYPE, PlayerActivity.MEDIA_VIDEO)
            putExtra(PlayerActivity.EXTRA_KIDS_MODE, true)
        }
        startActivity(intent)
    }

    // ----- Video list (existing row design) -----

    private fun loadVideos() {
        executor.execute {
            val videos = try {
                VideoRepository.queryAllVideos(
                    contentResolver,
                    VideoRepository.mediaGeneration(this)
                )
            } catch (e: Exception) {
                emptyList()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                allVideos = videos
                if (!lockedMode) {
                    findViewById<LinearLayout>(R.id.kidsFolderBox)
                        ?.let { buildFolderRows(it) }
                }
                refreshList()
            }
        }
    }

    private fun refreshList() {
        val shown = if (lockedMode) allowedVideos() else allVideos
        if (shown.isEmpty()) {
            list.adapter = null
            emptyText.visibility = View.VISIBLE
            emptyText.text = if (lockedMode) {
                "এখানে কোনো ভিডিও নেই। বড়দের বলো ভিডিও বেছে দিতে।"
            } else {
                "ফোনে ভিডিও পাওয়া যায়নি।"
            }
        } else {
            emptyText.visibility = View.GONE
            list.adapter = KidsAdapter(shown)
        }
    }

    private inner class KidsAdapter(
        private val videos: List<VideoItem>
    ) : RecyclerView.Adapter<KidsAdapter.Holder>() {

        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val thumbnail: ImageView = view.findViewById(R.id.thumbnail)
            val duration: TextView = view.findViewById(R.id.duration)
            val title: TextView = view.findViewById(R.id.title)
            val subtitle: TextView = view.findViewById(R.id.subtitle)
            val check: android.widget.CheckBox =
                view.findViewById(R.id.selectCheck)
        }

        override fun onCreateViewHolder(
            parent: ViewGroup, viewType: Int
        ): Holder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_video_list, parent, false)
            view.findViewById<View>(R.id.menuButton).visibility = View.GONE
            view.findViewById<View>(R.id.newLabel).visibility = View.GONE
            view.findViewById<View>(R.id.srtBadge).visibility = View.GONE
            view.findViewById<View>(R.id.resumeProgress).visibility = View.GONE
            return Holder(view)
        }

        override fun getItemCount(): Int = videos.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val video = videos[position]
            holder.title.text = video.title
            holder.duration.text = video.durationText
            holder.subtitle.visibility = View.VISIBLE
            holder.subtitle.text =
                if (video.bucketName.isNotBlank()) {
                    video.bucketName + "  •  " + video.subtitleText
                } else {
                    video.subtitleText
                }
            ThumbnailLoader.load(contentResolver, video, holder.thumbnail)
            if (lockedMode) {
                holder.check.visibility = View.GONE
                holder.itemView.setOnClickListener {
                    playAllowed(videos, holder.bindingAdapterPosition)
                }
            } else {
                // Setup: the existing selection check shows the tick.
                holder.check.visibility = View.VISIBLE
                holder.check.isChecked = KidsSleepLogic.isAllowed(
                    video.id, video.bucketName,
                    store.allowedIds, store.allowedFolders
                )
                holder.itemView.setOnClickListener {
                    store.allowedIds =
                        KidsSleepLogic.toggleId(store.allowedIds, video.id)
                    notifyItemChanged(holder.bindingAdapterPosition)
                }
            }
        }

        override fun onViewRecycled(holder: Holder) {
            ThumbnailLoader.cancel(holder.thumbnail)
            super.onViewRecycled(holder)
        }
    }

    companion object {
        const val EXTRA_LOCKED = "extra_kids_locked"

        fun setupIntent(context: Context): Intent =
            Intent(context, KidsActivity::class.java)
    }
}
