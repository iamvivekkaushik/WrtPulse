package com.vivekkaushik.wrtpulse.ui.screens

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.ImportOutcome
import com.vivekkaushik.wrtpulse.data.ImportStep
import com.vivekkaushik.wrtpulse.data.KeyImportStore
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.KeyImport
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * SSH keys › Use a key you already have (#3): paste a private key or choose its file, unlock it
 * if it has a passphrase, see which key it is and whether this router already takes it, then
 * switch to it. The key text is never in a text field: the box shows its first line and size.
 */
@Composable
internal fun KeyImportCard(
    store: KeyImportStore,
    routerName: String,
    onClose: () -> Unit,
    /** A run ended, or the app's old key came off: the list below should be read again. */
    onRouterChanged: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    // Plain remember, never rememberSaveable: saved instance state is a Bundle the system keeps.
    var passphrase by remember(store) { mutableStateOf("") }
    var reveal by remember(store) { mutableStateOf(false) }
    var inputNote by remember(store) { mutableStateOf<UiText?>(null) }
    var removeNote by remember(store) { mutableStateOf<Outcome?>(null) }

    LaunchedEffect(store) { store.check() }

    fun take(bytes: ByteArray) {
        passphrase = ""
        reveal = false
        inputNote = null
        removeNote = null
        // Started on the spot, not dispatched: the store owns the bytes from its first line, and
        // a start left waiting for a dispatch never comes once the card has closed.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { store.take(bytes) }
    }

    // Read once, off the main thread, and never more than a key could be: the store says
    // "too big" for anything over the cap rather than the phone reading a whole movie. The read
    // can't be cancelled, so its bytes always come back: wiped here if the card closed
    // meanwhile, else handed to the store.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val bytes = withContext(NonCancellable) { withContext(Dispatchers.IO) { readKeyFile(context, uri) } }
                when {
                    bytes == null -> inputNote = UiText.res(R.string.keyimport_note_file_unreadable)
                    // Out of NonCancellable: this is the card's own coroutine, cancelled if it closed.
                    isActive -> take(bytes)
                    else -> bytes.fill(0)
                }
            }
        }
    }
    val paste = {
        val text = clipboard.getText()?.text
        if (text.isNullOrBlank()) inputNote = UiText.res(R.string.keyimport_note_clipboard_empty) else take(text.toByteArray(Charsets.UTF_8))
    }

    val read = store.read
    val key = read as? KeyImport.Read.Key
    val plan = store.plan
    val outcome = store.outcome
    val current = store.appKey

    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.keyimport_title), style = sans(13f, 600), modifier = Modifier.weight(1f))
            Text(
                stringResource(if (outcome is ImportOutcome.Switched) R.string.common_close else R.string.common_cancel),
                style = sans(11.5f, 600, Wrt.TextSecondary),
                modifier = Modifier.clickable(enabled = !store.running, onClick = onClose),
            )
        }
        if (outcome !is ImportOutcome.Switched) {
            Text(
                stringResource(
                    when {
                        current == null -> R.string.keyimport_in_place_password
                        current.generated -> R.string.keyimport_in_place_own
                        else -> R.string.keyimport_in_place_current
                    },
                    routerName,
                ),
                style = sans(10.5f, 500, Wrt.TextDim),
                modifier = Modifier.padding(top = 2.dp),
            )
        }

        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            FieldLabel(stringResource(R.string.keyimport_label_key))
            FlexSpacer()
            Row(
                Modifier
                    .border(1.dp, Wrt.BorderCard, RoundedCornerShape(8.dp))
                    .clickable(enabled = !store.running && !store.unlocking) { picker.launch(arrayOf("*/*")) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(WrtIcons.Folder, null, Modifier.size(12.dp), tint = Wrt.TextSecondary)
                Text(stringResource(R.string.keyimport_choose_file), style = sans(11.5f, 600, Wrt.TextSecondary))
            }
        }
        KeyBox(read, enabled = !store.running && !store.unlocking, onPaste = paste)
        val problem = inputNote ?: (read as? KeyImport.Read.Unreadable)?.reason
        problem?.let { Text(it.resolve(), style = mono(10f, 500, Wrt.Amber, lineHeight = 15.sp), modifier = Modifier.padding(top = 6.dp)) }

        if (key?.encrypted == true) {
            Row(
                Modifier.padding(top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FieldLabel(stringResource(R.string.keyimport_label_passphrase))
                MonoTag(stringResource(R.string.keyimport_tag_encrypted))
                FlexSpacer()
                Text(stringResource(R.string.keyimport_passphrase_once), style = mono(9.5f, 500, Wrt.TextDim))
            }
            if (store.needsPassphrase) {
                FormTextField(
                    value = passphrase,
                    onChange = { passphrase = it },
                    password = true,
                    masked = !reveal,
                ) {
                    Icon(
                        WrtIcons.Eye,
                        stringResource(if (reveal) R.string.keyimport_cd_hide else R.string.keyimport_cd_show),
                        Modifier.size(16.dp).clickable { reveal = !reveal },
                        tint = if (reveal) Wrt.AccentInk else Wrt.TextDim,
                    )
                }
            } else {
                Row(
                    Modifier.padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(WrtIcons.Check, null, Modifier.size(12.dp), tint = Wrt.Green)
                    Text(stringResource(R.string.keyimport_unlocked), style = mono(10f, 500, Wrt.TextDim))
                }
            }
            store.unlockError?.let {
                Text(it.resolve(), style = mono(10f, 500, Wrt.Red, lineHeight = 15.sp), modifier = Modifier.padding(top = 6.dp))
            }
        } else {
            // A key with no passphrase that can't be used (DSA, say) is already named in the well.
            store.unlockError?.takeIf { it != plan?.blocked }?.let {
                Text(it.resolve(), style = mono(10f, 500, Wrt.Amber, lineHeight = 15.sp), modifier = Modifier.padding(top = 6.dp))
            }
        }

        if (key != null) Well(store, key, plan, onRetry = { scope.launch { store.check() } })

        Row(
            Modifier.padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Icon(WrtIcons.Lock, null, Modifier.size(12.dp), tint = Wrt.TextDim)
            Text(stringResource(R.string.keyimport_sealed), style = sans(10.5f, 500, Wrt.TextDim))
        }

        if (store.steps.isNotEmpty()) {
            Steps(store.steps)
        } else if (plan != null && plan.blocked == null && outcome == null) {
            WhatRuns(plan)
        }

        when (outcome) {
            is ImportOutcome.Switched -> Switched(outcome, routerName, store.running, removeNote) {
                scope.launch {
                    removeNote = store.removeKept()
                    onRouterChanged()
                }
            }
            is ImportOutcome.Failed -> Text(
                outcome.message.resolve(),
                style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp),
                modifier = Modifier.padding(top = 10.dp),
            )
            null -> Unit
        }

        // The design's one button. It only unlocks, first, when the router's answer or the line
        // to add can't be shown until the key is open (see KeyImportStore.unlocksFirst).
        val hidden = store.unlocksFirst
        if (outcome is ImportOutcome.Switched) {
            GhostButton(stringResource(R.string.common_done), Modifier.padding(top = 10.dp), border = Wrt.TextTertiary, enabled = !store.running, onClick = onClose)
        } else {
            val busy = store.running || store.unlocking || store.checking
            val canGo = if (store.needsPassphrase) passphrase.isNotEmpty() && store.router != null else store.ready
            PrimaryButton(
                stringResource(
                    when {
                        store.unlocking -> R.string.keyimport_unlocking
                        store.running -> R.string.keyimport_proving
                        hidden -> R.string.keyimport_unlock
                        else -> R.string.keyimport_use
                    },
                ),
                modifier = Modifier.padding(top = 10.dp),
                enabled = !busy && canGo && plan?.blocked == null,
            ) {
                val typed = if (store.needsPassphrase) passphrase.toCharArray() else null
                passphrase = ""
                reveal = false
                scope.launch {
                    try {
                        if (hidden) {
                            store.unlock(typed ?: CharArray(0))
                        } else {
                            val ran = store.unlockAndUse(typed)
                            if (ran != null) onRouterChanged()
                        }
                    } finally {
                        typed?.fill('\u0000')
                    }
                }
            }
        }
        if (plan != null && plan.blocked == null && outcome !is ImportOutcome.Switched) {
            Text(
                footnote(plan, current).resolve(),
                style = sans(10.5f, 500, Wrt.TextDim, lineHeight = 15.sp),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 7.dp),
            )
        }
    }
}

