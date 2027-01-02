package com.vivekkaushik.wrtpulse.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.LogoRow
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.RouterGlyph
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.SetupPanes
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.LocalWindowLayout
import com.vivekkaushik.wrtpulse.ui.theme.Wrt

/** The title and text of each step. */
private val steps = listOf(
    R.string.onboarding_connect_title to R.string.onboarding_connect_body,
    R.string.onboarding_found_title to R.string.onboarding_found_body,
    R.string.onboarding_key_title to R.string.onboarding_key_body,
)

@Composable
private fun OnboardingScaffold(
    step: Int,
    /** Non-null when there is somewhere to go back to — the router list, for a returning user. */
    onBack: (() -> Unit)? = null,
    form: @Composable ColumnScope.() -> Unit,
    actions: @Composable ColumnScope.() -> Unit,
) {
    if (LocalWindowLayout.current.twoPanes) {
        OnboardingPanes(step, onBack) { form(); actions() }
        return
    }
    Column(
        Modifier
            .fillMaxSize()
            .background(Wrt.BgScreen)
            .imePadding()
            .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 24.dp)
    ) {
        if (step == 1) {
            LogoRow(onBack)
            Spacer(Modifier.height(16.dp))
        }
        StepProgress(step)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Spacer(Modifier.height(28.dp))
            StepHeading(step)
            Spacer(Modifier.height(20.dp))
            form()
        }
        actions()
    }
}

/** All the steps on the left, with the text of the one in hand, and its form on the [right]. */
@Composable
private fun OnboardingPanes(step: Int, onBack: (() -> Unit)? = null, right: @Composable ColumnScope.() -> Unit) {
    SetupPanes(
        top = { LogoRow(onBack) },
        left = {
            steps.forEachIndexed { i, (title, _) ->
                val done = i + 1 < step
                val current = i + 1 == step
                Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    if (done) Icon(WrtIcons.Check, null, Modifier.size(13.dp).align(Alignment.CenterVertically), tint = Wrt.AccentInk)
                    else Text("0${i + 1}", Modifier.alignByBaseline(), style = mono(11f, 600, if (current) Wrt.AccentInk else Wrt.TextDim))
                    if (current) Column(Modifier.alignByBaseline()) { StepHeading(step) }
                    else Text(stringResource(title), Modifier.alignByBaseline(), style = sans(15f, 600, if (done) Wrt.TextSecondary else Wrt.TextDim))
                }
            }
        },
        right = right,
    )
}

@Composable
private fun StepProgress(step: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("0$step", style = mono(11f, 600, Wrt.AccentInk))
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(3) { i ->
                Box(
                    Modifier
                        .weight(1f)
                        .height(2.dp)
                        .background(if (i < step) Wrt.AccentInk else Wrt.BorderCard, RoundedCornerShape(1.dp))
                )
            }
        }
        Text("/ 03", style = mono(11f, 500, Wrt.TextDim))
    }
}

@Composable
private fun StepHeading(step: Int) {
    val (title, body) = steps[step - 1]
    Text(stringResource(title), style = sans(24f, 650, letterSpacing = (-0.01).em))
    Spacer(Modifier.height(8.dp))
    Text(stringResource(body), style = sans(13f, 400, Wrt.TextSecondary, lineHeight = 20.sp))
}

