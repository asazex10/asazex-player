package com.asazex.player.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.asazex.player.R
import com.asazex.player.data.AppSettings

/**
 * View / Sort dialog (own design, structure like the reference):
 * View Mode | Layout side by side, Sort fields 5x2, Oldest/Newest
 * segmented control, expandable Fields and Advanced rows with
 * chevrons, Cancel / Done. Nothing applies until Done.
 *
 * v3.2 screenshot match: slate-blue panel, white bold headers,
 * selected icon+label blue with no box, unselected white, divider
 * lines, selected segment blue outline+text.
 */
object ViewSortDialog {

    data class State(
        var viewMode: String,
        var gridMode: Boolean,
        var sortField: String,
        var ascending: Boolean,
        var showDuration: Boolean,
        var showNewLabel: Boolean,
        var showVideoInfo: Boolean,
        var showSrtBadge: Boolean,
        var showResumeBar: Boolean
    )

    private val BLUE = Color.parseColor("#2B8FFF")
    private val WHITE = Color.parseColor("#F5F8FB")
    private val GREY = Color.parseColor("#A7B4C2")
    private val PANEL = Color.parseColor("#2E4258")
    private val DIVIDER = Color.parseColor("#43586E")
    private val SEGMENT_BORDER = Color.parseColor("#4A6076")

