package com.vivekkaushik.wrtpulse.ui.screens

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.data.Journal
import com.vivekkaushik.wrtpulse.data.JournalArea
import com.vivekkaushik.wrtpulse.data.JournalEntry
import com.vivekkaushik.wrtpulse.data.JournalResult
import com.vivekkaushik.wrtpulse.ui.FilterChip
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * System › Change journal (#25): every change the app applied to this router, newest first, by
 * day, with area filters; a tap opens the entry with its diff, commands, exit code, read-back and
 * rollback, to copy or share. Kept on this phone only, the last [Journal.CAP], secrets masked.
 * [entries] null is still loading; [demo] says the entries are the demo router's.
 */
@Composable
fun JournalScreen(
    entries: List<JournalEntry>?,
    routerName: String,
    latencyMs: Int,
    demo: Boolean,
    onBack: () -> Unit,
) {
    var filter by remember { mutableStateOf<JournalArea?>(null) }
    var open by remember { mutableStateOf<JournalEntry?>(null) }
    BackHandler(enabled = open != null) { open = null }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
            FormTopBar("Change journal", onBack) {
                Text(
                    "$latencyMs ms",
                    style = mono(10.5f, 500, Wrt.TextTertiary),
                    modifier = Modifier
                        .border(1.dp, Wrt.BorderCard, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip("All", filter == null) { filter = null }
                JournalArea.entries.forEach { area ->
                    FilterChip(area.label, filter == area) { filter = if (filter == area) null else area }
                }
            }
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "$routerName · on this phone · last ${Journal.CAP} · secrets masked",
                    style = mono(10f, 500, Wrt.TextDim),
                )
                val shown = entries?.filter { filter == null || it.area == filter }
                when {
                    shown == null -> Text("Reading the journal…", style = sans(12f, 400, Wrt.TextDim))
                    shown.isEmpty() -> Text(
                        if (filter == null) "Nothing applied to this router from this phone yet. Each change you apply shows " +
                            "here: what changed, the commands, and what the router kept."
                        else "Nothing in ${filter?.label} yet.",
                        style = sans(12f, 400, Wrt.TextDim, lineHeight = 17.sp),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    else -> JournalDays.group(shown, ZoneId.systemDefault(), LocalDate.now()).forEach { (label, day) ->
                        SectionLabel(label, tracking = 0.14, modifier = Modifier.padding(top = 6.dp))
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
                                .background(Wrt.BgCard, RoundedCornerShape(13.dp))
                                .padding(horizontal = 14.dp, vertical = 2.dp),
                        ) {
                            day.forEachIndexed { i, e ->
                                if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderHair))
                                EntryRow(e) { open = e }
                            }
                        }
                    }
                }
                if (demo) {
                    Text(
                        "Demo router. Connect to a router and every change you apply to it is listed here.",
                        style = sans(10.5f, 400, Wrt.TextDim),
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(Modifier.height(16.dp))
            }
        }
        SheetHost(visible = open != null, onDismiss = { open = null }) {
            open?.let { EntrySheet(it) }
        }
    }
}

@Composable
private fun EntryRow(e: JournalEntry, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 11.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(e.title, style = sans(14f, 600), modifier = Modifier.weight(1f), maxLines = 2)
            Spacer(Modifier.width(8.dp))
            ResultBadge(e.result)
        }
        Row(Modifier.padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(JournalDays.time(e.epochMs, ZoneId.systemDefault()), style = mono(10.5f, 500, Wrt.TextTertiary))
            MonoTag(e.area.label.uppercase(Locale.ROOT))
            Text(e.meta, style = mono(10.5f, 500, resultText(e.result)), maxLines = 1)
        }
    }
}

