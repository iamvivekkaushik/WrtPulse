package com.vivekkaushik.wrtpulse.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.KeyImportStore
import com.vivekkaushik.wrtpulse.data.SshKeyStore
import com.vivekkaushik.wrtpulse.ops.AuthorizedKey
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.launch

/**
 * The router's authorized_keys: who can log in, which entry is this app's, and whether a
 * password would still work. The one row that never offers a delete button is the one the
 * app is currently signed in with.
 */
@Composable
fun SshKeysScreen(
    store: SshKeyStore?,
    latencyMs: Int,
    onBack: (() -> Unit)?,
    /** Use a key you already have (#3); null where there is no live router. */
    importStore: KeyImportStore? = null,
    routerName: String = "",
) {
    val scope = rememberCoroutineScope()
    var paste by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<AuthorizedKey?>(null) }
    var renaming by remember { mutableStateOf<AuthorizedKey?>(null) }
    var toast by remember { mutableStateOf<Outcome?>(null) }

    LaunchedEffect(store) { if (store != null && !store.loaded) store.load() }
    // Leaving the screen drops any key still held, pasted or unlocked; a switch already
    // running keeps its own copy and finishes.
    DisposableEffect(importStore) { onDispose { importStore?.forget() } }

    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.sshkeys_title), onBack) {
            Text(
                stringResource(R.string.common_latency_ms, latencyMs),
                style = mono(10.5f, 500, Wrt.TextTertiary),
                modifier = Modifier
                    .border(1.dp, Wrt.BorderCard, RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        if (store == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.sshkeys_no_router), style = sans(12f, 500, Wrt.TextDim))
            }
            return@Column
        }

        PullToRefresh(Modifier.fillMaxSize(), onRefresh = { if (!store.busy && !store.loading) store.load() }) {
            LazyColumn(
                Modifier.fillMaxSize().padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(vertical = 10.dp),
            ) {
                item {
                    Column {
                        AccessCard(store)
                        Spacer(Modifier.height(10.dp))
                        if (store.hasAppKey && !store.appKeyInstalled) {
                            PrimaryButton(stringResource(R.string.sshkeys_install_app_key)) {
                                scope.launch { toast = store.installAppKey() }
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                        GhostButton(
                            stringResource(if (adding) R.string.common_cancel else R.string.sshkeys_add),
                            border = Wrt.TextTertiary,
                        ) { adding = !adding; paste = "" }
                        if (adding) {
                            Spacer(Modifier.height(10.dp))
                            PasteBox(paste, { paste = it }) {
                                scope.launch {
                                    toast = store.add(paste)
                                    if (toast?.kind != Outcome.Kind.Failed) { adding = false; paste = "" }
                                }
                            }
                        }
                        if (importStore != null) {
                            Spacer(Modifier.height(if (importing) 9.dp else 6.dp))
                            if (importing) {
                                KeyImportCard(
                                    store = importStore,
                                    routerName = routerName,
                                    onClose = { importing = false; importStore.forget() },
                                    onRouterChanged = { scope.launch { if (!store.busy && !store.loading) store.load() } },
                                )
                            } else {
                                GhostButton(stringResource(R.string.keyimport_title), border = Wrt.TextTertiary) { importing = true }
                            }
                        }
                        toast?.let {
                            Text(
                                it.text.resolve(),
                                style = mono(10.5f, 500, if (it.kind == Outcome.Kind.Failed) Wrt.Red else Wrt.AccentInk),
                                modifier = Modifier.padding(top = 10.dp).clickable { toast = null },
                            )
                        }
                        store.error?.let {
                            Text(it.resolve(), style = sans(11f, 500, Wrt.Red), modifier = Modifier.padding(top = 8.dp))
                        }
                        Spacer(Modifier.height(10.dp))
                        SectionLabel(
                            stringResource(if (store.keys.isEmpty()) R.string.sshkeys_section_none else R.string.sshkeys_section_keys),
                            tracking = 0.14,
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                }
                items(store.keys, key = { it.blob }) { key ->
                    KeyRow(key, store, onRemove = { confirm = key }, onRename = { renaming = key })
                }
                item {
                    if (store.keys.isEmpty() && store.loaded) {
                        Text(
                            stringResource(R.string.sshkeys_none_note),
                            style = sans(11.5f, 500, Wrt.TextDim),
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    PasswordCard(store)
                }
            }
        }
    }

    val target = confirm
    if (target != null && store != null) {
        RemoveKeyDialog(
            store = store,
            key = target,
            onDismiss = { confirm = null },
            onResult = { toast = it; confirm = null },
        )
    }
    val relabel = renaming
    if (relabel != null && store != null) {
        RenameKeyDialog(
            store = store,
            key = relabel,
            onDismiss = { renaming = null },
            onResult = { toast = it; renaming = null },
        )
    }
}

/** Who can get in, and how — the one-line answer this screen exists to give. */
@Composable
private fun AccessCard(store: SshKeyStore) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.sshkeys_who), size = 9.5f, tracking = 0.14)
            FlexSpacer()
            MonoTag(
                pluralStringResource(R.plurals.sshkeys_count, store.keys.size, store.keys.size),
                color = if (store.keys.isEmpty()) Wrt.Amber else Wrt.AccentInk,
                border = (if (store.keys.isEmpty()) Wrt.Amber else Wrt.AccentInk).copy(alpha = 0.5f),
            )
        }
        Text(
            stringResource(
                when {
                    store.appKeyInstalled -> R.string.sshkeys_signs_in_own
                    store.hasAppKey -> R.string.sshkeys_has_key_absent
                    else -> R.string.sshkeys_signs_in_password
                },
            ),
            style = sans(12.5f, 600),
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            listOfNotNull(
                Commands.AUTHORIZED_KEYS,
                store.fileMode,
            ).joinToString(" · "),
            style = mono(10f, 500, Wrt.TextDim),
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun PasteBox(value: String, onChange: (String) -> Unit, onAdd: () -> Unit) {
    Column {
        FieldLabel(stringResource(R.string.sshkeys_paste_label))
        Box {
            FormTextField(value, onChange)
            if (value.isEmpty()) {
                Text(
                    "ssh-ed25519 AAAA… you@laptop", // i18n-keep: the shape of a public key line
                    style = mono(11f, 500, Wrt.TextFaint),
                    modifier = Modifier.padding(start = 12.dp, top = 20.dp),
                )
            }
        }
        Text(
            stringResource(R.string.sshkeys_paste_hint),
            style = sans(10f, 500, Wrt.TextDim),
            modifier = Modifier.padding(top = 6.dp),
        )
        Spacer(Modifier.height(10.dp))
        PrimaryButton(stringResource(R.string.sshkeys_install_this), onClick = onAdd)
    }
}

@Composable
private fun KeyRow(key: AuthorizedKey, store: SshKeyStore, onRemove: () -> Unit, onRename: () -> Unit) {
    val blocked = SshKeyStore.removalBlock(key, store.keys.size, store.auth) != null
    Row(
        Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                if (key.isAppKey) Wrt.AccentInk.copy(alpha = 0.45f) else Wrt.BorderRow,
                RoundedCornerShape(10.dp),
            )
            .background(Wrt.BgCardDim, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        StatusDot(if (key.isAppKey) Wrt.AccentInk else Wrt.TextTertiary, size = 7.dp)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    SshKeyStore.labelText(key.comment).resolve(),
                    style = sans(12.5f, 600),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).clickable(onClick = onRename),
                )
                // The label is the one editable thing on the line, and this is where it is edited.
                Icon(WrtIcons.Pencil, stringResource(R.string.sshkeys_cd_rename), Modifier.size(12.dp).clickable(onClick = onRename), tint = Wrt.TextDim)
                MonoTag(key.shortType.uppercase(), Wrt.TextTertiary)
                if (key.isAppKey) MonoTag(stringResource(R.string.sshkeys_tag_this_app), Wrt.AccentInk, Wrt.AccentInk.copy(alpha = 0.5f))
            }
            Text(
                key.fingerprint,
                style = mono(9.5f, 500, Wrt.TextDim),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        if (!blocked) {
            Text(
                stringResource(R.string.common_remove),
                style = sans(11.5f, 650, Wrt.Red),
                modifier = Modifier.clickable(onClick = onRemove),
            )
        } else {
            Icon(WrtIcons.Shield, stringResource(R.string.sshkeys_cd_protected), Modifier.size(14.dp), tint = Wrt.TextDim)
        }
    }
}