    fun show(context: Context, initial: State, onDone: (State) -> Unit) {
        val state = initial.copy()
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(PANEL)
                cornerRadius = dp(6).toFloat()
            }
            setPadding(dp(24), dp(22), dp(24), dp(12))
        }
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(content)
        root.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )

        // Selectable icon+label cells, refreshed together on any tap.
        val refreshers = mutableListOf<() -> Unit>()
        fun refreshAll() = refreshers.forEach { it() }

        fun header(text: String, parent: LinearLayout): TextView {
            val view = TextView(context).apply {
                this.text = text
                setTextColor(WHITE)
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, 0, 0, dp(6))
            }
            parent.addView(view)
            return view
        }

        fun divider(topMargin: Int = 14, bottomMargin: Int = 0) {
            content.addView(View(context).apply {
                setBackgroundColor(DIVIDER)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(1)
                ).apply {
                    this.topMargin = dp(topMargin)
                    this.bottomMargin = dp(bottomMargin)
                }
            })
        }

        /** One selectable icon+label cell (blue when selected, no box). */
        fun cell(
            iconRes: Int,
            label: String,
            value: String,
            selected: () -> String,
            onPick: (String) -> Unit
        ): LinearLayout {
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(1), dp(10), dp(1), dp(8))
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            }
            val icon = ImageView(context).apply {
                setImageResource(iconRes)
                layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
            }
            val text = TextView(context).apply {
                this.text = label
                textSize = 11.5f
                gravity = Gravity.CENTER
                maxLines = 2
                setPadding(0, dp(6), 0, 0)
            }
            cell.addView(icon)
            cell.addView(text)
            cell.setOnClickListener {
                onPick(value)
                refreshAll()
            }
            refreshers.add {
                val tint = if (selected() == value) BLUE else WHITE
                icon.setColorFilter(tint)
                text.setTextColor(tint)
            }
            return cell
        }

        /** Cells laid out 5 per row inside [parent]. */
        fun cellRows(
            parent: LinearLayout,
            options: List<Triple<Int, String, String>>,
            selected: () -> String,
            onPick: (String) -> Unit
        ) {
            var row: LinearLayout? = null
            options.forEachIndexed { index, (iconRes, label, value) ->
                if (index % 5 == 0) {
                    row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                    }
                    parent.addView(row)
                }
                row?.addView(cell(iconRes, label, value, selected, onPick))
            }
        }

        // View Mode (3 cells) | Layout (2 cells), side by side with a
        // thin vertical divider, like the reference.
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val viewModeBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 3f
            )
        }
        header("View Mode", viewModeBox)
        val viewModeCells = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        listOf(
            Triple(
                R.drawable.ic_outline_folders, "All folders",
                AppSettings.VIEW_ALL_FOLDERS
            ),
            Triple(
                R.drawable.ic_outline_files, "Files",
                AppSettings.VIEW_FILES
            ),
            Triple(
                R.drawable.ic_outline_folder, "Folders",
                AppSettings.VIEW_FOLDERS
            )
        ).forEach { (iconRes, label, value) ->
            viewModeCells.addView(
                cell(iconRes, label, value, { state.viewMode }) {
                    state.viewMode = it
                }
            )
        }
        viewModeBox.addView(viewModeCells)
        topRow.addView(viewModeBox)

        topRow.addView(View(context).apply {
            setBackgroundColor(DIVIDER)
            layoutParams = LinearLayout.LayoutParams(dp(1), dp(64)).apply {
                topMargin = dp(34)
                marginStart = dp(4)
                marginEnd = dp(4)
            }
        })

        val layoutBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f
            )
        }
        header("Layout", layoutBox)
        val layoutCells = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        listOf(
            Triple(R.drawable.ic_outline_list, "List", "list"),
            Triple(R.drawable.ic_outline_grid, "Grid", "grid")
        ).forEach { (iconRes, label, value) ->
            layoutCells.addView(
                cell(
                    iconRes, label, value,
                    { if (state.gridMode) "grid" else "list" }
                ) { state.gridMode = it == "grid" }
            )
        }
        layoutBox.addView(layoutCells)
        topRow.addView(layoutBox)
        content.addView(topRow)

        divider(topMargin = 10, bottomMargin = 16)

        header("Sort", content)
        cellRows(
            content,
            listOf(
                Triple(R.drawable.ic_sort_title, "Title", AppSettings.SORT_TITLE),
                Triple(R.drawable.ic_sort_date, "Date", AppSettings.SORT_DATE),
                Triple(
                    R.drawable.ic_sort_played, "Played time",
                    AppSettings.SORT_PLAYED
                ),
                Triple(R.drawable.ic_sort_status, "Status", AppSettings.SORT_STATUS),
                Triple(R.drawable.ic_sort_length, "Length", AppSettings.SORT_LENGTH),
                Triple(R.drawable.ic_sort_size, "Size", AppSettings.SORT_SIZE),
                Triple(
                    R.drawable.ic_sort_resolution, "Resolution",
                    AppSettings.SORT_RESOLUTION
                ),
                Triple(R.drawable.ic_sort_path, "Path", AppSettings.SORT_PATH),
                Triple(
                    R.drawable.ic_sort_framerate, "Frame rate",
                    AppSettings.SORT_FRAMERATE
                ),
                Triple(R.drawable.ic_sort_type, "Type", AppSettings.SORT_TYPE)
            ),
            selected = { state.sortField },
            onPick = { state.sortField = it }
        )

        // Oldest / Newest segmented control: selected half gets the
        // blue outline and blue text, the other half stays grey.
        val segment = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(16) }
        }
        fun segmentButton(
            label: String,
            ascendingValue: Boolean,
            isStart: Boolean
        ): TextView {
            val radius = dp(6).toFloat()
            val button = TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 14f
                setPadding(0, dp(11), 0, dp(11))
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
                setOnClickListener {
                    state.ascending = ascendingValue
                    refreshAll()
                }
            }
            refreshers.add {
                val isSelected = state.ascending == ascendingValue
                button.setTextColor(if (isSelected) BLUE else GREY)
                button.background = GradientDrawable().apply {
                    setColor(Color.TRANSPARENT)
                    cornerRadii = if (isStart) {
                        floatArrayOf(
                            radius, radius, 0f, 0f, 0f, 0f, radius, radius
                        )
                    } else {
                        floatArrayOf(
                            0f, 0f, radius, radius, radius, radius, 0f, 0f
                        )
                    }
                    setStroke(
                        dp(1), if (isSelected) BLUE else SEGMENT_BORDER
                    )
                }
            }
            return button
        }
        segment.addView(segmentButton("↑  Oldest", true, isStart = true))
        segment.addView(segmentButton("↓  Newest", false, isStart = false))
        content.addView(segment)

        // Expandable sections with real toggles; chevron at the right.
        fun expandable(
            title: String,
            build: (LinearLayout) -> Unit
        ) {
            divider(topMargin = 16)
            val body = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
            }
            val chevron = TextView(context).apply {
                text = "▾"
                setTextColor(WHITE)
                textSize = 16f
                gravity = Gravity.CENTER
            }
            val head = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(16), 0, dp(14))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    val open = body.visibility != View.VISIBLE
                    body.visibility = if (open) View.VISIBLE else View.GONE
                    chevron.text = if (open) "▴" else "▾"
                }
            }
            head.addView(TextView(context).apply {
                text = title
                setTextColor(WHITE)
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            })
            head.addView(chevron)
            content.addView(head)
            build(body)
            content.addView(body)
        }

        fun toggleRow(
            parent: LinearLayout, label: String, checked: Boolean,
            onChange: (Boolean) -> Unit
        ) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(6), dp(4), dp(6))
            }
            row.addView(TextView(context).apply {
                text = label
                setTextColor(WHITE)
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            })
            row.addView(Switch(context).apply {
                isChecked = checked
                setOnCheckedChangeListener { _, value -> onChange(value) }
            })
            parent.addView(row)
        }

        expandable("Fields") { body ->
            toggleRow(body, "Duration badge", state.showDuration) {
                state.showDuration = it
            }
            toggleRow(body, "NEW label", state.showNewLabel) {
                state.showNewLabel = it
            }
            toggleRow(body, "Size & date info (list)", state.showVideoInfo) {
                state.showVideoInfo = it
            }
        }
        expandable("Advanced") { body ->
            toggleRow(body, "SRT badge", state.showSrtBadge) {
                state.showSrtBadge = it
            }
            toggleRow(body, "Resume progress bar", state.showResumeBar) {
                state.showResumeBar = it
            }
            body.addView(TextView(context).apply {
                text = "Frame rate-এর তথ্য ফোনের তালিকায় থাকে না, তাই " +
                    "Frame rate সাজানো হয় Resolution অনুযায়ী। " +
                    "All folders দিলে লুকানো ফোল্ডারও দেখাবে।"
                setTextColor(GREY)
                textSize = 12f
                setPadding(dp(4), dp(6), dp(4), dp(4))
            })
        }

        // Cancel / Done, bottom-right.
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(18), 0, dp(2))
        }
        buttons.addView(TextView(context).apply {
            text = "Cancel"
            setTextColor(GREY)
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(18), dp(10), dp(18), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener { dialog.dismiss() }
        })
        buttons.addView(TextView(context).apply {
            text = "Done"
            setTextColor(BLUE)
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(18), dp(10), dp(2), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                dialog.dismiss()
                onDone(state)
            }
        })
        root.addView(buttons)

        refreshAll()
        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setLayout(
            (context.resources.displayMetrics.widthPixels * 0.88).toInt(),
            (context.resources.displayMetrics.heightPixels * 0.84).toInt()
        )
        dialog.show()
    }
}