@Composable
fun OnboardingConnectScreen(
    flow: OnboardingFlow,
    onFirstContact: () -> Unit,
    onConnected: () -> Unit,
    onKeyChanged: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    OnboardingScaffold(
        step = 1,
        onBack = onBack,
        form = {
            val gw = flow.gateway
            if (gw != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .border(1.dp, Wrt.AccentInk.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                        .background(Wrt.Accent.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                ) {
                    Icon(WrtIcons.RadioWaves, null, Modifier.size(20.dp), tint = Wrt.AccentInk)
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.onboarding_gateway), style = sans(12.5f, 600))
                        Text(gw, style = mono(12f, 500, Wrt.AccentInk), modifier = Modifier.padding(top = 2.dp))
                    }
                    Box(
                        Modifier
                            .background(Wrt.Accent, RoundedCornerShape(7.dp))
                            .clickable { flow.host = gw }
                            .padding(horizontal = 11.dp, vertical = 6.dp)
                    ) { Text(stringResource(R.string.onboarding_gateway_use), style = sans(11.5f, 600, Wrt.OnAccent)) }
                }
                Spacer(Modifier.height(20.dp))
            }
            // In one column the address and the password take a row each. Two panes keep the form at
            // two rows, so it stays above the keyboard.
            val twoPanes = LocalWindowLayout.current.twoPanes
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                maxItemsInEachRow = 2,
            ) {
                val long = if (twoPanes) Modifier.weight(2f) else Modifier.fillMaxWidth()
                InputBox(long, label = stringResource(R.string.onboarding_label_host), value = flow.host, onValue = { flow.host = it }, placeholder = "192.168.1.1")
                InputBox(Modifier.weight(1f), label = stringResource(R.string.onboarding_label_port), value = flow.port, onValue = { flow.port = it }, keyboard = KeyboardType.Number)
                InputBox(Modifier.weight(if (twoPanes) 1f else 2f), label = stringResource(R.string.onboarding_label_username), value = flow.username, onValue = { flow.username = it })
                InputBox(
                    long,
                    label = stringResource(R.string.common_label_password),
                    value = flow.password,
                    onValue = { flow.password = it },
                    keyboard = KeyboardType.Password,
                    isPassword = true,
                )
            }
            Text(
                // A freshly flashed OpenWrt has no root password, which is precisely when
                // someone is adding it to this app.
                stringResource(R.string.onboarding_password_hint),
                style = sans(10.5f, 400, Wrt.TextDim),
                modifier = Modifier.padding(top = 7.dp, start = 2.dp),
            )
            if (flow.error != null) {
                Spacer(Modifier.height(14.dp))
                ErrorCard(flow.error!!.resolve())
            }
            Spacer(Modifier.height(20.dp))
        },
    ) {
        PrimaryButton(
            stringResource(if (flow.busy) R.string.onboarding_connecting else R.string.onboarding_connect),
            onClick = { flow.connect(onFirstContact, onConnected, onKeyChanged) },
        )
        Spacer(Modifier.height(10.dp))
        Text(
            stringResource(R.string.onboarding_credentials_note),
            style = sans(11f, 400, Wrt.TextDim),
            modifier = Modifier.fillMaxWidth(),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

@Composable
private fun ErrorCard(message: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.Red.copy(alpha = 0.4f), RoundedCornerShape(11.dp))
            .background(Wrt.Red.copy(alpha = 0.07f), RoundedCornerShape(11.dp))
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Icon(WrtIcons.Shield, null, Modifier.size(15.dp), tint = Wrt.Red)
        Text(message, style = sans(12f, 500, Wrt.Red, lineHeight = 17.sp))
    }
}

@Composable
private fun InputBox(
    modifier: Modifier,
    label: String,
    value: String,
    onValue: (String) -> Unit,
    placeholder: String = "",
    keyboard: KeyboardType = KeyboardType.Ascii,
    isPassword: Boolean = false,
) {
    var reveal by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val requester = remember { BringIntoViewRequester() }

    // A field is scrolled into view the moment it takes focus — while the form is still full
    // height. The keyboard then rises and shrinks the viewport under it, and nothing scrolls
    // again, which left the focused field cut in half behind the Connect button. Tracking the
    // inset rather than a visible/not-visible flag re-asks all the way through the animation,
    // so the last request is the one made against the settled height.
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(focused, imeBottom) {
        if (focused) requester.bringIntoView()
    }

    // As wide as its row makes it: a long text must not ask for more and move the field to another row.
    Column(modifier.width(0.dp).bringIntoViewRequester(requester)) {
        SectionLabel(label)
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .height(44.dp)
                .border(1.dp, Wrt.BorderInput, RoundedCornerShape(10.dp))
                .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                if (value.isEmpty() && placeholder.isNotEmpty()) {
                    Text(placeholder, style = mono(13f, 500, Wrt.TextFaint))
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValue,
                    textStyle = mono(13f, 500),
                    singleLine = true,
                    cursorBrush = SolidColor(Wrt.AccentInk),
                    keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
                    visualTransformation =
                        if (isPassword && !reveal) PasswordVisualTransformation('•')
                        else VisualTransformation.None,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focused = it.isFocused },
                )
            }
            if (isPassword) {
                Icon(
                    WrtIcons.Eye,
                    stringResource(if (reveal) R.string.onboarding_cd_hide_password else R.string.onboarding_cd_show_password),
                    Modifier.size(18.dp).clickable { reveal = !reveal },
                    tint = if (reveal) Wrt.AccentInk else Wrt.TextDim,
                )
            }
        }
    }
}

