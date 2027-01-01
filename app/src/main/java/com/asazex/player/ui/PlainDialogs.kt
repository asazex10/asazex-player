package com.asazex.player.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.asazex.player.R

/**
 * v4.9 plain custom dialog. Root cause of the phone report:
 * AlertDialog with BOTH setMessage and setItems hides the item
 * list (message wins), so 'পিছনের ছবি' and 'ঘুম পাহারা' showed
 * only Cancel and the feature could not be used. Themed dialog
 * buttons can also vanish on some OEM skins (Itel/HiOS).
 *
 * This dialog is built from plain views in the app's existing
 * dark style: title, message, item rows and full-width buttons
 * (blue primary bg_button_blue, plain secondary) are all real
 * views in one scrollable column, so every action is always
 * visible and tappable. No AlertDialog, no theme buttons.
 */
object PlainDialogs {

    data class Action(
        val label: String,
        val primary: Boolean = false,
        val onClick: () -> Unit = {}
    )

    private fun dp(activity: Activity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()

    /**
     * Show a dialog. [items] become tappable rows (radio mark when
     * [checkedIndex] >= 0); tapping one dismisses and calls
     * [onItem]. [content] is an extra custom view (PIN inputs,
     * voice listening). [actions] are full-width buttons stacked
     * at the bottom; tapping one dismisses then runs it.
     * Back/outside tap calls [onCancel].
     */
    fun show(
        activity: Activity,
        title: String,
        message: String? = null,
        items: List<String>? = null,
        checkedIndex: Int = -1,
        content: View? = null,
        actions: List<Action> = emptyList(),
        onItem: ((Int) -> Unit)? = null,
        onCancel: (() -> Unit)? = null
    ): Dialog {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E2A36"))
                cornerRadius = dp(activity, 16).toFloat()
            }
            setPadding(
                dp(activity, 22), dp(activity, 20),
                dp(activity, 22), dp(activity, 16)
            )
        }
        column.addView(TextView(activity).apply {
            text = title
            textSize = 20f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#F5F8FB"))
        })
        if (!message.isNullOrBlank()) {
            column.addView(TextView(activity).apply {
                text = message
                textSize = 16f
                setTextColor(Color.parseColor("#D7E1EA"))
                setPadding(0, dp(activity, 12), 0, 0)
                setLineSpacing(0f, 1.25f)
            })
        }
        if (content != null) {
            (content.parent as? ViewGroup)?.removeView(content)
            column.addView(content)
        }
        items?.forEachIndexed { index, label ->
            val row = TextView(activity).apply {
                text = if (checkedIndex >= 0) {
                    (if (index == checkedIndex) "◉  " else "○  ") + label
                } else {
                    label
                }
                textSize = 17f
                setTextColor(
                    Color.parseColor(
                        if (index == checkedIndex) "#55A7FF"
                        else "#F5F8FB"
                    )
                )
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(activity, 52)
                setPadding(dp(activity, 6), dp(activity, 10),
                    dp(activity, 6), dp(activity, 10))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    dialog.dismiss()
                    onItem?.invoke(index)
                }
            }
            column.addView(row)
            if (index < items.lastIndex) {
                column.addView(View(activity).apply {
                    setBackgroundColor(Color.parseColor("#33424F"))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 1
                    )
                })
            }
        }
        actions.forEach { action ->
            val button = Button(activity).apply {
                text = action.label
                textSize = 17f
                isAllCaps = false
                minHeight = dp(activity, 52)
                if (action.primary) {
                    setBackgroundResource(R.drawable.bg_button_blue)
                    setTextColor(Color.WHITE)
                } else {
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#2C3B48"))
                        cornerRadius = dp(activity, 10).toFloat()
                    }
                    setTextColor(Color.parseColor("#F5F8FB"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(activity, 10) }
                setOnClickListener {
                    dialog.dismiss()
                    action.onClick()
                }
            }
            column.addView(button)
        }

        val scroll = ScrollView(activity).apply { addView(column) }
        dialog.setContentView(scroll)
        dialog.window?.setBackgroundDrawable(
            ColorDrawable(Color.TRANSPARENT)
        )
        dialog.setOnCancelListener { onCancel?.invoke() }
        dialog.show()
        val width = (activity.resources.displayMetrics.widthPixels * 0.92)
            .toInt()
        dialog.window?.setLayout(
            width, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        return dialog
    }
}
