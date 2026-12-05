package com.vivekkaushik.wrtpulse.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.PasswordChange
import com.vivekkaushik.wrtpulse.data.RootPasswordStore
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.RootPassword
import com.vivekkaushik.wrtpulse.ops.RootPasswordInfo
import com.vivekkaushik.wrtpulse.ops.RootPasswordStatus
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * System › Root password: set or change it, typed twice.
 *
 * Not a hold-to-confirm: a password can be changed again while still signed in, so a plain
 * button is enough. What it runs is shown with the password as bullets; the password itself
 * only ever goes to passwd's stdin over the SSH channel. Nothing is reported as done until a
 * fresh login as root has worked with the new password.
 */
@Composable
fun RootPasswordScreen(
    store: RootPasswordStore?,
    routerName: String,
    latencyMs: Int,
    onBack: () -> Unit,
    onOpenSshKeys: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    // Plain remember, never rememberSaveable: saved instance state is a Bundle the system keeps.
    var password by remember(store) { mutableStateOf("") }
    var repeat by remember(store) { mutableStateOf("") }
    var reveal by remember(store) { mutableStateOf(false) }

    LaunchedEffect(store) { store?.load() }
    // Leaving the screen drops whatever copy the store still holds for a retry.
    DisposableEffect(store) { onDispose { store?.forget(); store?.dismissOutcome() } }

    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.rootpw_title), onBack) {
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
                Text(stringResource(R.string.rootpw_connect), style = sans(12f, 500, Wrt.TextDim))
            }
            return@Column
        }
        val info = store.info
        val outcome = store.outcome
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StateNote(store, info, outcome)
            if (info != null && !info.hasPasswd) {
                Note(
                    WrtIcons.Warning,
                    stringResource(R.string.rootpw_no_passwd),
                    Wrt.Amber,
                )
                return@Column
            }

            Column {
                FieldLabel(stringResource(R.string.rootpw_label_new))
                FormTextField(
                    value = password,
                    onChange = { password = it },
                    password = true,
                    masked = !reveal,
                ) {
                    Icon(
                        WrtIcons.Eye,
                        stringResource(if (reveal) R.string.rootpw_cd_hide else R.string.rootpw_cd_show),
                        Modifier.size(17.dp).clickable { reveal = !reveal },
                        tint = if (reveal) Wrt.AccentInk else Wrt.TextTertiary,
                    )
                }
                val strength = RootPassword.strength(password)
                if (strength.level > 0) {
                    Row(
                        Modifier.padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StrengthBar(strength.level)
                        Text(strength.words?.resolve().orEmpty(), style = mono(10f, 500, Wrt.TextDim))
                    }
                }
            }

            Column {
                FieldLabel(stringResource(R.string.rootpw_label_repeat))
                val matches = repeat.isNotEmpty() && RootPassword.sameChars(password, repeat)
                FormTextField(
                    value = repeat,
                    onChange = { repeat = it },
                    password = true,
                    masked = !reveal,
                ) {
                    if (matches) Icon(WrtIcons.Check, stringResource(R.string.rootpw_cd_matches), Modifier.size(15.dp), tint = Wrt.Green)
                }
                if (repeat.isNotEmpty()) {
                    Text(
                        stringResource(if (matches) R.string.rootpw_match else R.string.rootpw_mismatch),
                        style = mono(10f, 500, if (matches) Wrt.TextDim else Wrt.Amber),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }

            FieldLabel(stringResource(R.string.rootpw_label_runs))
            Column(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, Wrt.BorderHair, RoundedCornerShape(10.dp))
                    .background(Wrt.BgCode, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                // Built from the length alone: the preview has no way to hold the password.
                Text(Commands.passwdPreview(password.length), style = mono(10.5f, 500, Wrt.TextSecondary, lineHeight = 16.sp))
                Text(Commands.PASSWD_PREVIEW_NOTE, style = mono(10.5f, 500, Wrt.TextDim, lineHeight = 16.sp))
            }
            // Which passwd that is, as the router answered: busybox's applet on stock OpenWrt.
            info?.passwdPath?.let { path ->
                Text(
                    info.passwdTarget?.let { stringResource(R.string.rootpw_passwd_at_link, path, it) }
                        ?: stringResource(R.string.rootpw_passwd_at, path),
                    style = mono(9.5f, 500, Wrt.TextDim),
                )
            }

            Column(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, Wrt.BorderHair, RoundedCornerShape(11.dp))
                    .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
                    .padding(horizontal = 13.dp, vertical = 9.dp)
            ) {
                PlanRow(
                    stringResource(R.string.rootpw_plan_signs_in),
                    stringResource(if (store.signsInWithKey) R.string.rootpw_plan_own_key else R.string.rootpw_plan_password),
                )
                PlanRow(
                    stringResource(R.string.rootpw_plan_saved_login, routerName.take(14)),
                    stringResource(if (store.signsInWithKey) R.string.rootpw_plan_unchanged else R.string.rootpw_plan_updated),
                )
                PlanRow(
                    stringResource(R.string.rootpw_plan_checked_by),
                    stringResource(if (info?.rootPasswordLogin == false) R.string.rootpw_plan_by_shadow else R.string.rootpw_plan_by_login),
                    highlight = true,
                )
            }

            // Only mentioned: turning password logins off restarts dropbear under this very
            // session, and the SSH keys screen already shows the commands for doing it by hand.
            if (info != null && info.keys > 0 && info.rootPasswordLogin) {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(WrtIcons.Info, null, Modifier.padding(top = 2.dp).size(13.dp), tint = Wrt.TextDim)
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.rootpw_key_note),
                            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                        )
                        Text(
                            stringResource(R.string.rootpw_key_link),
                            style = sans(10.5f, 600, Wrt.TextTertiary),
                            modifier = Modifier.padding(top = 3.dp).clickable(onClick = onOpenSshKeys),
                        )
                    }
                }
            }

            when (outcome) {
                is PasswordChange.Failed -> Text(outcome.message.resolve(), style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp))
                is PasswordChange.Unproven -> {
                    Note(WrtIcons.Warning, outcome.message.resolve(), Wrt.Amber)
                    if (outcome.canRetry) {
                        Text(
                            stringResource(if (store.busy) R.string.rootpw_checking else R.string.rootpw_check_again),
                            style = sans(11.5f, 600, Wrt.AccentInk),
                            modifier = Modifier.clickable(enabled = !store.busy) { scope.launch { store.checkAgain() } },
                        )
                    }
                }
                else -> Unit
            }

            val problem = RootPassword.problem(password, repeat)
            // Empty fields and a mismatch explain themselves above; a pasted line break does not.
            if (problem != null && password.any { it.isISOControl() }) {
                Text(problem.resolve(), style = mono(10f, 500, Wrt.Amber))
            }
            val ready = problem == null && !store.busy && info != null
            PrimaryButton(
                stringResource(if (store.busy) R.string.rootpw_setting else R.string.rootpw_set),
                modifier = Modifier.padding(top = 4.dp),
                enabled = ready,
            ) {
                val typed = password.toCharArray()
                scope.launch {
                    val result = try {
                        store.change(typed)
                    } finally {
                        typed.fill('\u0000')
                    }
                    if (result is PasswordChange.Verified) {
                        password = ""
                        repeat = ""
                        reveal = false
                    }
                }
            }
            Text(
                stringResource(R.string.rootpw_takes_effect),
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
        }
    }
}