@Composable
fun OnboardingFingerprintScreen(flow: OnboardingFlow, onConfirm: () -> Unit, onBack: () -> Unit) {
    val target = flow.target
    val key = flow.probed
    OnboardingScaffold(
        step = 2,
        form = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, Wrt.BorderCard, RoundedCornerShape(14.dp))
                    .background(Wrt.BgCard, RoundedCornerShape(14.dp))
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                RouterGlyph(44.dp, leds = listOf(Wrt.AccentInk, Wrt.TextTertiary))
                Text(target.host, style = sans(17f, 650), modifier = Modifier.padding(top = 12.dp))
                Text(
                    stringResource(R.string.onboarding_found_identity),
                    style = mono(11f, 500, Wrt.TextDim),
                    modifier = Modifier.padding(top = 5.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, Wrt.BorderCard, RoundedCornerShape(14.dp))
                    .background(Wrt.BgCard, RoundedCornerShape(14.dp))
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                SpecRow(stringResource(R.string.onboarding_label_host), target.host)
                SpecRow(stringResource(R.string.onboarding_label_port), target.port.toString())
                SpecRow(stringResource(R.string.onboarding_label_username), target.username)
                SpecRow(stringResource(R.string.onboarding_label_key_type), key?.type ?: "—", last = true)
            }
            Spacer(Modifier.height(12.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, Wrt.BorderCard, RoundedCornerShape(14.dp))
                    .background(Wrt.BgDeep, RoundedCornerShape(14.dp))
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                SectionLabel(stringResource(R.string.onboarding_host_key_label))
                Text(
                    key?.sha256Fingerprint ?: "—",
                    style = mono(11f, 500, Wrt.AccentInk, lineHeight = 16.5.sp),
                    modifier = Modifier.padding(top = 8.dp),
                )
                Text(
                    stringResource(R.string.onboarding_host_key_body),
                    style = sans(11.5f, 400, Wrt.TextSecondary, lineHeight = 17.sp),
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (flow.sameAddress.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    sameAddressNote(flow.sameAddress, target.host).resolve(),
                    style = sans(11.5f, 500, Wrt.AmberText, lineHeight = 17.sp),
                )
            }
            if (flow.error != null) {
                Spacer(Modifier.height(12.dp))
                ErrorCard(flow.error!!.resolve())
            }
            Spacer(Modifier.height(16.dp))
        },
    ) {
        val confirm = stringResource(if (flow.busy) R.string.onboarding_signing_in else R.string.onboarding_confirm)
        if (LocalWindowLayout.current.twoPanes) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GhostButton(stringResource(R.string.onboarding_reject), Modifier.width(IntrinsicSize.Max).height(48.dp), onClick = onBack)
                PrimaryButton(confirm, onClick = onConfirm)
            }
        } else {
            PrimaryButton(confirm, onClick = onConfirm)
            Spacer(Modifier.height(8.dp))
            GhostButton(stringResource(R.string.onboarding_reject), onClick = onBack)
        }
    }
}

/**
 * The first-contact screen's warning when a saved router already answers at this address
 * with a different key. Confirming here saves a second entry, which is right for a second
 * router on another network and wrong for the same board after a reflash — and only the
 * person holding the phone knows which this is.
 */
internal fun sameAddressNote(names: List<String>, host: String): UiText {
    val who = names.map { UiText.res(R.string.onboarding_quoted, it) }
        .reduce { a, b -> UiText.res(R.string.common_list_comma, a, b) }
    return UiText.plural(R.plurals.onboarding_same_address, names.size, who, host)
}

@Composable
private fun SpecRow(label: String, value: String, last: Boolean = false) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = mono(10.5f, 500, Wrt.TextDim))
        FlexSpacer()
        Text(value, style = mono(12f, 500))
    }
    if (!last) Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderHair))
}

