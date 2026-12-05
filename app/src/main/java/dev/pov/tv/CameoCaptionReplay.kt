package dev.pov.tv

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import java.util.Locale
import kotlin.math.abs

/** The recorded text choice is temporary and independent of the user's saved track preferences. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class CameoCaptionReplay(private val currentPlayer: () -> Player?) {
    private val main = Handler(Looper.getMainLooper())
    private var replay: Replay? = null

    private data class Replay(
        val player: Player,
        val initial: TextSelection,
        val temporary: TextSelection,
        val start: Long,
        val finishAt: Long,
        val seekDeadline: Long,
        var initialSeek: Boolean = true,
    )

    private val checkClock = object : Runnable {
        override fun run() {
            val state = replay ?: return
            val position = state.player.currentPosition
            if (state.initialSeek && abs(position - state.start) <= 2_000L) state.initialSeek = false
            if (currentPlayer() !== state.player || state.player.playbackState == Player.STATE_ENDED ||
                state.player.playbackState == Player.STATE_IDLE ||
                state.initialSeek && SystemClock.elapsedRealtime() >= state.seekDeadline ||
                !state.initialSeek && position >= state.finishAt) cancel()
            else main.postDelayed(this, 200)
        }
    }

    private val changes = object : Player.Listener {
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            val state = replay ?: return
            if (reason == Player.DISCONTINUITY_REASON_SEEK && state.initialSeek &&
                abs(new.positionMs - state.start) <= 2_000L) {
                state.initialSeek = false
            } else if (reason != Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT ||
                abs(new.positionMs - state.start) > 2_000L) {
                cancel()
            }
        }

        override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) {
            val state = replay ?: return
            if (selection(parameters) != state.temporary) cancel(restore = false)
        }
    }

    fun available(player: Player?): Boolean = player != null && player.currentPosition > 0 &&
        player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) &&
        player.isCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS) &&
        player.currentTracks.groups.any { group -> group.type == C.TRACK_TYPE_TEXT &&
            (0 until group.length).any(group::isTrackSupported) }

    fun play(language: String): Boolean {
        val player = currentPlayer() ?: return false
        if (!available(player)) return false
        cancel()
        val parameters = player.trackSelectionParameters
        val initial = selection(parameters)
        val finishAt = player.currentPosition.coerceAtLeast(0L)
        val start = (finishAt - BACK_MILLIS).coerceAtLeast(0L)
        if (!initial.disabled && player.currentTracks.isTypeSelected(C.TRACK_TYPE_TEXT)) {
            player.seekTo(start)
            return true
        }
        val choice = preferred(PlayerTrackOptions.choices(player.currentTracks, parameters, C.TRACK_TYPE_TEXT), language)
            ?: return false
        val temporary = PlayerTrackOptions.apply(parameters, choice)
        replay = Replay(player, initial, selection(temporary), start, finishAt, SystemClock.elapsedRealtime() + 8_000L)
        player.addListener(changes)
        player.trackSelectionParameters = temporary
        // Confirm that the native selection accepted the requested text track before seeking.
        if (selection(player.trackSelectionParameters) != selection(temporary)) {
            cancel()
            return false
        }
        player.seekTo(start)
        main.post(checkClock)
        return true
    }

    fun cancel(restore: Boolean = true) {
        val state = replay ?: return
        replay = null
        main.removeCallbacks(checkClock)
        state.player.removeListener(changes)
        if (restore && currentPlayer() === state.player) {
            val current = state.player.trackSelectionParameters
            if (selection(current) == state.temporary) state.player.trackSelectionParameters = restoreText(current, state.initial)
        }
    }

    internal data class TextSelection(val disabled: Boolean, val overrides: List<TrackSelectionOverride>)

    companion object {
        /** tvOS's "What did they say?" goes back 15 seconds. */
        const val BACK_MILLIS = 15_000L

        internal fun selection(parameters: TrackSelectionParameters) = TextSelection(
            C.TRACK_TYPE_TEXT in parameters.disabledTrackTypes,
            parameters.overrides.values.filter { it.type == C.TRACK_TYPE_TEXT },
        )

        internal fun restoreText(parameters: TrackSelectionParameters, baseline: TextSelection): TrackSelectionParameters =
            parameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, baseline.disabled)
                .apply { baseline.overrides.forEach { addOverride(it) } }.build()

        internal fun preferred(choices: List<PlayerTrackChoice>, language: String): PlayerTrackChoice? {
            val preferredLanguage = language.substringBefore('-').lowercase(Locale.ROOT)
            return choices.asSequence().filter { it.kind == TrackChoiceKind.TRACK && it.selectable }
                .maxWithOrNull(compareBy<PlayerTrackChoice> { choice ->
                    val format = choice.group?.getFormat(choice.index)
                    format != null && format.selectionFlags and C.SELECTION_FLAG_FORCED == 0
                }.thenBy { choice ->
                    choice.group?.getFormat(choice.index)?.language?.substringBefore('-')
                        ?.equals(preferredLanguage, ignoreCase = true) == true
                }.thenBy { choice -> choice.selected })
        }
    }
}
