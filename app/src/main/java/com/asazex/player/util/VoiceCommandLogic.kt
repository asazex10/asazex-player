package com.asazex.player.util

/**
 * v4.4 Bengali voice control (ভয়েস দিয়ে চালাও): pure command
 * parsing, kept out of the activities so it can be unit tested
 * without a phone or a recognizer.
 *
 * The recognizer is Android's built-in SpeechRecognizer (free, no
 * paid API). It is asked for bn-BD first, then bn, then the phone
 * default. Depending on the phone that service may need internet /
 * Google voice; the error messages below say so plainly in Bengali
 * instead of pretending it always works offline.
 */
object VoiceCommandLogic {

    enum class Command {
        PLAY, PAUSE, NEXT, PREVIOUS,
        VOLUME_UP, VOLUME_DOWN, MUTE, UNMUTE,
        SPEED_UP, SPEED_DOWN,
        SEEK_FORWARD, SEEK_BACKWARD,
        FULLSCREEN, CLOSE,
        SEARCH, UNKNOWN
    }

    data class Parsed(
        val command: Command,
        /** Seek distance for SEEK_*; 10 seconds when none was said. */
        val seekSeconds: Int = DEFAULT_SEEK_SECONDS,
        /** Search / folder text for SEARCH; the heard text otherwise. */
        val query: String = ""
    )

    const val DEFAULT_SEEK_SECONDS = 10

    /** Language tags to try, in order; null = phone default. */
    fun languageFallbacks(): List<String?> = listOf("bn-BD", "bn", null)

    // SpeechRecognizer error codes, duplicated as plain ints so this
    // file stays Android-free and testable on the desktop.
    const val ERR_NETWORK_TIMEOUT = 1
    const val ERR_NETWORK = 2
    const val ERR_AUDIO = 3
    const val ERR_SERVER = 4
    const val ERR_CLIENT = 5
    const val ERR_SPEECH_TIMEOUT = 6
    const val ERR_NO_MATCH = 7
    const val ERR_RECOGNIZER_BUSY = 8
    const val ERR_INSUFFICIENT_PERMISSIONS = 9
    const val ERR_TOO_MANY_REQUESTS = 10
    const val ERR_SERVER_DISCONNECTED = 11
    const val ERR_LANGUAGE_NOT_SUPPORTED = 12
    const val ERR_LANGUAGE_UNAVAILABLE = 13

    /** Only a language problem is worth retrying with the next tag. */
    fun shouldTryNextLanguage(errorCode: Int): Boolean =
        errorCode == ERR_LANGUAGE_NOT_SUPPORTED ||
            errorCode == ERR_LANGUAGE_UNAVAILABLE

    /** Honest Bengali message for a recognizer error. */
    fun errorMessageBn(errorCode: Int): String = when (errorCode) {
        ERR_NETWORK, ERR_NETWORK_TIMEOUT, ERR_SERVER,
        ERR_SERVER_DISCONNECTED ->
            "ভয়েস শোনা যায়নি। এই ফোনে ভয়েস চালাতে ইন্টারনেট বা " +
                "Google-এর ভয়েস সার্ভিস লাগতে পারে। ইন্টারনেট চালু " +
                "করে আবার চেষ্টা করো।"
        ERR_AUDIO ->
            "মাইক্রোফোন থেকে শব্দ পাওয়া যায়নি। আবার চেষ্টা করো।"
        ERR_SPEECH_TIMEOUT, ERR_NO_MATCH ->
            "কিছু বোঝা যায়নি। মাইক চেপে পরিষ্কার করে আবার বলো। " +
                "বাংলা বোঝার জন্য ইন্টারনেট বা Google-এর ভয়েস " +
                "সার্ভিসও লাগতে পারে।"
        ERR_INSUFFICIENT_PERMISSIONS ->
            "মাইক্রোফোনের অনুমতি দেওয়া হয়নি। অনুমতি দিলে ভয়েস " +
                "দিয়ে চালানো যাবে।"
        ERR_LANGUAGE_NOT_SUPPORTED, ERR_LANGUAGE_UNAVAILABLE ->
            "এই ফোনে বাংলা ভয়েস পাওয়া যাচ্ছে না। Google অ্যাপে " +
                "বাংলা ভয়েস চালু থাকলে আর ইন্টারনেট থাকলে কাজ " +
                "করতে পারে।"
        ERR_RECOGNIZER_BUSY, ERR_TOO_MANY_REQUESTS ->
            "ভয়েস সার্ভিস এখন ব্যস্ত। একটু পরে আবার চেষ্টা করো।"
        else ->
            "ভয়েস শোনা যায়নি। ইন্টারনেট বা Google-এর ভয়েস " +
                "সার্ভিস লাগতে পারে। আবার চেষ্টা করো।"
    }