@Composable
fun OnboardingSshKeyScreen(flow: OnboardingFlow, routerSummary: String?, onFinish: () -> Unit) {
    var installKey by remember { mutableStateOf(true) }
    val actions: @Composable ColumnScope.() -> Unit = {
        PrimaryButton(
            stringResource(
                when {
                    flow.busy -> R.string.onboarding_installing
                    installKey -> R.string.onboarding_install_finish
                    else -> R.string.onboarding_finish
                },
            ),
            onClick = {
                if (installKey) flow.installAppKey { ok -> if (ok) onFinish() }
                else onFinish()
            },
        )
        Spacer(Modifier.height(10.dp))
        Text(
            stringResource(R.string.onboarding_remove_later),
            style = sans(11f, 400, Wrt.TextDim),
            modifier = Modifier.fillMaxWidth(),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
    if (LocalWindowLayout.current.twoPanes) {
        OnboardingPanes(step = 3) {
            OnboardingScaffoldBody(routerSummary, installKey, onSelect = { installKey = it }, flow.error)
            actions()
        }
        return
    }
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 16.dp)) {
            StepProgress(3)
            OnboardingScaffoldBody(routerSummary, installKey, onSelect = { installKey = it }, flow.error)
        }
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 24.dp), content = actions)
    }
}

@Composable
private fun OnboardingScaffoldBody(routerSummary: String?, installKey: Boolean, onSelect: (Boolean) -> Unit, error: UiText?) {
    Column {
        if (routerSummary != null) {
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, Wrt.AccentInk.copy(alpha = 0.35f), RoundedCornerShape(11.dp))
                    .background(Wrt.Accent.copy(alpha = 0.06f), RoundedCornerShape(11.dp))
                    .padding(horizontal = 13.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Box(Modifier.size(7.dp).background(Wrt.AccentInk, CircleShape))
                Text(stringResource(R.string.onboarding_connected, routerSummary), style = mono(10.5f, 500, Wrt.AccentInk), lineHeight = 15.sp)
            }
        }
        Spacer(Modifier.height(24.dp))
        if (!LocalWindowLayout.current.twoPanes) {
            StepHeading(3)
            Spacer(Modifier.height(22.dp))
        }
        KeyOption(
            selected = installKey,
            title = stringResource(R.string.onboarding_option_key),
            tag = stringResource(R.string.onboarding_tag_recommended),
            body = stringResource(R.string.onboarding_option_key_body),
            onClick = { onSelect(true) },
        )
        Spacer(Modifier.height(10.dp))
        KeyOption(
            selected = !installKey,
            title = stringResource(R.string.onboarding_option_password),
            tag = null,
            body = stringResource(R.string.onboarding_option_password_body),
            onClick = { onSelect(false) },
        )
        Spacer(Modifier.height(22.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(12.dp))
                .background(Wrt.BgDeep, RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("$", style = mono(11f, 500, Wrt.Green))
            Text("tee -a /etc/dropbear/authorized_keys", style = mono(11f, 500, Wrt.TextSecondary), modifier = Modifier.weight(1f)) // i18n-keep: the command it runs
            Text(stringResource(R.string.onboarding_view_command), style = sans(11f, 600, Wrt.AccentInk))
        }
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.onboarding_commands_note),
            style = sans(10.5f, 400, Wrt.TextDim),
            modifier = Modifier.padding(start = 2.dp),
        )
        Spacer(Modifier.height(24.dp))
        if (error != null) {
            ErrorCard(error.resolve())
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun KeyOption(selected: Boolean, title: String, tag: String?, body: String, onClick: () -> Unit) {
    val borderColor = if (selected) Wrt.AccentInk.copy(alpha = 0.55f) else Wrt.BorderCard
    val bg = if (selected) Wrt.Accent.copy(alpha = 0.06f) else Wrt.BgCard
    Row(
        Modifier
            .fillMaxWidth()
            .border(if (selected) 1.5.dp else 1.dp, borderColor, RoundedCornerShape(14.dp))
            .background(bg, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .padding(top = 1.dp)
                .size(18.dp)
                .border(1.5.dp, if (selected) Wrt.AccentInk else Wrt.DotOff, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Box(Modifier.size(9.dp).background(Wrt.AccentInk, CircleShape))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = sans(14f, 650))
                if (tag != null) MonoTag(tag, color = Wrt.AccentInk, border = Wrt.AccentInk.copy(alpha = 0.5f), size = 8.5f)
            }
            Text(body, style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 18.sp), modifier = Modifier.padding(top = 5.dp))
        }
    }
}
