package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.UiText
import java.util.Locale

/**
 * The home-screen widget (#22): what one router's tile says, decided here from what the
 * background check (#17) last stored, so the honesty rules are held by JVM tests and the
 * Glance layer (`widget/`) only draws. Nothing here reaches the router.
 */
enum class WidgetDot { Green, Amber, Red, Grey }

data class WidgetModel(
    val name: String,
    val dot: WidgetDot,
    /** The numbers are old (or the router isn't answering): drawn dimmed. */
    val dim: Boolean,
    /** "42.6", "—" without a rate. */
    val down: String,
    val up: String,
    val clients: String,
    val uptime: String,
    /** When the numbers were read off the router; null before the first answer. */
    val readAtMs: Long?,
    /** Older than a missed check: drawn amber, with the time it is from rather than "updated". */
    val stale: Boolean,
    /** One short line saying why, or what the rate is; null when there is nothing to add. */
    val note: UiText?,
    /** The note is a problem to see to (amber/red), not a footnote. */
    val noteAlarm: Boolean = false,
    /** A refresh tapped and not finished yet. */
    val refreshing: Boolean = false,
)

object Widget {

    /**
     * Past one period plus slack, a check was missed: the phone left Wi-Fi, Doze held the job,
     * or the router stopped answering. The numbers are then shown as old.
     */
    const val STALE_MS = (Alerts.PERIOD_MIN + 5) * 60_000L

    /** A tapped refresh that hasn't come back in this long is no longer shown as running. */
    const val REFRESH_SHOWN_MS = 2 * 60_000L

    /**
     * The tile for one router. [snapshot] and [state] are what the last checks stored;
     * [refreshTappedMs] is when the refresh button was last tapped for it.
     *
     * The age of the numbers comes from the last answer: a check that got no answer restamps
     * the snapshot (reachable = false) without reading anything, so its time is not the data's.
     */
    fun model(
        name: String,
        snapshot: RouterSnapshot?,
        state: AlertState?,
        nowMs: Long,
        refreshTappedMs: Long? = null,
    ): WidgetModel {
        val answeredAt = if (snapshot?.reachable == true) snapshot.epochMs else state?.lastAnswerMs
        val refreshing = refreshTappedMs != null && nowMs - refreshTappedMs in 0..REFRESH_SHOWN_MS &&
            (state?.lastCheckMs ?: 0) < refreshTappedMs
        val outcome = state?.lastOutcome
        if (answeredAt == null || snapshot == null) {
            val silent = outcome == CheckOutcome.Silent
            return WidgetModel(
                name, if (silent) WidgetDot.Red else WidgetDot.Grey, dim = true,
                down = DASH, up = DASH, clients = DASH, uptime = DASH,
                readAtMs = null, stale = false,
                note = problem(outcome)?.first ?: when (outcome) {
                    // Checks have run and found it silent: never answered is not "not checked yet".
                    CheckOutcome.Silent -> UiText.res(R.string.widget_note_down)
                    CheckOutcome.Skipped -> UiText.res(R.string.widget_note_waiting_wifi)
                    // No answer on a network it hasn't answered on: maybe away, maybe the home
                    // Wi-Fi rejoined. Neither is claimed.
                    CheckOutcome.Away -> UiText.res(R.string.widget_note_waiting_answer)
                    else -> UiText.res(R.string.widget_note_waiting_first)
                },
                noteAlarm = silent || problem(outcome) != null,
                refreshing = refreshing,
            )
        }
        val stale = nowMs - answeredAt > STALE_MS
        // The last check's outcome first: a silence kept in the snapshot is history once a later
        // check was refused, met another key, or found the phone away.
        val down = outcome == CheckOutcome.Silent || (outcome == null && !snapshot.reachable)
        val trouble = problem(outcome)
        // The last check that could reach it found it silent, and a later one that couldn't
        // (off Wi-Fi, or no answer away from home) doesn't overturn that: never green.
        val unconfirmed = !snapshot.reachable && (outcome == CheckOutcome.Skipped || outcome == CheckOutcome.Away)
        val dot = when {
            down || trouble?.second == true -> WidgetDot.Red
            stale || trouble != null || unconfirmed -> WidgetDot.Amber
            else -> WidgetDot.Green
        }
        // A rate is only shown when it came with the last answer: after a silence the old one is gone.
        val rateOk = snapshot.reachable
        val note = when {
            trouble != null -> trouble.first
            down -> UiText.res(R.string.widget_note_down)
            // The last check didn't dial or got no answer away from home: say so, whatever the age.
            outcome == CheckOutcome.Skipped -> UiText.res(R.string.widget_note_off_wifi)
            // No answer on a network it hasn't answered on (away, or the home Wi-Fi rejoined).
            outcome == CheckOutcome.Away -> UiText.res(R.string.widget_note_away)
            rateOk && snapshot.rxBps != null -> snapshot.rateWindowS?.let { UiText.res(R.string.widget_note_average, window(it)) }
            rateOk -> UiText.res(R.string.widget_note_rate_next)
            else -> null
        }
        return WidgetModel(
            name = name,
            dot = dot,
            dim = stale || down || trouble != null || unconfirmed,
            down = if (rateOk) mbps(snapshot.rxBps) else DASH,
            up = if (rateOk) mbps(snapshot.txBps) else DASH,
            clients = snapshot.clientCount?.toString() ?: DASH,
            uptime = snapshot.uptimeS?.let(::uptime) ?: DASH,
            readAtMs = answeredAt,
            stale = stale,
            note = note,
            noteAlarm = down || trouble != null,
            refreshing = refreshing,
        )
    }