@Composable
private fun ResultBadge(result: JournalResult) {
    val color = resultColor(result)
    Box(
        Modifier
            .border(1.dp, color.copy(alpha = 0.55f), RoundedCornerShape(5.dp))
            .background(color.copy(alpha = 0.08f), RoundedCornerShape(5.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp),
    ) {
        Text(result.label, style = mono(10f, 650, color))
    }
}

private fun resultColor(r: JournalResult): Color = when (r) {
    JournalResult.Kept -> Wrt.Green
    JournalResult.RolledBack -> Wrt.Amber
    JournalResult.Failed -> Wrt.Red
}

private fun resultText(r: JournalResult): Color = when (r) {
    JournalResult.Kept -> Wrt.TextDim
    JournalResult.RolledBack -> Wrt.AmberText
    JournalResult.Failed -> Wrt.Red
}

/** One entry: when and from where, the diff and the commands, the exit code, the read-back and the rollback. */
@Composable
private fun EntrySheet(e: JournalEntry) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500)
            copied = false
        }
    }
    val zone = ZoneId.systemDefault()
    val whenText = JournalDays.stamp(e.epochMs, zone, LocalDate.now(zone))
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 22.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(e.title, style = sans(17f, 650), modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            ResultBadge(e.result)
        }
        Text("$whenText · from ${e.screen}", style = sans(12.5f, 400, Wrt.TextSecondary), modifier = Modifier.padding(top = 4.dp))
        if (e.diff.isNotEmpty() || e.commands.isNotEmpty()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .border(1.dp, Wrt.BorderHair, RoundedCornerShape(12.dp))
                    .background(Wrt.BgCode, RoundedCornerShape(12.dp))
                    .padding(horizontal = 13.dp, vertical = 12.dp),
            ) {
                e.diff.forEach { line ->
                    val color = when {
                        line.startsWith("+") -> Wrt.Green
                        line.startsWith("-") -> Wrt.Red
                        else -> Wrt.TextDim
                    }
                    Text(line, style = mono(11f, 500, color, lineHeight = 19.sp))
                }
                e.commands.forEach { Text("$ $it", style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp)) }
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 10.dp)
                .border(1.dp, Wrt.BorderHair, RoundedCornerShape(12.dp))
                .background(Wrt.BgCode, RoundedCornerShape(12.dp))
                .padding(horizontal = 13.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Fact("Exit code", e.exitCode?.toString() ?: "—", if (e.exitCode == 0) Wrt.Green else if (e.exitCode == null) Wrt.TextDim else Wrt.Red)
            e.readBack?.let { Fact("Read back", it) }
            e.rollback?.let { Fact("Rollback", it) }
            e.why?.let { Fact(if (e.result == JournalResult.RolledBack) "Why" else "What went wrong", it, resultText(e.result)) }
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GhostButton(if (copied) "Copied" else "Copy", Modifier.weight(1f)) {
                clipboard.setText(AnnotatedString(e.asText(whenText)))
                copied = true
            }
            GhostButton("Share", Modifier.weight(1f)) {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, e.title)
                    putExtra(Intent.EXTRA_TEXT, e.asText(whenText))
                }
                context.startActivity(Intent.createChooser(send, "Share this change"))
            }
        }
        Text(
            "Kept on this phone only. Secrets are masked before an entry is stored, so Copy and Share never carry one.",
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
            modifier = Modifier.padding(top = 10.dp),
        )
    }
}

@Composable
private fun Fact(label: String, value: String, color: Color = Wrt.TextPrimary) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, style = mono(11f, 500, Wrt.TextDim), modifier = Modifier.width(96.dp))
        FlexSpacer()
        Text(value, style = mono(11f, 500, color, lineHeight = 16.sp), textAlign = TextAlign.End, modifier = Modifier.weight(3f))
    }
}

/** Day headers and times for the list, on this phone's clock. */
internal object JournalDays {
    private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val WEEKDAY = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
    private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
    private val SECONDS = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ENGLISH)

    fun date(epochMs: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()

    /** "TODAY · 2 DEC", "YESTERDAY · 1 DEC", "MON · 30 NOV". */
    fun label(day: LocalDate, today: LocalDate): String {
        val lead = when (day) {
            today -> "TODAY"
            today.minusDays(1) -> "YESTERDAY"
            else -> WEEKDAY.format(day).uppercase(Locale.ROOT)
        }
        return "$lead · ${DAY.format(day).uppercase(Locale.ROOT)}"
    }

    /** Newest first, as the list shows them, each under its day. */
    fun group(entries: List<JournalEntry>, zone: ZoneId, today: LocalDate): List<Pair<String, List<JournalEntry>>> =
        entries.sortedWith(compareByDescending<JournalEntry> { it.epochMs }.thenByDescending { it.id })
            .groupBy { date(it.epochMs, zone) }
            .map { (day, list) -> label(day, today) to list }

    fun time(epochMs: Long, zone: ZoneId): String = TIME.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    /** "Today 20:12:04", "Yesterday 22:05:00", "30 Nov 21:02:13". */
    fun stamp(epochMs: Long, zone: ZoneId, today: LocalDate): String {
        val day = date(epochMs, zone)
        val lead = when (day) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> DAY.format(day)
        }
        return "$lead ${SECONDS.format(Instant.ofEpochMilli(epochMs).atZone(zone))}"
    }
}
