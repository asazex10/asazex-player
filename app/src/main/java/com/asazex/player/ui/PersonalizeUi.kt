package com.asazex.player.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import com.asazex.player.R
import com.asazex.player.data.AppSettings
import com.asazex.player.data.PersonalizeStore
import com.asazex.player.util.PersonalizeLogic
import java.io.File
import java.util.concurrent.Executors

/**
 * v4.7 applying the user's own look. With the default blue accent
 * and no picked photo every function here is a no-op or sets the
 * exact colour the layout already had, so the default screen is
 * identical to v4.6. Layout, sizes and flows never change.
 */
object PersonalizeUi {

    fun accent(context: Context): PersonalizeLogic.AccentTheme =
        AppSettings(context).accent

    fun color(hex: String): Int = Color.parseColor(hex)

    fun accentColor(context: Context): Int = color(accent(context).accentHex)

    fun lightColor(context: Context): Int = color(accent(context).lightHex)

    fun highlightColor(context: Context): Int =
        color(accent(context).highlightHex)

    /**
     * Tint every blue primary button (bg_button_blue) in a screen
     * with the chosen accent. Default blue tints with the same
     * #2B8FFF the drawable already has.
     */
    fun tintAccentButtons(root: View, context: Context) {
        val accent = accent(context)
        if (accent.isDefault) return
        val blueState = context.getDrawable(R.drawable.bg_button_blue)
            ?.constantState ?: return
        tintRecursive(root, blueState, color(accent.accentHex))
    }

    private fun tintRecursive(
        view: View,
        blueState: android.graphics.drawable.Drawable.ConstantState,
        accentColor: Int
    ) {
        if (view.background?.constantState == blueState) {
            view.backgroundTintList = ColorStateList.valueOf(accentColor)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                tintRecursive(view.getChildAt(i), blueState, accentColor)
            }
        }
    }

    /** Rounded accent background for the active home chip. */
    fun chipBackground(context: Context, density: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20f * density
            setColor(color(accent(context).accentHex))
        }

    // ----- Background photo on home -----

    private const val TAG_BACKGROUND = "ns_background_photo"
    private const val TAG_OVERLAY = "ns_background_overlay"
    private val decodeExecutor = Executors.newSingleThreadExecutor()
    private var cachedPath: String? = null
    private var cachedBitmap: android.graphics.Bitmap? = null

    /**
     * Show the picked photo behind the home lists with a dark
     * overlay for readability, or remove both when none is picked.
     * Inserted under everything else in the root FrameLayout; the
     * content layout itself is untouched.
     */
    fun applyHomeBackground(root: FrameLayout) {
        val file = PersonalizeStore(root.context).backgroundFile()
        val existingImage = root.findViewWithTag<ImageView>(TAG_BACKGROUND)
        val existingOverlay = root.findViewWithTag<View>(TAG_OVERLAY)
        if (file == null) {
            if (existingImage != null) root.removeView(existingImage)
            if (existingOverlay != null) root.removeView(existingOverlay)
            cachedPath = null
            cachedBitmap = null
            return
        }
        val image = existingImage ?: ImageView(root.context).apply {
            tag = TAG_BACKGROUND
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        val overlay = existingOverlay ?: View(root.context).apply {
            tag = TAG_OVERLAY
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        overlay.setBackgroundColor(
            Color.argb(
                (PersonalizeLogic.BACKGROUND_OVERLAY_ALPHA * 255).toInt(),
                5, 10, 18
            )
        )
        if (image.parent == null) root.addView(image, 0)
        if (overlay.parent == null) root.addView(overlay, 1)
        loadBackgroundBitmap(file, image)
    }

    private fun loadBackgroundBitmap(file: File, image: ImageView) {
        val key = file.absolutePath + "|" + file.lastModified()
        if (cachedPath == key && cachedBitmap != null) {
            image.setImageBitmap(cachedBitmap)
            return
        }
        decodeExecutor.execute {
            val bitmap = try {
                BitmapFactory.decodeFile(file.absolutePath)
            } catch (e: Exception) {
                null
            }
            image.post {
                if (bitmap != null) {
                    cachedPath = key
                    cachedBitmap = bitmap
                    image.setImageBitmap(bitmap)
                }
            }
        }
    }
}