/**
 * The note at the top: where root stands now, or — once a change has been proved — that it
 * was, in place of the amber warning.
 */
@Composable
private fun StateNote(store: RootPasswordStore, info: RootPasswordInfo?, outcome: PasswordChange?) {
    if (outcome is PasswordChange.Verified) {
        Note(
            WrtIcons.Check,
            stringResource(if (outcome.byLogin) R.string.rootpw_set_by_login else R.string.rootpw_set_by_shadow),
            Wrt.AccentInk,
            detail = when {
                store.signsInWithKey -> stringResource(R.string.rootpw_detail_key)
                outcome.savedLoginUpdated -> stringResource(R.string.rootpw_detail_saved)
                outcome.byLogin -> stringResource(R.string.rootpw_detail_not_saved)
                else -> null
            },
        )
        return
    }
    when {
        info == null && store.error != null -> Text(store.error!!.resolve(), style = sans(11.5f, 500, Wrt.Red))
        info == null -> Text(stringResource(R.string.rootpw_reading), style = mono(10.5f, 500, Wrt.TextDim))
        info.status == RootPasswordStatus.BLANK -> Note(
            WrtIcons.Warning,
            stringResource(if (info.rootPasswordLogin) R.string.rootpw_state_blank_ssh else R.string.rootpw_state_blank_luci),
            Wrt.Amber,
        )
        info.status == RootPasswordStatus.SET -> Note(
            WrtIcons.Lock,
            info.account.lastChangedDay?.let { stringResource(R.string.rootpw_state_set_changed, dayLabel(it)) }
                ?: stringResource(R.string.rootpw_state_set),
            Wrt.TextTertiary,
        )
        info.status == RootPasswordStatus.LOCKED -> Note(
            WrtIcons.Lock,
            stringResource(R.string.rootpw_state_locked),
            Wrt.TextTertiary,
        )
        else -> Note(
            WrtIcons.Info,
            stringResource(R.string.rootpw_state_unknown),
            Wrt.TextTertiary,
        )
    }
}

/** shadow counts days since 1970; shown as a date, or not at all when the router's clock was not set. */
@Composable
private fun dayLabel(day: Long): String {
    val date = LocalDate.ofEpochDay(day)
    return if (date.year < 2015) stringResource(R.string.rootpw_day_unknown)
    else date.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault())) // i18n-keep: a date pattern
}

/** One of the design's notes: a tinted, bordered line with an icon. Amber warns, accent confirms. */
@Composable
private fun Note(icon: ImageVector, text: String, tone: Color, detail: String? = null) {
    val neutral = tone == Wrt.TextTertiary
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, if (neutral) Wrt.BorderCard else tone.copy(alpha = 0.4f), RoundedCornerShape(11.dp))
            .background(if (neutral) Wrt.BgCard else tone.copy(alpha = 0.06f), RoundedCornerShape(11.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Icon(icon, null, Modifier.padding(top = 2.dp).size(14.dp), tint = tone)
        Column(Modifier.weight(1f)) {
            Text(
                text,
                style = sans(
                    11.5f, 400,
                    when (tone) {
                        Wrt.Amber -> Wrt.AmberText
                        Wrt.AccentInk -> Wrt.AccentBody
                        else -> Wrt.TextSecondary
                    },
                    lineHeight = 17.sp,
                ),
            )
            if (detail != null) {
                Text(detail, style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp), modifier = Modifier.padding(top = 3.dp))
            }
        }
    }
}

/** Four short segments, as many lit as [level]: red for easy to guess, amber for so-so, accent beyond. */
@Composable
private fun StrengthBar(level: Int) {
    val lit = when (level) {
        1 -> Wrt.Red
        2 -> Wrt.Amber
        else -> Wrt.AccentInk
    }
    Row(Modifier.width(96.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        repeat(4) { i ->
            Box(
                Modifier
                    .weight(1f)
                    .height(3.dp)
                    .background(if (i < level) lit else Wrt.ProgressTrack, RoundedCornerShape(2.dp))
            )
        }
    }
}