/**
 * Password auth is shown, not switched. Flipping it needs a dropbear restart, which ends the
 * session doing the flipping — and a mistake here locks the router permanently.
 */
@Composable
private fun PasswordCard(store: SshKeyStore) {
    val open = store.auth.passwordsAccepted
    Column(
        Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                if (open) Wrt.Amber.copy(alpha = 0.4f) else Wrt.BorderCard,
                RoundedCornerShape(13.dp),
            )
            .background(if (open) Wrt.Amber.copy(alpha = 0.04f) else Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.sshkeys_password_label), size = 9.5f, tracking = 0.14)
            FlexSpacer()
            MonoTag(
                stringResource(if (open) R.string.sshkeys_password_accepted else R.string.sshkeys_password_off),
                color = if (open) Wrt.Amber else Wrt.AccentInk,
                border = (if (open) Wrt.Amber else Wrt.AccentInk).copy(alpha = 0.5f),
            )
        }
        Text(
            stringResource(if (open) R.string.sshkeys_password_open else R.string.sshkeys_password_refused),
            style = sans(11.5f, 500, if (open) Wrt.AmberText else Wrt.TextSecondary),
            modifier = Modifier.padding(top = 8.dp),
        )
        if (open && store.appKeyInstalled) {
            // Why the app shows the password-auth setting but does not flip it: changing it needs
            // `/etc/init.d/dropbear restart`, which ends the session running the command — the
            // same reason ServiceStore refuses to restart dropbear from a list row — and getting
            // it wrong locks you out for good. The commands are shown for the Terminal instead.
            Text(
                stringResource(R.string.sshkeys_password_note),
                style = sans(10.5f, 500, Wrt.TextDim),
                modifier = Modifier.padding(top = 9.dp),
            )
            Box(
                Modifier
                    .padding(top = 9.dp)
                    .fillMaxWidth()
                    .border(1.dp, Wrt.BorderHair, RoundedCornerShape(9.dp))
                    .background(Wrt.BgCode, RoundedCornerShape(9.dp))
                    .padding(horizontal = 11.dp, vertical = 9.dp)
            ) {
                Text(
                    Commands.PASSWORD_AUTH_HELP.replace("; ", "\n"),
                    style = mono(9.5f, 500, Wrt.TextSecondary),
                )
            }
        }
    }
}