    /** What the user has to do something about, and whether it is red. */
    private fun problem(outcome: CheckOutcome?): Pair<UiText, Boolean>? = when (outcome) {
        CheckOutcome.KeyChanged -> UiText.res(R.string.widget_note_key_changed) to true
        // Off the home connection: maybe the router's key, maybe another network's device.
        CheckOutcome.KeyElsewhere -> UiText.res(R.string.widget_note_key_elsewhere) to false
        CheckOutcome.AuthRejected -> UiText.res(R.string.widget_note_refused) to true
        CheckOutcome.NotPinned -> UiText.res(R.string.widget_note_confirm_key) to false
        CheckOutcome.NoCredential -> UiText.res(R.string.widget_note_no_sign_in) to false
        else -> null
    }

    /** What the published widget-picker preview was drawn for: the build and the languages shown. */
    fun previewMark(versionCode: Int, languageTags: String): String = "$versionCode|$languageTags"

    const val DASH = "—"

    /** Bytes per second as the design's Mbps figure: "42.6", "312", "0.0"; a dash for none. */
    fun mbps(bytesPerSecond: Long?): String {
        val b = bytesPerSecond ?: return DASH
        val m = b * 8.0 / 1_000_000.0
        return if (m >= 100) String.format(Locale.ROOT, "%.0f", m) else String.format(Locale.ROOT, "%.1f", m)
    }

    /** "18d 4h", "4h 12m", "12m", "0m": unit symbols, as the Dashboard's uptime ("18d 04:12") keeps them. */
    fun uptime(seconds: Long): String {
        val d = seconds / 86_400
        val h = (seconds % 86_400) / 3_600
        val m = (seconds % 3_600) / 60
        return when {
            d > 0 -> "${d}d ${h}h"
            h > 0 -> "${h}h ${m}m"
            else -> "${m}m"
        }
    }

    /** "15 min", "42 s", "2 h": unit symbols, like Mbps and kB, stay in code (#18). */
    fun window(seconds: Long): String = when {
        seconds < 90 -> "$seconds s"
        seconds < 90 * 60 -> "${(seconds + 30) / 60} min"
        else -> "${(seconds + 1800) / 3600} h"
    }
}

/**
 * Which router each placed widget shows, by app-widget id. Kept as plain "id → identity"
 * pairs; only ids the launcher still has count, so a widget removed while the app wasn't told
 * (or a mapping restored from a backup) never keeps the background job alive.
 */
object WidgetLinks {
    /** The identities shown by the widgets that exist now. */
    fun liveRouters(mapping: Map<Int, String>, liveIds: Collection<Int>): Set<String> =
        liveIds.mapNotNull { mapping[it] }.toSet()

    /**
     * Widgets restored onto new ids ([oldIds][i] → [newIds][i]), in one pass: every old id's
     * router is read before any is moved, so overlapping old and new ids neither lose nor swap.
     */
    fun remap(mapping: Map<Int, String>, oldIds: IntArray, newIds: IntArray): Map<Int, String> {
        val moved = oldIds.zip(newIds).mapNotNull { (from, to) -> mapping[from]?.let { to to it } }.toMap()
        return mapping - oldIds.toSet() + moved
    }

    /** Mappings whose widget is gone. */
    fun ghosts(mapping: Map<Int, String>, liveIds: Collection<Int>): Set<Int> = mapping.keys - liveIds.toSet()
}
