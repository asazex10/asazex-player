package com.asazex.player.util

/**
 * v4.6 pure (Android-free) logic for ঘুম পাহারা (sleep guard) and
 * বাচ্চা লক প্লাস (kids lock plus), unit-tested in KidsSleepLogicTest.
 *
 * Sleep guard honesty: there is NO camera and NO eye detection.
 * The phone's proximity sensor (screen covered) and accelerometer
 * (phone face-down) are the only signals. Covered/face-down for a
 * continuous [SleepGuard.HOLD_MS] while playing pauses + dims;
 * uncovering resumes (auto) or asks (prompt), by the user's setting.
 */
object KidsSleepLogic {

    // ----- Sensor reading -> covered? -----

    /** Proximity near: value well below the sensor's max range. */
    fun proximityNear(valueCm: Float, maxRangeCm: Float): Boolean {
        if (maxRangeCm <= 0f || valueCm.isNaN()) return false
        // Binary sensors report 0 / maxRange; analogue ones vary.
        // Near = within 1cm, or under a quarter of the range.
        return valueCm < 1f || valueCm < maxRangeCm * 0.25f
    }

    /** Face-down: gravity pulls along -Z (screen facing the table). */
    fun faceDown(accelZ: Float): Boolean = accelZ < -7.0f

    /** Clearly face-up again (hysteresis so tilt does not flap). */
    fun faceUp(accelZ: Float): Boolean = accelZ > -4.0f

    /**
     * Combined covered state with hysteresis: once covered by being
     * face-down, the phone must come clearly face-up to uncover;
     * proximity near always covers, proximity far uncovers only
     * when the phone is not still face-down.
     */
    fun coveredState(
        wasCovered: Boolean,
        proximityNear: Boolean?,
        accelZ: Float?
    ): Boolean {
        if (proximityNear == true) return true
        if (accelZ != null) {
            if (faceDown(accelZ)) return true
            if (faceUp(accelZ)) return proximityNear == true
            // In between (tilted): keep the previous state.
            return wasCovered && proximityNear != false
        }
        return proximityNear ?: wasCovered
    }

    // ----- Sleep guard state machine -----

    enum class GuardAction { NONE, PAUSE_AND_DIM, RESUME, PROMPT_RESUME, RESTORE_ONLY }

    /**
     * Feed it (covered, playing, nowMs) on every sensor event and on
     * a short tick; it returns what the player should do. It only
     * ever pauses a video that is actually playing, and only resumes
     * a pause it caused itself — a manual pause is never overridden.
     */
    class SleepGuard(
        var enabled: Boolean = false,
        var autoResume: Boolean = true
    ) {
        private var coveredSinceMs: Long = -1L
        var pausedByGuard: Boolean = false
            private set
        val countingDown: Boolean get() = coveredSinceMs >= 0L

        fun onReading(covered: Boolean, playing: Boolean, nowMs: Long): GuardAction {
            if (!enabled) return GuardAction.NONE
            if (pausedByGuard) {
                if (covered) return GuardAction.NONE
                pausedByGuard = false
                coveredSinceMs = -1L
                return if (autoResume) GuardAction.RESUME
                else GuardAction.PROMPT_RESUME
            }
            if (!covered || !playing) {
                coveredSinceMs = -1L
                return GuardAction.NONE
            }
            if (coveredSinceMs < 0L) {
                coveredSinceMs = nowMs
                return GuardAction.NONE
            }
            if (nowMs - coveredSinceMs >= HOLD_MS) {
                coveredSinceMs = -1L
                pausedByGuard = true
                return GuardAction.PAUSE_AND_DIM
            }
            return GuardAction.NONE
        }

        /** User pressed play/pause themselves: guard lets go. */
        fun onManualPlayPause() {
            coveredSinceMs = -1L
            pausedByGuard = false
        }

        /**
         * Turning the guard off: if it had paused+dimmed, the player
         * must restore brightness and resume; otherwise nothing.
         */
        fun onDisabled(): GuardAction {
            val wasPaused = pausedByGuard
            coveredSinceMs = -1L
            pausedByGuard = false
            enabled = false
            return if (wasPaused) GuardAction.RESUME else GuardAction.NONE
        }

        /** Leaving the player: forget everything, restore if dimmed. */
        fun onLeave(): GuardAction {
            val wasPaused = pausedByGuard
            coveredSinceMs = -1L
            pausedByGuard = false
            return if (wasPaused) GuardAction.RESTORE_ONLY else GuardAction.NONE
        }

        companion object {
            const val HOLD_MS = 5_000L
        }
    }

    // ----- Kids lock plus: allowed videos / folders -----

    /** A video is allowed if picked itself or its folder is allowed. */
    fun isAllowed(
        videoId: Long,
        bucketName: String,
        allowedIds: Set<Long>,
        allowedFolders: Set<String>
    ): Boolean =
        videoId in allowedIds ||
            allowedFolders.any { it.equals(bucketName, ignoreCase = true) }

    fun toggleId(allowedIds: Set<Long>, videoId: Long): Set<Long> =
        if (videoId in allowedIds) allowedIds - videoId else allowedIds + videoId

    fun toggleFolder(allowedFolders: Set<String>, folder: String): Set<String> {
        val existing = allowedFolders.firstOrNull {
            it.equals(folder, ignoreCase = true)
        }
        return if (existing != null) allowedFolders - existing
        else allowedFolders + folder
    }

    /** Distinct folder names, biggest first, for the setup screen. */
    fun foldersByCount(bucketNames: List<String>): List<Pair<String, Int>> =
        bucketNames.filter { it.isNotBlank() }
            .groupingBy { it }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }
                .thenBy { it.key.lowercase() })
            .map { it.key to it.value }

    enum class KidsStartError { NONE, NO_PIN, NO_VIDEOS }

    /** Kids mode may start only with a PIN set and >=1 allowed video. */
    fun canStartKidsMode(hasPin: Boolean, allowedVideoCount: Int): KidsStartError =
        when {
            !hasPin -> KidsStartError.NO_PIN
            allowedVideoCount <= 0 -> KidsStartError.NO_VIDEOS
            else -> KidsStartError.NONE
        }

    fun kidsStartMessage(error: KidsStartError): String = when (error) {
        KidsStartError.NONE -> ""
        KidsStartError.NO_PIN ->
            "আগে বড়দের PIN বসাও। PIN ছাড়া বাচ্চা লক খোলা যাবে না।"
        KidsStartError.NO_VIDEOS ->
            "আগে অন্তত একটা ভিডিও বা ফোল্ডার বেছে নাও।"
    }

    /**
     * Exit corner: a long-press in the top-end corner of the kids
     * screen opens the PIN pad. Pure geometry so it can be tested;
     * [cornerPx] is the square corner size in pixels.
     */
    fun isExitCorner(
        x: Float, y: Float, widthPx: Int, heightPx: Int, cornerPx: Int
    ): Boolean {
        if (widthPx <= 0 || heightPx <= 0 || cornerPx <= 0) return false
        return x >= widthPx - cornerPx && y <= cornerPx
    }

    /** Wrong-PIN tries: after 5, wait a minute (child guessing). */
    fun pinWaitMs(wrongTries: Int): Long =
        if (wrongTries >= 5) 60_000L else 0L
}