/**
 * Relabels a key: the comment on its line in authorized_keys, nothing else. What will
 * actually be written is shown as it is typed, because the label goes through the same
 * safe alphabet a pasted key's comment does, and a stripped character should not be a surprise.
 */
@Composable
private fun RenameKeyDialog(
    store: SshKeyStore,
    key: AuthorizedKey,
    onDismiss: () -> Unit,
    onResult: (Outcome) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var text by remember(key.blob) { mutableStateOf(key.comment) }
    var running by remember { mutableStateOf(false) }
    val cleaned = Commands.cleanComment(text)
    val changed = cleaned != key.comment
    val ready = changed && !running
    Dialog(onDismissRequest = { if (!running) onDismiss() }) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(16.dp))
                .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                .padding(18.dp)
        ) {
            Text(stringResource(R.string.sshkeys_rename_title), style = sans(15f, 650))
            Text(key.fingerprint, style = mono(10f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 4.dp))
            Text(
                stringResource(R.string.sshkeys_rename_body),
                style = sans(11.5f, 500, Wrt.TextSecondary),
                modifier = Modifier.padding(top = 12.dp),
            )
            Spacer(Modifier.height(14.dp))
            SectionLabel(stringResource(R.string.sshkeys_label))
            DialogField(text) { text = it }
            Text(
                when {
                    cleaned != text.trim() -> stringResource(R.string.sshkeys_rename_saved_as, SshKeyStore.labelText(cleaned).resolve())
                    !changed -> stringResource(R.string.sshkeys_rename_now)
                    cleaned.isEmpty() -> stringResource(R.string.sshkeys_rename_blank)
                    else -> stringResource(R.string.sshkeys_rename_alphabet)
                },
                style = mono(10f, 500, Wrt.TextDim),
                modifier = Modifier.padding(top = 6.dp),
            )
            Spacer(Modifier.height(16.dp))
            PrimaryButton(
                stringResource(if (running) R.string.common_saving else R.string.common_save),
                color = if (ready) Wrt.Accent else Wrt.BorderCard,
                textColor = if (ready) Wrt.OnAccent else Wrt.TextDim,
            ) {
                if (ready) {
                    running = true
                    scope.launch { onResult(store.rename(key, text)) }
                }
            }
            Spacer(Modifier.height(6.dp))
            GhostButton(stringResource(R.string.common_cancel), border = Wrt.TextTertiary) { if (!running) onDismiss() }
        }
    }
}

@Composable
private fun RemoveKeyDialog(
    store: SshKeyStore,
    key: AuthorizedKey,
    onDismiss: () -> Unit,
    onResult: (Outcome) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    val warning = SshKeyStore.removalWarning(store.keys.size, store.auth)
    Dialog(onDismissRequest = { if (!running) onDismiss() }) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(16.dp))
                .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                .padding(18.dp)
        ) {
            Text(stringResource(R.string.sshkeys_remove_title), style = sans(15f, 650))
            Text(
                SshKeyStore.labelText(key.comment).resolve(),
                style = sans(12.5f, 600, Wrt.TextSecondary),
                modifier = Modifier.padding(top = 8.dp),
            )
            Text(
                key.fingerprint,
                style = mono(10f, 500, Wrt.TextDim),
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                stringResource(R.string.sshkeys_remove_body),
                style = sans(11.5f, 500, Wrt.TextSecondary),
                modifier = Modifier.padding(top = 12.dp),
            )
            warning?.let {
                Text(it.resolve(), style = sans(10.5f, 500, Wrt.Amber), modifier = Modifier.padding(top = 10.dp))
            }
            Spacer(Modifier.height(16.dp))
            PrimaryButton(
                stringResource(if (running) R.string.common_removing else R.string.common_remove),
                color = if (running) Wrt.BorderCard else Wrt.RedFill,
                textColor = if (running) Wrt.TextDim else Wrt.OnRed,
            ) {
                if (!running) {
                    running = true
                    scope.launch { onResult(store.remove(key)) }
                }
            }
            Spacer(Modifier.height(6.dp))
            GhostButton(stringResource(R.string.common_cancel), border = Wrt.TextTertiary) { if (!running) onDismiss() }
        }
    }
}