/** The paste target: the key's first line and its size, never its body. */
@Composable
private fun KeyBox(read: KeyImport.Read?, enabled: Boolean, onPaste: () -> Unit) {
    val key = read as? KeyImport.Read.Key
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .border(1.dp, Wrt.BorderInput, RoundedCornerShape(10.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onPaste)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            if (key != null) {
                Text(key.header, style = mono(11f, 500), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    pluralStringResource(R.plurals.keyimport_key_hidden, key.size, "•".repeat(22), key.size),
                    style = mono(10.5f, 500, Wrt.TextDim),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
            } else {
                Text(
                    stringResource(if (read == null) R.string.keyimport_paste_prompt else R.string.keyimport_not_usable),
                    style = mono(11f, 500, Wrt.TextFaint),
                )
                Text(
                    stringResource(R.string.keyimport_formats),
                    style = mono(10f, 500, Wrt.TextFaint),
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
        Icon(WrtIcons.Paste, stringResource(R.string.common_cd_paste), Modifier.size(15.dp), tint = Wrt.TextDim)
    }
}

/** Which key it is, and what this router makes of it. */
@Composable
private fun Well(store: KeyImportStore, key: KeyImport.Read.Key, plan: KeyImport.Plan?, onRetry: () -> Unit) {
    val public = store.publicKey
    Column(
        Modifier
            .padding(top = 10.dp)
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(10.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val type = public?.type ?: key.type
            if (type.isNotEmpty()) MonoTag(KeyImport.label(type).uppercase())
            Text(
                public?.fingerprint ?: stringResource(R.string.keyimport_fingerprint_hidden),
                style = mono(9.5f, 500, if (public != null) Wrt.TextTertiary else Wrt.TextDim),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        val (text, tone) = when {
            public == null -> UiText.res(R.string.keyimport_well_unlock_first) to Wrt.TextDim
            store.router == null && store.checkError != null -> store.checkError!! to Wrt.Red
            store.router == null -> UiText.res(R.string.keyimport_well_reading) to Wrt.TextDim
            plan?.blocked != null -> plan.blocked to Wrt.Amber
            plan?.onRouter != null -> UiText.res(R.string.keyimport_well_on_router, KeyImportStore.nameOf(plan.onRouter)) to Wrt.Green
            else -> UiText.res(R.string.keyimport_well_not_yet) to Wrt.TextSecondary
        }
        Row(
            Modifier.padding(top = 7.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (tone == Wrt.Green) Icon(WrtIcons.Check, null, Modifier.padding(top = 2.dp).size(12.dp), tint = tone)
            if (tone == Wrt.Amber || tone == Wrt.Red) Icon(WrtIcons.Warning, null, Modifier.padding(top = 2.dp).size(12.dp), tint = tone)
            Text(text.resolve(), style = sans(11.5f, 500, tone, lineHeight = 16.sp))
        }
        // Without the router's word there is no plan, and no plan means no button.
        if (store.router == null && store.checkError != null && !store.checking) {
            Text(
                stringResource(R.string.keyimport_read_again),
                style = sans(11.5f, 600, Wrt.AccentInk),
                modifier = Modifier.padding(top = 6.dp).clickable(onClick = onRetry),
            )
        }
    }
}

/** Rule one: what will run, before it runs. */
@Composable
private fun WhatRuns(plan: KeyImport.Plan) {
    Column(Modifier.padding(top = 10.dp)) {
        FieldLabel(stringResource(R.string.keyimport_what_runs))
        Column(
            Modifier
                .padding(top = 6.dp)
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderHair, RoundedCornerShape(10.dp))
                .background(Wrt.BgCode, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp)
            val note = mono(9.5f, 500, Wrt.TextDim, lineHeight = 14.sp)
            plan.add?.let { Text("$ $it", style = style) }
            Text("$ ${Commands.KEY_PROOF}", style = style)
            Text(stringResource(R.string.keyimport_runs_note), style = note)
            plan.removeOld?.let { Text("$ ${Commands.removeKey(it.blob)}", style = style) }
            if (plan.writesNothing) Text(stringResource(R.string.keyimport_writes_nothing), style = note)
        }
    }
}

@Composable
private fun Steps(steps: List<ImportStep>) {
    Column(Modifier.padding(top = 8.dp)) {
        steps.forEach { s ->
            val tone = when (s.state) {
                ImportStep.State.Done -> Wrt.Green
                ImportStep.State.Failed -> Wrt.Red
                ImportStep.State.Running -> Wrt.AccentInk
                ImportStep.State.Pending -> Wrt.TextDim
            }
            Row(
                Modifier.padding(top = 7.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier.padding(top = 3.dp).size(12.dp).border(1.5.dp, tone, RoundedCornerShape(50)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (s.state == ImportStep.State.Done) Icon(WrtIcons.Check, null, Modifier.size(8.dp), tint = tone)
                    if (s.state == ImportStep.State.Failed) Icon(WrtIcons.Close, null, Modifier.size(7.dp), tint = tone)
                    if (s.state == ImportStep.State.Running) StatusDot(tone, 6.dp, pulse = true, periodMs = 1200)
                }
                Column(Modifier.weight(1f)) {
                    Text(s.label.resolve(), style = sans(12f, 600, if (s.state == ImportStep.State.Pending) Wrt.TextDim else Wrt.TextPrimary))
                    s.command?.let {
                        Text("$ $it", style = mono(9f, 500, Wrt.TextTertiary, lineHeight = 13.sp), modifier = Modifier.padding(top = 2.dp))
                    }
                    s.detail?.let { Text(it.resolve(), style = mono(9.5f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 2.dp)) }
                }
            }
        }
    }
}

@Composable
private fun Switched(
    outcome: ImportOutcome.Switched,
    routerName: String,
    running: Boolean,
    removeNote: Outcome?,
    onRemove: () -> Unit,
) {
    val lines = switchedLines(outcome, routerName)
    Column(
        Modifier
            .padding(top = 10.dp)
            .fillMaxWidth()
            .border(1.dp, Wrt.AccentInk.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
            .background(Wrt.Accent.copy(alpha = 0.05f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(WrtIcons.Check, null, Modifier.padding(top = 2.dp).size(13.dp), tint = Wrt.AccentInk)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                lines.forEachIndexed { i, line ->
                    Text(line.resolve(), style = sans(11.5f, if (i == 0) 600 else 500, if (i == 0) Wrt.TextPrimary else Wrt.TextSecondary, lineHeight = 16.sp))
                }
            }
        }
        val old = outcome.kept?.takeIf { outcome.keptGenerated }
        if (old != null) {
            Text(
                "$ ${Commands.removeKey(old.blob)}",
                style = mono(9f, 500, Wrt.TextTertiary, lineHeight = 13.sp),
                modifier = Modifier.padding(top = 8.dp),
            )
            Text(
                if (running) stringResource(R.string.keyimport_taking_off)
                else stringResource(R.string.keyimport_take_off, KeyImportStore.nameOf(old).resolve()),
                style = sans(11.5f, 650, Wrt.Red),
                modifier = Modifier.padding(top = 6.dp).clickable(enabled = !running, onClick = onRemove),
            )
        }
        removeNote?.let {
            Text(
                it.text.resolve(),
                style = mono(10f, 500, if (it.kind == Outcome.Kind.Failed) Wrt.Red else Wrt.AccentInk),
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

/**
 * The sentence under the button: what happens around the switch, for this router. The design's
 * line is the first case. A key that is already on the router is switched to without writing
 * anything, so there the app's own key stays until the user takes it off.
 */
internal fun footnote(plan: KeyImport.Plan, current: KeyImport.AppKey?): UiText {
    val oldName = (plan.removeOld ?: plan.keepOld)?.let { KeyImportStore.nameOf(it) }
    return when {
        plan.removeOld != null -> UiText.res(R.string.keyimport_foot_remove, oldName!!)
        current == null && plan.add == null -> UiText.res(R.string.keyimport_foot_password_nothing)
        current == null -> UiText.res(R.string.keyimport_foot_password)
        plan.add == null && plan.keepOldGenerated && oldName != null -> UiText.res(R.string.keyimport_foot_kept_generated, oldName)
        plan.add == null -> UiText.res(R.string.keyimport_foot_nothing)
        oldName != null && !plan.keepOldGenerated -> UiText.res(R.string.keyimport_foot_kept, oldName)
        else -> UiText.res(R.string.keyimport_foot_proved)
    }
}

/** What a switch came to, one sentence a line: the first is the headline. */
internal fun switchedLines(outcome: ImportOutcome.Switched, routerName: String): List<UiText> = buildList {
    val name = KeyImportStore.nameOf(outcome.key)
    add(UiText.res(if (outcome.added) R.string.keyimport_switched_added else R.string.keyimport_switched, routerName, name))
    if (!outcome.added && outcome.removed == null) add(UiText.res(R.string.keyimport_wrote_nothing))
    outcome.removed?.let { add(UiText.res(R.string.keyimport_switched_removed, KeyImportStore.nameOf(it))) }
    outcome.removalFailed?.let { add(UiText.res(R.string.keyimport_switched_removal_failed, it)) }
    if (outcome.passwordDropped) add(UiText.res(R.string.keyimport_switched_password_dropped))
    outcome.kept?.let {
        add(
            UiText.res(
                if (outcome.keptGenerated) R.string.keyimport_switched_kept_generated else R.string.keyimport_switched_kept,
                KeyImportStore.nameOf(it),
            ),
        )
    }
}

/**
 * Reads a picked key file once, at most one byte past the cap so an oversized file is named as
 * such. The buffer is wiped; only the exact bytes leave.
 */
private fun readKeyFile(context: Context, uri: Uri): ByteArray? = runCatching {
    context.contentResolver.openInputStream(uri)?.use { input ->
        val buffer = ByteArray(KeyImport.MAX_BYTES + 1)
        var n = 0
        while (n < buffer.size) {
            val got = input.read(buffer, n, buffer.size - n)
            if (got < 0) break
            n += got
        }
        val bytes = buffer.copyOf(n)
        buffer.fill(0)
        bytes
    }
}.getOrNull()