    /** Message when the phone has no recognition service at all. */
    fun unavailableMessageBn(): String =
        "এই ফোনে ভয়েস শোনার সার্ভিস পাওয়া যায়নি। Google অ্যাপ " +
            "থাকলে আর ইন্টারনেট চালু থাকলে ভয়েস দিয়ে চালানো " +
            "যেতে পারে।"

    private val bengaliDigits = mapOf(
        '০' to '0', '১' to '1', '২' to '2', '৩' to '3', '৪' to '4',
        '৫' to '5', '৬' to '6', '৭' to '7', '৮' to '8', '৯' to '9'
    )

    /**
     * Lowercase, Bengali digits to ASCII, punctuation dropped,
     * spaces collapsed. Bengali letters are kept as they are.
     */
    fun normalize(raw: String): String {
        val sb = StringBuilder()
        for (ch in raw.lowercase()) {
            val c = bengaliDigits[ch] ?: ch
            // Bengali vowel signs (া ি ু ে ো ং) are combining
            // marks, not letters: keep them or every Bengali word
            // falls apart into single consonants.
            val type = Character.getType(c)
            when {
                c.isLetterOrDigit() || c == ' ' ||
                    type == Character.NON_SPACING_MARK.toInt() ||
                    type == Character.COMBINING_SPACING_MARK.toInt() ||
                    type == Character.ENCLOSING_MARK.toInt() ->
                    sb.append(c)
                else -> sb.append(' ')
            }
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    private val numberWords = mapOf(
        "এক" to 1, "দুই" to 2, "তিন" to 3, "চার" to 4, "পাঁচ" to 5,
        "ছয়" to 6, "সাত" to 7, "আট" to 8, "নয়" to 9, "দশ" to 10,
        "পনেরো" to 15, "পনের" to 15, "বিশ" to 20, "ত্রিশ" to 30,
        "চল্লিশ" to 40, "ষাট" to 60,
        "one" to 1, "two" to 2, "three" to 3, "four" to 4,
        "five" to 5, "ten" to 10, "fifteen" to 15, "twenty" to 20,
        "thirty" to 30, "sixty" to 60
    )

    /** First number said (digits or a Bengali/English number word). */
    fun extractSeconds(normalized: String): Int {
        for (token in normalized.split(' ')) {
            token.toIntOrNull()?.let { return it.coerceIn(1, 3600) }
            numberWords[token]?.let { return it }
        }
        return DEFAULT_SEEK_SECONDS
    }

    private fun has(text: String, vararg phrases: String): Boolean =
        phrases.any { text == it || text.contains(it) }

    /**
     * Parse one heard sentence. Specific phrases win over generic
     * ones: "শব্দ বাড়াও" is volume (not speed), "শব্দ চালু" is
     * unmute (not play), "১০ সেকেন্ড আগে" is a forward seek while
     * "আগের ভিডিও" is previous.
     */
    fun parse(raw: String): Parsed {
        val text = normalize(raw)
        if (text.isBlank()) return Parsed(Command.UNKNOWN)

        // Explicit search: "খোঁজো <নাম>", "সার্চ <নাম>", "search <name>".
        for (prefix in listOf("খোঁজো ", "খুজো ", "খোঁজ ", "সার্চ ", "search ")) {
            if (text.startsWith(prefix)) {
                val q = text.removePrefix(prefix).trim()
                if (q.isNotEmpty()) return Parsed(Command.SEARCH, query = q)
            }
        }

        val mentionsSeconds = has(
            text, "সেকেন্ড", "second", "seconds", "সেকেন্ডে"
        )
        // Seek first: a number + সেকেন্ড must not fall into
        // আগের/পরের (next/previous) matching.
        if (mentionsSeconds || has(text, "এগিয়ে যাও", "পিছিয়ে যাও")) {
            val seconds = extractSeconds(text)
            return when {
                has(
                    text, "পিছে", "পেছনে", "পিছিয়ে", "পেছন", "back",
                    "backward", "rewind", "আগের জায়গায়"
                ) -> Parsed(Command.SEEK_BACKWARD, seconds)
                has(
                    text, "আগে", "সামনে", "এগিয়ে", "forward", "ahead"
                ) -> Parsed(Command.SEEK_FORWARD, seconds)
                // "১০ সেকেন্ড" alone: forward, like double-tap right.
                else -> Parsed(Command.SEEK_FORWARD, seconds)
            }
        }

        // Volume before speed/play: শব্দ/আওয়াজ decides.
        val mentionsSound = has(text, "শব্দ", "আওয়াজ", "volume", "sound")
        if (has(text, "শব্দ চালু", "আওয়াজ চালু", "unmute", "শব্দ দাও")) {
            return Parsed(Command.UNMUTE)
        }
        if (has(text, "চুপ", "মিউট", "mute", "শব্দ বন্ধ", "আওয়াজ বন্ধ")) {
            return Parsed(Command.MUTE)
        }
        if (mentionsSound && has(
                text, "বাড়াও", "বাড়া", "জোরে", "up", "increase",
                "বেশি", "loud"
            )
        ) {
            return Parsed(Command.VOLUME_UP)
        }
        if (mentionsSound && has(
                text, "কমাও", "কমা", "আস্তে", "down", "decrease",
                "কম", "low"
            )
        ) {
            return Parsed(Command.VOLUME_DOWN)
        }
        if (has(text, "volume up", "sound up")) {
            return Parsed(Command.VOLUME_UP)
        }
        if (has(text, "volume down", "sound down")) {
            return Parsed(Command.VOLUME_DOWN)
        }

        // Speed: স্পিড/গতি phrases, then bare জোরে/আস্তে and
        // দ্রুত/ধীরে (শব্দের কথা আগেই ধরা পড়েছে উপরে).
        if (has(
                text, "স্পিড বাড়াও", "গতি বাড়াও", "speed up", "faster",
                "দ্রুত", "জোরে চালাও", "জোরে"
            )
        ) {
            return Parsed(Command.SPEED_UP)
        }
        if (has(
                text, "স্পিড কমাও", "গতি কমাও", "speed down", "slower",
                "ধীরে", "আস্তে চালাও", "আস্তে"
            )
        ) {
            return Parsed(Command.SPEED_DOWN)
        }

        if (has(
                text, "পুরো পর্দা", "ফুল স্ক্রিন", "ফুলস্ক্রিন",
                "fullscreen", "full screen", "বড় পর্দা"
            )
        ) {
            return Parsed(Command.FULLSCREEN)
        }

        if (has(
                text, "পরের ভিডিও", "পরেরটা", "পরবর্তী", "পরের",
                "next video", "next"
            )
        ) {
            return Parsed(Command.NEXT)
        }
        if (has(
                text, "আগের ভিডিও", "আগেরটা", "আগের", "previous",
                "prev"
            )
        ) {
            return Parsed(Command.PREVIOUS)
        }

        if (has(
                text, "থামাও", "থামো", "থামিয়ে দাও", "পজ", "pause",
                "stop"
            )
        ) {
            return Parsed(Command.PAUSE)
        }
        if (has(
                text, "বন্ধ করো", "বন্ধ", "close", "বের হও",
                "ফিরে যাও", "exit"
            )
        ) {
            return Parsed(Command.CLOSE)
        }
        if (has(
                text, "চালাও", "চালু করো", "প্লে", "play", "শুরু করো",
                "চলুক", "resume"
            )
        ) {
            return Parsed(Command.PLAY)
        }

        // Roman-Bengali, in case the recognizer answers that way.
        when {
            has(text, "chalao", "chalu") -> return Parsed(Command.PLAY)
            has(text, "thamao", "thamo") -> return Parsed(Command.PAUSE)
            has(text, "porer") -> return Parsed(Command.NEXT)
            has(text, "ager") -> return Parsed(Command.PREVIOUS)
            has(text, "shobdo barao", "awaz barao") ->
                return Parsed(Command.VOLUME_UP)
            has(text, "shobdo kamao", "awaz kamao") ->
                return Parsed(Command.VOLUME_DOWN)
            has(text, "chup") -> return Parsed(Command.MUTE)
            has(text, "bondho") -> return Parsed(Command.CLOSE)
        }

        return Parsed(Command.UNKNOWN, query = text)
    }

    /**
     * Home: which folder did the user name? Exact name wins, then
     * a folder name inside the sentence ("camera ফোল্ডার খোলো"),
     * then a sentence inside a folder name. -1 = no folder named,
     * so the caller falls back to title search.
     */
    fun matchFolderIndex(raw: String, folderNames: List<String>): Int {
        var text = normalize(raw)
        for (word in listOf(
            "ফোল্ডার খোলো", "ফোল্ডারটা খোলো", "খোলো", "খুলো",
            "ফোল্ডার", "folder open", "open folder", "open", "folder"
        )) {
            text = text.replace(word, " ")
        }
        text = text.replace(Regex("\\s+"), " ").trim()
        if (text.isBlank()) return -1
        val names = folderNames.map { normalize(it) }
        names.indexOfFirst { it == text }.let { if (it >= 0) return it }
        // Longest folder name contained in the sentence wins, so
        // "whatsapp video" beats "video".
        var best = -1
        var bestLength = 0
        names.forEachIndexed { index, name ->
            if (name.isNotEmpty() && text.contains(name) &&
                name.length > bestLength
            ) {
                best = index
                bestLength = name.length
            }
        }
        if (best >= 0) return best
        return names.indexOfFirst { it.isNotEmpty() && it.contains(text) }
    }

    /** Speed steps, same set as the speed dialog. */
    val SPEED_STEPS = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    /** One step faster/slower, clamped at both ends. */
    fun nextSpeed(current: Float, faster: Boolean): Float {
        return if (faster) {
            SPEED_STEPS.firstOrNull { it > current + 0.01f }
                ?: SPEED_STEPS.last()
        } else {
            SPEED_STEPS.lastOrNull { it < current - 0.01f }
                ?: SPEED_STEPS.first()
        }
    }

    /** Short Bengali label for what a command does (toast/center). */
    fun labelBn(parsed: Parsed): String = when (parsed.command) {
        Command.PLAY -> "চালানো হলো"
        Command.PAUSE -> "থামানো হলো"
        Command.NEXT -> "পরের ভিডিও"
        Command.PREVIOUS -> "আগের ভিডিও"
        Command.VOLUME_UP -> "শব্দ বাড়ানো হলো"
        Command.VOLUME_DOWN -> "শব্দ কমানো হলো"
        Command.MUTE -> "শব্দ বন্ধ"
        Command.UNMUTE -> "শব্দ চালু"
        Command.SPEED_UP -> "গতি বাড়ানো হলো"
        Command.SPEED_DOWN -> "গতি কমানো হলো"
        Command.SEEK_FORWARD -> "${parsed.seekSeconds} সেকেন্ড আগে"
        Command.SEEK_BACKWARD -> "${parsed.seekSeconds} সেকেন্ড পিছে"
        Command.FULLSCREEN -> "পুরো পর্দা"
        Command.CLOSE -> "বন্ধ করা হলো"
        Command.SEARCH -> "খোঁজা হচ্ছে: ${parsed.query}"
        Command.UNKNOWN -> "বুঝতে পারিনি"
    }
}
