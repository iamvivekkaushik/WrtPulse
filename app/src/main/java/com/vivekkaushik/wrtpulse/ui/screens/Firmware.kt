package com.vivekkaushik.wrtpulse.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.FirmwareStore
import com.vivekkaushik.wrtpulse.data.NoticeKind
import com.vivekkaushik.wrtpulse.data.WatchEnd
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.WToggle
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.backgroundToEdge
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.launch
import java.io.File

/**
 * The firmware upgrade path. Five gates, in the order they have to happen, each showing what
 * it would run before it runs it. The flash button does not exist until every gate is met —
 * see [FirmwareStore.flashBlock], which is also what the screen prints when it isn't.
 */
@Composable
fun FirmwareScreen(
    store: FirmwareStore?,
    latencyMs: Int,
    onBack: (() -> Unit)?,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // Keyed by gate number: a result shown 2000px below the button that caused it is a
    // result nobody sees.
    var result by remember { mutableStateOf<Pair<Int, Outcome>?>(null) }
    var url by remember { mutableStateOf("") }
    var sha by remember { mutableStateOf("") }
    var urlOpen by remember { mutableStateOf(false) }
    // Design 41 is its own screen, reached from gate 5 — the red zone is a step, not a card.
    var confirming by remember { mutableStateOf(false) }

    LaunchedEffect(store) { if (store != null && !store.loaded) store.load() }
    // Screen 42: once the flash is away, the screen watches for the router to come back.
    LaunchedEffect(store?.flashing) { if (store?.flashing == true) store.watchReboot() }

    // Design 40's "Flash a local file": the bytes are read off the main thread and pushed
    // over stdin; sysupgrade -T then judges them like any other image.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && store != null) {
            scope.launch {
                val picked = withContext(Dispatchers.IO) {
                    readDocumentBytes(context, uri, MAX_LOCAL_IMAGE_BYTES + 1)
                }
                result = 3 to when {
                    picked == null -> Outcome.failed(UiText.res(R.string.common_failed, UiText.res(R.string.backup_pick_unreadable)))
                    picked.second.size > MAX_LOCAL_IMAGE_BYTES -> Outcome.failed(
                        UiText.res(R.string.common_failed, UiText.res(R.string.firmware_pick_too_big, MAX_LOCAL_IMAGE_BYTES / 1024 / 1024))
                    )
                    else -> store.uploadLocalImage(picked.first, picked.second)
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        // The red zone is a takeover and carries its own bar, so this one stands down —
        // two stacked "Firmware upgrade" headers otherwise.
        if (!confirming) {
            FormTopBar(stringResource(R.string.firmware_title), onBack) {
                Text(
                    stringResource(R.string.common_latency_ms, latencyMs),
                    style = mono(10.5f, 500, Wrt.TextTertiary),
                    modifier = Modifier
                        .border(1.dp, Wrt.BorderCard, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        if (store == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.firmware_no_router), style = sans(12f, 500, Wrt.TextDim))
            }
            return@Column
        }
        if (store.flashing) {
            FlashingPanel(store)
            return@Column
        }
        if (confirming) {
            FlashConfirmPanel(
                store = store,
                onCancel = { confirming = false },
                onResult = { result = 5 to it },
            )
            return@Column
        }

        PullToRefresh(Modifier.weight(1f), onRefresh = { if (!store.busy && !store.loading) store.load() }) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                RunningCard(store)

                SectionLabel(stringResource(R.string.firmware_section_gates), tracking = 0.14)

                // Designs 40a/40b: the gates are a sequence. Exactly one is actionable, and only
                // that one carries a button — the rest show what they WILL run, so the screen
                // reads as "here is the next thing to do", not five competing controls.
                val gate1 = when {
                    store.busy && 1 in store.progressGates -> GateState.Running
                    store.backupDone -> GateState.Done
                    store.backupWaived -> GateState.Skipped
                    else -> GateState.StartHere
                }
                val gate1Behind = gate1 == GateState.Done || gate1 == GateState.Skipped
                val gate2 = when {
                    store.busy && 2 in store.progressGates -> GateState.Running
                    store.check?.safe == false -> GateState.Blocked
                    store.check != null -> GateState.Done
                    // Nothing here to ask the server with, so it is skipped from the start —
                    // not lit as the next step with nothing to press.
                    store.loaded && store.status.tool != "owut" -> GateState.NoTool // i18n-keep: the tool's name
                    gate1Behind -> GateState.StartHere
                    else -> GateState.Waiting
                }
                val rebuildOnly = store.check?.sameVersion == true
                val gate3 = when {
                    store.busy && 3 in store.progressGates -> GateState.Running
                    store.image != null -> GateState.Done
                    // No server build, so the next step is an image by URL or from this phone.
                    gate2 == GateState.NoTool -> if (gate1Behind) GateState.StartHere else GateState.Waiting
                    gate2 != GateState.Done -> GateState.Waiting
                    // Nothing newer exists: rebuilding is a choice, not the next step.
                    rebuildOnly -> GateState.Optional
                    else -> GateState.StartHere
                }
                val gate4 = when {
                    store.image?.testPassed == true -> GateState.Done
                    store.image?.testPassed == false -> GateState.Blocked
                    store.image != null -> GateState.StartHere
                    else -> GateState.Waiting
                }

                GateCard(
                    index = 1,
                    title = stringResource(R.string.firmware_gate1),
                    state = gate1,
                    detail = when {
                        store.backupFile != null -> stringResource(R.string.firmware_gate1_saved, store.backupFile!!.name)
                        store.backupWaived -> stringResource(R.string.firmware_gate1_skipped)
                        else -> stringResource(R.string.firmware_gate1_idle)
                    },
                    message = result?.takeIf { it.first == 1 }?.second,
                ) {
                    if (store.backupDone) {
                        InlineAction(stringResource(R.string.firmware_share_backup), Wrt.AccentInk) { shareBackup(context, store.backupFile) }
                    } else if (gate1 == GateState.Skipped) {
                        // Decided, so it loses its controls the way Done does. What stays is the
                        // way back: Skip is one tap, and so is a mistaken one.
                        InlineAction(stringResource(R.string.firmware_backup_after_all), Wrt.AccentInk) {
                            if (!store.busy) {
                                scope.launch { result = 1 to store.backUp(File(context.filesDir, "backups")) } // i18n-keep: a directory name
                            }
                        }
                    } else {
                        CodeLine("sysupgrade -b ${Commands.BACKUP_FILE}") // i18n-keep: the command
                        Spacer(Modifier.height(10.dp))
                        // The way through and, beside it and no bigger, the way past. One tap:
                        // skipping only opens the next gates, and the flash keeps its hold. "or"
                        // travels with Skip, so a line too narrow for all three breaks before it.
                        FlowRow(
                            itemVerticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            AccentChip(stringResource(if (store.busy) R.string.common_working else R.string.backup_now), busy = store.busy) {
                                if (!store.busy) {
                                    scope.launch { result = 1 to store.backUp(File(context.filesDir, "backups")) } // i18n-keep: a directory name
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(stringResource(R.string.firmware_or), style = sans(10.5f, 400, Wrt.TextDim))
                                OutlineChip(stringResource(R.string.firmware_skip), color = Wrt.Red) {
                                    store.waiveBackup()
                                    // The card's own SKIPPED says it; a line under it would repeat it.
                                    result = null
                                }
                            }
                        }
                    }
                }

                GateCard(
                    index = 2,
                    title = stringResource(R.string.firmware_gate2),
                    state = gate2,
                    detail = when {
                        store.check != null -> "owut check" // i18n-keep: the command
                        store.status.tool == "owut" -> // i18n-keep: the tool's name
                            store.board?.boardName?.ifBlank { null }?.let { stringResource(R.string.firmware_gate2_asks, it) }
                                ?: stringResource(R.string.firmware_gate2_asks_board)
                        store.status.hasTool -> stringResource(R.string.firmware_gate2_other_tool, store.status.tool)
                        else -> stringResource(R.string.firmware_gate2_no_owut)
                    },
                    message = result?.takeIf { it.first == 2 }?.second,
                ) {
                    store.check?.let { check ->
                        ServerAnswerBox(check, store.checkDetail)
                        // 40b: the same-version case says outright that there is nothing newer,
                        // instead of leaving two identical versions to be puzzled over.
                        if (check.sameVersion) {
                            Spacer(Modifier.height(9.dp))
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, Wrt.AccentInk.copy(alpha = 0.35f), RoundedCornerShape(11.dp))
                                    .background(Wrt.Accent.copy(alpha = 0.05f), RoundedCornerShape(11.dp))
                                    .padding(horizontal = 11.dp, vertical = 9.dp),
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                            ) {
                                Text(
                                    check.versionTo?.substringBefore(" ")?.let { stringResource(R.string.firmware_latest_installed, it) }
                                        ?: stringResource(R.string.firmware_latest_installed_it),
                                    style = sans(11.5f, 650, Wrt.TextPrimary, lineHeight = 17.sp),
                                )
                            }
                        }
                        Spacer(Modifier.height(9.dp))
                    }
                    if (store.userPackages.isNotEmpty()) {
                        Text(
                            pluralStringResource(
                                R.plurals.firmware_user_packages, store.userPackages.size,
                                store.userPackages.size, store.userPackages.joinToString(", "),
                            ),
                            style = sans(10.5f, 500, Wrt.AmberText, lineHeight = 16.sp),
                            modifier = Modifier.padding(bottom = 10.dp),
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("$ ${Commands.UPGRADE_CHECK.substringBefore(" 2>")}", style = mono(9.5f, 500, Wrt.TextDim))
                        if (store.status.tool == "owut" && (gate2 == GateState.StartHere || store.check != null)) { // i18n-keep: the tool's name
                            InlineAction(stringResource(if (store.check == null) R.string.firmware_run else R.string.firmware_check_again_lower), Wrt.AccentInk) {
                                scope.launch { result = 2 to store.runCheck() }
                            }
                        }
                    }
                }

                GateCard(
                    index = 3,
                    title = stringResource(R.string.firmware_gate3),
                    state = gate3,
                    detail = store.image?.let { img ->
                        listOfNotNull(
                            img.path.substringAfterLast('/'),
                            img.sizeBytes?.let { preciseBytes(it) },
                            img.sha256?.take(12),
                        ).joinToString(" · ")
                    } ?: if (gate2 == GateState.NoTool) stringResource(R.string.firmware_gate3_manual)
                    else stringResource(R.string.firmware_gate3_idle),
                    message = result?.takeIf { it.first == 3 }?.second,
                ) {
                    if (store.busy && store.downloadLine != null) {
                        DownloadProgress(store)
                        Spacer(Modifier.height(9.dp))
                    }
                    store.status.tmpFreeKb?.let { free ->
                        Text(
                            store.image?.sizeBytes?.let { stringResource(R.string.firmware_tmp_needs, preciseBytes(free * 1024), preciseBytes(it)) }
                                ?: stringResource(R.string.firmware_tmp_free, preciseBytes(free * 1024)),
                            style = mono(9.5f, 500, Wrt.TextDim),
                            modifier = Modifier.padding(bottom = 9.dp),
                        )
                    }
                    // 40b: when there is nothing newer, the offer is a rebuild — named as one.
                    if (gate3 == GateState.Optional) {
                        val version = store.check?.versionTo?.substringBefore(" ")
                        val outdated = store.check?.outdatedPackages
                        Text(
                            when {
                                version != null && outdated != null ->
                                    pluralStringResource(R.plurals.firmware_rebuild_offer_outdated, outdated, version, outdated)
                                version != null -> stringResource(R.string.firmware_rebuild_offer, version)
                                outdated != null -> pluralStringResource(R.plurals.firmware_rebuild_offer_this_outdated, outdated, outdated)
                                else -> stringResource(R.string.firmware_rebuild_offer_this)
                            },
                            style = sans(11f, 400, Wrt.TextSecondary, lineHeight = 16.sp),
                            modifier = Modifier.padding(bottom = 9.dp),
                        )
                    }
                    if (store.status.tool == "owut" && store.image == null && // i18n-keep: the tool's name
                        (gate3 == GateState.StartHere || gate3 == GateState.Optional || gate3 == GateState.Running)
                    ) {
                        if (gate3 == GateState.Optional) {
                            OutlineChip(stringResource(if (store.busy) R.string.firmware_rebuilding else R.string.firmware_rebuild)) {
                                if (!store.busy) scope.launch { result = 3 to store.downloadWithTool() }
                            }
                        } else {
                            AccentChip(stringResource(if (store.busy) R.string.firmware_building else R.string.firmware_gate3), busy = store.busy) {
                                if (!store.busy) scope.launch { result = 3 to store.downloadWithTool() }
                            }
                        }
                        Spacer(Modifier.height(9.dp))
                    }
                    // These bypass owut entirely, so they stay available whatever gate 2 said —
                    // and without owut they are the gate's own controls, coloured as the next step.
                    // FlowRow, not Row: four labels do not fit 360dp, and a Row makes the last
                    // one spell itself vertically down the edge rather than wrapping.
                    val manual = if (gate2 == GateState.NoTool && gate3 == GateState.StartHere) Wrt.AccentInk else Wrt.TextTertiary
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (store.status.tool == "owut" && store.image != null) { // i18n-keep: the tool's name
                            InlineAction(stringResource(R.string.firmware_download_again)) {
                                scope.launch { result = 3 to store.downloadWithTool() }
                            }
                        }
                        InlineAction(stringResource(if (urlOpen) R.string.firmware_url_hide else R.string.firmware_url_use), manual) {
                            urlOpen = !urlOpen
                        }
                        InlineAction(stringResource(R.string.firmware_local_file), manual) { picker.launch(arrayOf("*/*")) }
                        if (store.image != null) {
                            InlineAction(stringResource(R.string.firmware_discard_image), Wrt.Red) {
                                scope.launch { result = 3 to store.discardImage() }
                            }
                        }
                    }
                    if (urlOpen) {
                        Spacer(Modifier.height(9.dp))
                        ManualUrl(
                            url = url,
                            onUrl = { url = it },
                            sha = sha,
                            onSha = { sha = it },
                            onFetch = {
                                scope.launch {
                                    result = 3 to store.downloadFromUrl(url.trim(), sha.trim().ifEmpty { null })
                                }
                            },
                        )
                    }
                }

                GateCard(
                    index = 4,
                    title = stringResource(R.string.firmware_gate4),
                    state = gate4,
                    detail = stringResource(
                        when (store.image?.testPassed) {
                            true -> R.string.firmware_gate4_accepted
                            false -> R.string.firmware_gate4_refused
                            null -> R.string.firmware_gate4_idle
                        }
                    ),
                    message = result?.takeIf { it.first == 4 }?.second,
                ) {
                    val img = store.image
                    if (img == null) {
                        Text(
                            stringResource(
                                R.string.common_list_dot,
                                "$ sysupgrade -T ${Commands.MANUAL_IMAGE.substringBeforeLast('/')}/…", // i18n-keep: the command
                                stringResource(if (rebuildOnly) R.string.firmware_gate4_if_rebuild else R.string.firmware_gate4_once_image),
                            ),
                            style = mono(9.5f, 500, Wrt.TextDim),
                        )
                    } else {
                        CodeLine(Commands.imageTest(img.path))
                        if (img.testOutput.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            OutputBox(img.testOutput, img.testPassed == false)
                        }
                        Spacer(Modifier.height(9.dp))
                        if (img.testPassed == null) {
                            AccentChip(stringResource(R.string.firmware_check_image), busy = store.busy) {
                                if (!store.busy) scope.launch { result = 4 to store.dryRun() }
                            }
                        } else {
                            InlineAction(stringResource(R.string.firmware_check_again)) { scope.launch { result = 4 to store.dryRun() } }
                        }
                    }
                }

                FlashGate(
                    store = store,
                    message = result?.takeIf { it.first == 5 }?.second,
                    onOpenConfirm = { confirming = true },
                )

                store.progress?.let {
                    Text(it.resolve(), style = mono(10.5f, 500, Wrt.AccentInk), modifier = Modifier.padding(top = 2.dp))
                }
                store.error?.let {
                    Text(it.resolve(), style = sans(11f, 500, Wrt.Red))
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun RunningCard(store: FirmwareStore) {
    val check = store.check
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.firmware_running_now, "UBUS CALL SYSTEM BOARD"), size = 9.5f, tracking = 0.12) // i18n-keep: the command
            FlexSpacer()
            MonoTag(
                store.status.tool.uppercase(),
                color = if (store.status.hasTool) Wrt.AccentInk else Wrt.TextDim,
                border = if (store.status.hasTool) Wrt.AccentInk.copy(alpha = 0.5f) else Wrt.BorderInput,
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VersionBlock(
                version = store.board?.release?.substringAfter("OpenWrt ")?.ifBlank { null } // i18n-keep: the release's prefix, as ubus gives it
                    ?: store.board?.release?.ifBlank { null } ?: "—",
                revision = store.board?.revision.orEmpty(),
                accent = false,
            )
            Icon(WrtIcons.ChevronRight, null, Modifier.size(13.dp), tint = Wrt.TextDim)
            // 40a: a "?" until the server has answered. Inventing a version before asking
            // would be the one number on this screen nobody could check.
            if (check == null) {
                VersionBlock(version = "?", revision = "", accent = false)
            } else {
                VersionBlock(
                    version = check.versionTo?.substringBefore(" ")?.ifBlank { null } ?: "—",
                    revision = check.versionTo?.substringAfter(" ", "")?.substringBefore(" ").orEmpty(),
                    accent = !check.sameVersion,
                )
            }
            FlexSpacer()
        }
        Text(
            listOfNotNull(
                check?.profile ?: store.board?.boardName?.ifBlank { null },
                store.status.tmpFreeKb?.let { stringResource(R.string.firmware_free_in_tmp, preciseBytes(it * 1024)) },
            ).joinToString(" · ").ifEmpty { stringResource(R.string.common_reading) },
            style = mono(9.5f, 500, Wrt.TextDim),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

/** One version with its revision under it — the design's before/after pair. */
@Composable
private fun VersionBlock(version: String, revision: String, accent: Boolean) {
    Column {
        Text(
            version,
            style = mono(14f, 600, if (accent) Wrt.AccentInk else Wrt.TextPrimary),
        )
        if (revision.isNotBlank()) {
            Text(revision, style = mono(10f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/**
 * What the upgrade server said, as design 40 puts it: a code box inside gate 2 rather than a
 * card of its own, with owut's verdict quoted underneath in its own words.
 */
@Composable
private fun ServerAnswerBox(check: com.vivekkaushik.wrtpulse.ops.UpgradeCheck, detail: String?) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(9.dp))
            .background(Wrt.BgCode, RoundedCornerShape(9.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        listOfNotNull(
            check.server?.let { stringResource(R.string.firmware_answer_server) to it },
            check.target?.let { stringResource(R.string.firmware_answer_target) to listOfNotNull(it, check.profile).joinToString(" · ") },
            stringResource(R.string.firmware_answer_version) to if (check.sameVersion) {
                stringResource(R.string.firmware_answer_same, check.versionTo ?: "—")
            } else {
                "${check.versionFrom ?: "—"} → ${check.versionTo ?: "—"}"
            },
        ).forEach { (key, value) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 1.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(key, style = mono(9.5f, 500, Wrt.TextDim), modifier = Modifier.width(46.dp))
                Text(
                    value,
                    style = mono(9.5f, 500, Wrt.TextSecondary),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    // owut states its own verdict; the app quotes it rather than restating it.
    check.notes.forEach { note ->
        Text(
            if (check.safe && note.contains("safe", true)) "\"$note\"" else note, // i18n-keep: owut's own word, matched in its output
            style = mono(10.5f, 500, if (check.safe) Wrt.TextSecondary else Wrt.Red),
            modifier = Modifier.padding(top = 6.dp),
        )
    }
    if (detail != null) {
        Spacer(Modifier.height(8.dp))
        OutputBox(detail, problem = true)
    }
}

/** Where a gate stands in the sequence — designs 40, 40a and 40b between them show all of these. */
internal enum class GateState { Done, Running, StartHere, Waiting, Optional, Locked, Blocked, Skipped, NoTool }

private val GateState.badge: Int
    get() = when (this) {
        GateState.Done -> R.string.firmware_badge_done
        GateState.Running -> R.string.firmware_badge_running
        GateState.StartHere -> R.string.firmware_badge_start
        GateState.Waiting -> R.string.firmware_badge_waiting
        GateState.Optional -> R.string.firmware_badge_optional
        GateState.Locked -> R.string.firmware_badge_locked
        GateState.Blocked -> R.string.firmware_badge_blocked
        GateState.Skipped -> R.string.firmware_badge_skipped
        GateState.NoTool -> R.string.firmware_badge_no_owut
    }

/** One numbered gate: what it is, where it stands, and — only when it is the next thing — its control. */
@Composable
private fun GateCard(
    index: Int,
    title: String,
    state: GateState,
    detail: String,
    message: Outcome? = null,
    content: @Composable () -> Unit,
) {
    val accent = when (state) {
        GateState.Blocked -> Wrt.Red
        GateState.Running -> Wrt.Amber
        GateState.Done -> Wrt.AccentInk
        GateState.StartHere, GateState.Optional -> Wrt.AccentInk
        GateState.Skipped, GateState.NoTool -> Wrt.Amber
        GateState.Waiting, GateState.Locked -> Wrt.TextDim
    }
    Card {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            // A ring for anything not yet done — bright on the one that is live, dim on the
            // rest — and a tick once it is behind you, amber when it was skipped (by choice, or
            // for want of owut) rather than done.
            Box(
                Modifier.size(14.dp).let {
                    when (state) {
                        GateState.Done, GateState.Skipped, GateState.NoTool ->
                            it.background(accent.copy(alpha = 0.15f), CircleShape)
                        GateState.StartHere, GateState.Running, GateState.Optional ->
                            it.border(2.dp, accent, CircleShape)
                        else -> it.border(1.5.dp, Wrt.DotOff, CircleShape)
                    }
                },
                contentAlignment = Alignment.Center,
            ) {
                when (state) {
                    GateState.Done, GateState.Skipped, GateState.NoTool ->
                        Icon(WrtIcons.Check, null, Modifier.size(9.dp), tint = accent)
                    GateState.Blocked -> Icon(WrtIcons.Close, null, Modifier.size(8.dp), tint = accent)
                    else -> Unit
                }
            }
            Text("$index", style = mono(9.5f, 600, accent))
            Column(Modifier.weight(1f)) {
                Text(title, style = sans(12.5f, 650))
                Text(
                    detail,
                    style = mono(10.5f, 500, if (state == GateState.Waiting || state == GateState.Locked) Wrt.TextDim else accent),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            MonoTag(stringResource(state.badge), color = accent, border = accent.copy(alpha = 0.5f), size = 8.5f)
        }
        Spacer(Modifier.height(10.dp))
        content()
        message?.let {
            Text(
                it.text.resolve(),
                style = mono(10f, 500, if (it.kind == Outcome.Kind.Failed) Wrt.Red else Wrt.AccentInk),
                modifier = Modifier.padding(top = 10.dp),
            )
        }
    }
}

/** The design's filled action: a chip, not a full-width button. */
@Composable
private fun AccentChip(text: String, busy: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .background(if (busy) Wrt.BgDeep else Wrt.Accent, RoundedCornerShape(8.dp))
            .border(1.dp, if (busy) Wrt.BorderInput else Color.Transparent, RoundedCornerShape(8.dp))
            .clickable(enabled = !busy, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        if (busy) com.vivekkaushik.wrtpulse.ui.StatusDot(Wrt.AccentInk, 8.dp, pulse = true)
        Text(text, style = sans(11.5f, 650, if (busy) Wrt.TextSecondary else Wrt.OnAccent))
    }
}

/**
 * 40b's "Rebuild": offered, but outlined rather than filled — it is a choice, not the next
 * step. In red it is the way past a gate, like the backup gate's Skip.
 */
@Composable
private fun OutlineChip(text: String, color: Color = Wrt.AccentInk, onClick: () -> Unit) {
    Text(
        text,
        style = sans(11f, 600, color),
        modifier = Modifier
            .border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    )
}

@Composable
private fun ManualUrl(
    url: String,
    onUrl: (String) -> Unit,
    sha: String,
    onSha: (String) -> Unit,
    onFetch: () -> Unit,
) {
    Column {
        FieldLabel(stringResource(R.string.firmware_url_label))
        Box {
            FormTextField(url, onUrl)
            if (url.isEmpty()) {
                Text(
                    "https://downloads.openwrt.org/…-sysupgrade.bin", // i18n-keep: an example URL
                    style = mono(11f, 500, Wrt.TextFaint),
                    modifier = Modifier.padding(start = 12.dp, top = 20.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        FieldLabel(stringResource(R.string.firmware_sha_label))
        Box {
            FormTextField(sha, onSha)
            if (sha.isEmpty()) {
                Text(
                    stringResource(R.string.firmware_sha_hint),
                    style = mono(11f, 500, Wrt.TextFaint),
                    modifier = Modifier.padding(start = 12.dp, top = 20.dp),
                )
            }
        }
        if (sha.isBlank() && url.isNotBlank()) {
            Text(
                stringResource(R.string.firmware_sha_missing),
                style = sans(10f, 500, Wrt.Amber),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        GhostButton(stringResource(R.string.firmware_url_fetch), onClick = onFetch)
    }
}

/** Design 40's gate 5: quiet, locked until the four above it are green. */
@Composable
private fun FlashGate(store: FirmwareStore, message: Outcome?, onOpenConfirm: () -> Unit) {
    val block = FirmwareStore.flashBlock(
        backupDone = store.backupDone,
        backupWaived = store.backupWaived,
        image = store.image,
        checkSafe = store.check?.safe,
    )
    GateCard(
        index = 5,
        title = stringResource(R.string.firmware_gate5),
        state = if (block != null) GateState.Locked else GateState.StartHere,
        detail = stringResource(if (block != null) R.string.firmware_gate5_locked else R.string.firmware_gate5_ready),
        message = message,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.firmware_keep_settings), style = sans(12f, 600))
                Text(
                    stringResource(R.string.firmware_keep_settings_off),
                    style = sans(10f, 400, Wrt.TextDim, lineHeight = 15.sp),
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            WToggle(store.keepSettings) { store.keepSettings = !store.keepSettings }
        }
        Spacer(Modifier.height(10.dp))
        if (block != null) {
            Text(
                stringResource(
                    R.string.common_list_dot,
                    "$ sysupgrade ${if (store.keepSettings) "" else "-n "}…", // i18n-keep-all: the command
                    stringResource(
                        if (store.check?.sameVersion == true && store.image == null) R.string.firmware_gate5_after_rebuild
                        else R.string.firmware_gate5_when_green
                    ),
                ),
                style = mono(9.5f, 500, Wrt.TextDim),
            )
            Spacer(Modifier.height(6.dp))
            Text(block.resolve(), style = sans(10.5f, 500, Wrt.TextDim, lineHeight = 15.sp))
        } else {
            store.image?.let { CodeLine(Commands.flash(it.path, store.keepSettings)) }
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .background(Wrt.Red.copy(alpha = 0.12f), RoundedCornerShape(11.dp))
                    .border(1.dp, Wrt.Red.copy(alpha = 0.5f), RoundedCornerShape(11.dp))
                    .clickable(onClick = onOpenConfirm),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.firmware_flash_this), style = sans(13f, 650, Wrt.DangerOutlineText))
            }
        }
    }
}

/**
 * Screen 41 — the red zone. Its own screen, not a card: the consequences get the whole
 * display, and the hold is the only way past them.
 */
@Composable
private fun FlashConfirmPanel(store: FirmwareStore, onCancel: () -> Unit, onResult: (Outcome) -> Unit) {
    val scope = rememberCoroutineScope()
    val version = store.check?.versionTo?.substringBefore(" ")
    val router = store.board?.hostname?.ifBlank { null }
    Column(Modifier.fillMaxSize().backgroundToEdge(Wrt.DangerBg)) {
        Row(
            Modifier.fillMaxWidth().height(52.dp).background(Wrt.DangerCode).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                WrtIcons.ChevronLeft, stringResource(R.string.common_back),
                Modifier.size(18.dp).clickable(onClick = onCancel),
                tint = Wrt.DangerText,
            )
            Text(stringResource(R.string.firmware_title), style = sans(15f, 650, Wrt.DangerText), modifier = Modifier.weight(1f))
            Text(
                stringResource(R.string.firmware_gate_n, 5),
                style = mono(9f, 600, Wrt.Red),
                modifier = Modifier
                    .border(1.dp, Wrt.Red.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(7.dp).background(Wrt.Red, CircleShape))
                Text(stringResource(R.string.firmware_no_return), style = mono(10f, 600, Wrt.Red))
            }
            Text(
                when {
                    version != null && router != null -> stringResource(R.string.firmware_confirm, version, router)
                    version != null -> stringResource(R.string.firmware_confirm_this_router, version)
                    router != null -> stringResource(R.string.firmware_confirm_this_image, router)
                    else -> stringResource(R.string.firmware_confirm_this_both)
                },
                style = sans(21f, 650, Wrt.DangerText, lineHeight = 26.sp),
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, Wrt.Red.copy(alpha = 0.35f), RoundedCornerShape(13.dp))
                    .background(Wrt.DangerCode, RoundedCornerShape(13.dp))
                    .padding(horizontal = 15.dp, vertical = 13.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                // Every line — including the two the design states outright — comes from the
                // one tested place, so the order and the icons cannot drift from the wording.
                FirmwareStore.flashWarnings(
                    keepSettings = store.keepSettings,
                    check = store.check,
                    lanAddress = store.host,
                    backupName = store.backupFile?.name,
                ).forEach { notice ->
                    val (glyph, tint) = when (notice.kind) {
                        NoticeKind.Downtime -> WrtIcons.Clock to Wrt.Red
                        NoticeKind.Power -> WrtIcons.Lightning to Wrt.Red
                        NoticeKind.Caution -> WrtIcons.Warning to Wrt.Amber
                        NoticeKind.Reassurance -> WrtIcons.Check to Wrt.Green
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        Icon(glyph, null, Modifier.padding(top = 2.dp).size(13.dp), tint = tint)
                        Text(notice.text.resolve(), style = sans(12f, 400, Wrt.DangerBody, lineHeight = 18.sp))
                    }
                }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, Wrt.DangerCodeBorder, RoundedCornerShape(12.dp))
                    .background(Wrt.DangerCodeBg, RoundedCornerShape(12.dp))
                    .padding(horizontal = 13.dp, vertical = 11.dp),
            ) {
                Text(stringResource(R.string.common_runs_on_hold), style = mono(9.5f, 500, Wrt.DangerSub))
                store.image?.let {
                    Text(
                        Commands.flash(it.path, store.keepSettings).substringAfter("; ").substringBefore(")"),
                        style = mono(10f, 500, Wrt.DangerMono, lineHeight = 16.sp),
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            HoldToConfirm(stringResource(R.string.firmware_hold_flash)) {
                scope.launch { onResult(store.flash()) }
            }
            Text(
                stringResource(R.string.common_hold_hint),
                style = sans(10.5f, 500, Wrt.DangerSub),
                modifier = Modifier.fillMaxWidth(),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .border(1.dp, Wrt.DangerSub.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                    .clickable(onClick = onCancel),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.common_cancel), style = sans(13f, 600, Wrt.DangerBody))
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** owut's own progress, with a bar only when it said enough to fill one. */
@Composable
private fun DownloadProgress(store: FirmwareStore) {
    val fraction = store.downloadFraction
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("owut download", style = mono(10f, 500, Wrt.TextDim), modifier = Modifier.weight(1f)) // i18n-keep: the command
            store.downloadBytes?.let { (done, total) ->
                Text(
                    "${preciseBytes(done)} / ${preciseBytes(total)}",
                    style = mono(10f, 600, Wrt.AccentInk),
                )
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .padding(top = 7.dp)
                .height(3.dp)
                .background(Wrt.ProgressTrack, RoundedCornerShape(2.dp)),
        ) {
            if (fraction != null) {
                Box(
                    Modifier
                        .fillMaxWidth(fraction.coerceIn(0f, 1f))
                        .height(3.dp)
                        .background(Wrt.AccentInk, RoundedCornerShape(2.dp)),
                )
            }
        }
        store.downloadLine?.let {
            Text(
                it,
                style = mono(9.5f, 500, Wrt.TextDim),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

/** The design's secondary action: a link in a row, not a full-width button. */
@Composable
private fun InlineAction(text: String, color: Color = Wrt.TextTertiary, onClick: () -> Unit) {
    Text(
        text,
        style = sans(10.5f, 600, color),
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.clickable(onClick = onClick).padding(vertical = 2.dp),
    )
}

/**
 * Screen 42 — the reboot watch. The command is away and the link is gone; the panel says so,
 * then shows every reconnection attempt until the router answers, and what it answered with.
 */
@Composable
private fun FlashingPanel(store: FirmwareStore) {
    val scope = rememberCoroutineScope()
    var reinstall by remember { mutableStateOf<Outcome?>(null) }
    val end = store.watchEnd
    val version = store.check?.versionTo?.substringBefore(" ")
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(7.dp).background(Wrt.Amber, CircleShape))
            Text(stringResource(R.string.firmware_flashing_tag), style = mono(10f, 600, Wrt.Amber))
        }
        Text(
            version?.let { stringResource(R.string.firmware_writing, it) } ?: stringResource(R.string.firmware_writing_image),
            style = sans(22f, 650),
        )
        val interval = (FirmwareStore.WATCH_INTERVAL_MS / 1000).toInt()
        val limitMin = FirmwareStore.WATCH_LIMIT_S / 60
        Text(
            store.board?.hostname?.ifBlank { null }?.let { stringResource(R.string.firmware_flashing_body, interval, it) }
                ?: stringResource(R.string.firmware_flashing_body_router, interval),
            style = sans(12.5f, 400, Wrt.TextSecondary, lineHeight = 19.sp),
        )
        Column(
            Modifier.fillMaxWidth().padding(top = 3.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            val image = store.image
            WatchStep(
                state = StepState.Done,
                text = stringResource(R.string.firmware_watch_image),
                detail = image?.let { "${it.path} · ${it.sizeBytes?.let(::preciseBytes) ?: ""}" },
            )
            WatchStep(state = StepState.Done, text = stringResource(R.string.firmware_watch_started))
            WatchStep(
                state = when (end) {
                    null -> StepState.Running
                    WatchEnd.GaveUp -> StepState.Failed
                    else -> StepState.Done
                },
                text = when (end) {
                    null -> stringResource(R.string.firmware_watch_waiting, interval)
                    WatchEnd.GaveUp -> pluralStringResource(R.plurals.firmware_watch_gave_up, limitMin, limitMin)
                    else -> stringResource(R.string.firmware_watch_answered_step)
                },
            )
            val before = store.beforeBoard?.let {
                listOf(it.release, it.revision).filter { s -> s.isNotBlank() }.joinToString(" ")
            } ?: "?"
            val after = store.afterBoard?.let {
                listOf(it.release, it.revision).filter { s -> s.isNotBlank() }.joinToString(" ")
            }
            WatchStep(
                state = when (end) {
                    WatchEnd.Back -> StepState.Done
                    WatchEnd.Unchanged -> StepState.Failed
                    else -> StepState.Pending
                },
                text = stringResource(R.string.firmware_watch_back),
                detail = if (end == WatchEnd.Unchanged) stringResource(R.string.firmware_watch_unchanged, before, after ?: "?")
                else "$before → ${after ?: "?"}",
                detailProblem = end == WatchEnd.Unchanged,
            )
            if (store.userPackages.isNotEmpty()) {
                WatchStep(
                    state = if (store.reinstallOutput != null) StepState.Done else StepState.Pending,
                    text = pluralStringResource(R.plurals.firmware_reinstall_n, store.userPackages.size, store.userPackages.size),
                    detail = "opkg install ${store.userPackages.joinToString(" ")}", // i18n-keep: the command
                )
            }
        }
        if (store.watchLog.isNotEmpty()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 3.dp)
                    .border(1.dp, Wrt.BorderCard, RoundedCornerShape(12.dp))
                    .background(Wrt.BgDeep, RoundedCornerShape(12.dp))
                    .padding(horizontal = 13.dp, vertical = 11.dp),
            ) {
                store.watchLog.takeLast(4).forEach {
                    Text(
                        it.resolve(),
                        style = mono(10f, 500, if (end == WatchEnd.GaveUp) Wrt.DangerMono else Wrt.TextSecondary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (end == null) {
                    // The caret says the log is still being written to.
                    Box(Modifier.padding(top = 4.dp).size(width = 7.dp, height = 12.dp).background(Wrt.AccentInk))
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 3.dp)
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(12.dp))
                .background(Wrt.BgCard, RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(stringResource(R.string.firmware_typical), style = sans(12f, 400, Wrt.TextSecondary), modifier = Modifier.weight(1f))
            Text(FirmwareStore.elapsedLabel(store.watchElapsedS), style = mono(11.5f, 600))
        }
        when (end) {
            WatchEnd.Back -> {
                val backOn = store.afterBoard?.release?.let { stringResource(R.string.firmware_back_on, it) }
                    ?: stringResource(R.string.firmware_back_on_new)
                NoteCard(
                    store.backupFile?.let {
                        stringResource(R.string.common_sentences_2, backOn, stringResource(R.string.firmware_back_backup, it.name))
                    } ?: backOn
                )
                if (store.userPackages.isNotEmpty() && store.reinstallOutput == null) {
                    PrimaryButton(
                        if (store.busy) stringResource(R.string.firmware_reinstalling)
                        else pluralStringResource(R.plurals.firmware_reinstall_n, store.userPackages.size, store.userPackages.size)
                    ) {
                        if (!store.busy) scope.launch { reinstall = store.reinstallPackages() }
                    }
                }
                reinstall?.let {
                    Text(it.text.resolve(), style = mono(10f, 500, if (it.kind == Outcome.Kind.Failed) Wrt.Red else Wrt.AccentInk))
                }
                store.reinstallOutput?.let { OutputBox(it, problem = reinstall?.kind == Outcome.Kind.Failed) }
            }
            WatchEnd.Unchanged -> ProblemCard(stringResource(R.string.firmware_end_unchanged))
            WatchEnd.NewKey -> NoteCard(
                stringResource(if (!store.keepSettings) R.string.firmware_end_new_key_wiped else R.string.firmware_end_new_key)
            )
            WatchEnd.GaveUp -> NoteCard(pluralStringResource(R.plurals.firmware_end_gave_up, limitMin, limitMin))
            null -> Text(
                pluralStringResource(R.plurals.firmware_end_waiting, limitMin, limitMin),
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

/** Where one step of the watch stands. */
private enum class StepState { Done, Running, Pending, Failed }

@Composable
private fun WatchStep(
    state: StepState,
    text: String,
    detail: String? = null,
    detailProblem: Boolean = false,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        // Done is a tick, the one in progress is a bright ring, the rest are dim rings —
        // so the eye lands on where the watch actually is.
        val tone = when (state) {
            StepState.Failed -> Wrt.Red
            StepState.Done -> Wrt.Green
            StepState.Running -> Wrt.AccentInk
            StepState.Pending -> Wrt.DotOff
        }
        Box(
            Modifier
                .padding(top = 2.dp)
                .size(14.dp)
                .border(if (state == StepState.Running) 2.dp else 1.5.dp, tone, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            when (state) {
                StepState.Done -> Icon(WrtIcons.Check, null, Modifier.size(9.dp), tint = tone)
                StepState.Failed -> Icon(WrtIcons.Close, null, Modifier.size(8.dp), tint = tone)
                else -> Unit
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                text,
                style = sans(
                    12.5f, 400,
                    when (state) {
                        StepState.Pending -> Wrt.TextDim
                        StepState.Failed -> Wrt.Red
                        else -> Wrt.TextPrimary
                    },
                    lineHeight = 18.sp,
                ),
            )
            detail?.takeIf { it.isNotBlank() }?.let {
                Text(
                    it,
                    style = mono(11f, 500, if (detailProblem) Wrt.Red else Wrt.TextDim),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

/** An image a phone can hold in memory; anything bigger is not a sysupgrade image. */
private const val MAX_LOCAL_IMAGE_BYTES = 256L * 1024 * 1024

/** Name and bytes of a picked document, or null. Reads at most [limit] bytes. */
private fun readDocumentBytes(context: android.content.Context, uri: android.net.Uri, limit: Long): Pair<String, ByteArray>? =
    runCatching {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment ?: "image.bin" // i18n-keep: a file name
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (out.size() <= limit) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        } ?: return null
        name to bytes
    }.getOrNull()

@Composable
internal fun Card(modifier: Modifier = Modifier, border: Color = Wrt.BorderCard, content: @Composable () -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .border(1.dp, border, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) { content() }
}

/**
 * The app's standing promise: the command is visible before it runs.
 *
 * The `$` is part of it — this is a shell line, and the design's screen 38 is named for the
 * habit. [onView] adds "· view command" for the cases where the single line shown is a
 * summary of a longer sequence.
 */
@Composable
internal fun CodeLine(command: String, onView: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(9.dp))
            .background(Wrt.BgCode, RoundedCornerShape(9.dp))
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "$ " + command,
            style = mono(9.5f, 500, Wrt.TextSecondary),
            modifier = Modifier.weight(1f, fill = false),
        )
        if (onView != null) {
            Text(
                stringResource(R.string.common_view_command),
                style = mono(9.5f, 600, Wrt.AccentInk),
                modifier = Modifier.clickable(onClick = onView),
            )
        }
    }
}

@Composable
internal fun OutputBox(text: String, problem: Boolean) {
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 160.dp)
            .border(1.dp, if (problem) Wrt.Red.copy(alpha = 0.35f) else Wrt.BorderHair, RoundedCornerShape(9.dp))
            .background(Wrt.BgCode, RoundedCornerShape(9.dp))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 11.dp, vertical = 9.dp)
    ) {
        Text(text, style = mono(9.5f, 500, if (problem) Wrt.DangerMono else Wrt.TextSecondary))
    }
}
