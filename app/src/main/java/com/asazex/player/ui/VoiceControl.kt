package com.asazex.player.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.asazex.player.R
import com.asazex.player.util.VoiceCommandLogic

/**
 * v4.4 ভয়েস দিয়ে চালাও: one listening dialog in the app's
 * existing dark style, shared by the player mic tool and the home
 * menu entry. Uses Android's built-in SpeechRecognizer only
 * (free, no paid API), asking for bn-BD, then bn, then the phone
 * default language. Partial results are shown while speaking.
 *
 * Honest fallback: no recognition service, a network error or an
 * unsupported language shows a plain Bengali message saying
 * internet / Google voice may be needed. Nothing crashes.
 *
 * The host activity owns the RECORD_AUDIO permission request and
 * calls [start] only once it is granted (permission is asked only
 * when the mic/menu entry is tapped, never at app start).
 */
class VoiceControl(
    private val activity: Activity,
    private val hintText: String,
    private val onHeard: (String) -> Unit,
    private val onCancelledOrError: () -> Unit = {}
) {
    private var recognizer: SpeechRecognizer? = null
    private var dialog: android.app.Dialog? = null
    private var statusView: TextView? = null
    private var heardView: TextView? = null
    private var languageIndex = 0
    private var finished = true

    val isListening: Boolean get() = !finished

    private fun dp(value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()

    fun start() {
        if (!finished) return
        if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
            PlainDialogs.show(
                activity, "ভয়েস দিয়ে চালাও",
                message = VoiceCommandLogic.unavailableMessageBn(),
                actions = listOf(
                    PlainDialogs.Action(
                        activity.getString(R.string.ok), primary = true
                    ) { onCancelledOrError() }
                ),
                onCancel = { onCancelledOrError() }
            )
            return
        }
        finished = false
        languageIndex = 0
        showListeningDialog()
        startListening()
    }

    private fun showListeningDialog() {
        val mic = ImageView(activity).apply {
            setImageResource(R.drawable.ic_mic)
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56))
                .apply { gravity = Gravity.CENTER_HORIZONTAL }
        }
        val status = TextView(activity).apply {
            text = "শুনছি… বলো"
            textSize = 19f
            setTextColor(Color.parseColor("#F5F8FB"))
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        }
        val heard = TextView(activity).apply {
            text = ""
            textSize = 17f
            setTextColor(Color.parseColor("#55A7FF"))
            gravity = Gravity.CENTER
            minLines = 2
            setPadding(0, dp(8), 0, 0)
        }
        val hint = TextView(activity).apply {
            text = hintText
            textSize = 13f
            setTextColor(Color.parseColor("#93A1B0"))
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        }
        statusView = status
        heardView = heard
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(8))
            addView(mic)
            addView(status)
            addView(heard)
            addView(hint)
        }
        dialog = PlainDialogs.show(
            activity, "ভয়েস দিয়ে চালাও",
            content = content,
            actions = listOf(
                PlainDialogs.Action("বন্ধ করো") { cancel() }
            ),
            onCancel = { cancel() }
        )
    }

    private fun startListening() {
        destroyRecognizer()
        val speech = try {
            SpeechRecognizer.createSpeechRecognizer(activity)
        } catch (e: Exception) {
            null
        }
        if (speech == null) {
            fail(VoiceCommandLogic.unavailableMessageBn())
            return
        }
        recognizer = speech
        speech.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                statusView?.text = "শুনছি… বলো"
            }

            override fun onBeginningOfSpeech() {
                statusView?.text = "শুনছি…"
            }

            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() {
                statusView?.text = "বুঝছি…"
            }

            override fun onError(error: Int) {
                if (finished) return
                // বাংলা এই ট্যাগে নেই: পরের ভাষা দিয়ে আবার শুনি
                // (bn-BD -> bn -> ফোনের নিজের ভাষা), ডায়ালগ খোলা রেখে।
                if (VoiceCommandLogic.shouldTryNextLanguage(error) &&
                    languageIndex <
                    VoiceCommandLogic.languageFallbacks().lastIndex
                ) {
                    languageIndex++
                    statusView?.text = "শুনছি… বলো"
                    heardView?.text = ""
                    startListening()
                    return
                }
                fail(VoiceCommandLogic.errorMessageBn(error))
            }

            override fun onResults(results: Bundle?) {
                if (finished) return
                val heard = results
                    ?.getStringArrayList(
                        SpeechRecognizer.RESULTS_RECOGNITION
                    )
                    ?.firstOrNull { it.isNotBlank() }
                if (heard.isNullOrBlank()) {
                    fail(
                        VoiceCommandLogic.errorMessageBn(
                            VoiceCommandLogic.ERR_NO_MATCH
                        )
                    )
                    return
                }
                finish()
                onHeard(heard.trim())
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(
                        SpeechRecognizer.RESULTS_RECOGNITION
                    )
                    ?.firstOrNull { it.isNotBlank() }
                if (!partial.isNullOrBlank()) {
                    heardView?.text = partial.trim()
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val language = VoiceCommandLogic.languageFallbacks()[languageIndex]
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            if (language != null) {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language
                )
            }
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(
                RecognizerIntent.EXTRA_CALLING_PACKAGE,
                activity.packageName
            )
            // Not forced offline: on many phones Bengali recognition
            // needs the online Google voice service, and forcing
            // offline would just fail there.
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
        }
        try {
            speech.startListening(intent)
        } catch (e: Exception) {
            fail(VoiceCommandLogic.unavailableMessageBn())
        }
    }

    /** Error: close the listening dialog, explain in Bengali. */
    private fun fail(message: String) {
        if (finished) return
        finish()
        if (activity.isFinishing || activity.isDestroyed) {
            onCancelledOrError()
            return
        }
        PlainDialogs.show(
            activity, "ভয়েস দিয়ে চালাও",
            message = message,
            actions = listOf(
                PlainDialogs.Action("আবার চেষ্টা করো", primary = true) {
                    start()
                },
                PlainDialogs.Action(activity.getString(R.string.cancel)) {
                    onCancelledOrError()
                }
            ),
            onCancel = { onCancelledOrError() }
        )
    }

    private fun cancel() {
        if (finished) return
        finish()
        onCancelledOrError()
    }

    private fun finish() {
        finished = true
        destroyRecognizer()
        dialog?.dismiss()
        dialog = null
        statusView = null
        heardView = null
    }

    private fun destroyRecognizer() {
        try {
            recognizer?.cancel()
        } catch (e: Exception) {
            // ignore
        }
        try {
            recognizer?.destroy()
        } catch (e: Exception) {
            // ignore
        }
        recognizer = null
    }

    /** Host activity is going away: stop listening, no callbacks. */
    fun destroy() {
        finished = true
        destroyRecognizer()
        dialog?.dismiss()
        dialog = null
    }
}
