package com.vivekkaushik.wrtpulse.ui.screens

import androidx.activity.compose.BackHandler
import com.vivekkaushik.wrtpulse.ui.HoldButton
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.data.JoinStep
import com.vivekkaushik.wrtpulse.data.MeshJoin
import com.vivekkaushik.wrtpulse.data.NodeSetup
import com.vivekkaushik.wrtpulse.db.RouterEntity
import com.vivekkaushik.wrtpulse.ops.Backhaul
import com.vivekkaushik.wrtpulse.ops.CaseSocket
import com.vivekkaushik.wrtpulse.ops.MeshOps
import com.vivekkaushik.wrtpulse.ops.SocketRole
import com.vivekkaushik.wrtpulse.ui.FilterChip
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.resolve

// ---------------------------------------------------------------------------
// Add a node — one instruction per screen
// ---------------------------------------------------------------------------

private enum class AddStep { Cable1, Cable2, Finding, Password, Review, Progress, Done }

/**
 * The cable-first guide on the primary's side, as a stepper: a large illustration, one
 * headline, one line of help, one button pinned at the bottom. The primary holds a LAN socket
 * apart, the user runs a cable, the primary finds the new router and signs in over the cable,
 * and the join runs through that hop — this phone never leaves the primary's Wi-Fi.
 */
@Composable
fun AddNodeScreen(hooks: MeshHooks, onBack: () -> Unit, onDone: () -> Unit) {
    val primary = hooks.current
    val store = hooks.store
    val scope = rememberCoroutineScope()
    val setup = remember { hooks.newSetup() }
    var join by remember { mutableStateOf<MeshJoin?>(null) }
    var step by remember { mutableStateOf(AddStep.Cable1) }
    var signing by remember { mutableStateOf(false) }
    var signInError by remember { mutableStateOf<UiText?>(null) }
    var wiping by remember { mutableStateOf(false) }
    var showSaved by remember { mutableStateOf(false) }
    val reduced = rememberReducedMotion()

    LaunchedEffect(setup) { setup?.run() }
    // Leaving before the join has the socket: give it back now rather than in twenty minutes.
    // Once a join is writing, the socket is its to return (the join's beforeFollow does it).
    DisposableEffect(setup) {
        onDispose {
            val j = join
            // Then a fresh read, so the Mesh page underneath stops showing the socket as held.
            if (setup != null && (j == null || (!j.applying && !j.done))) CoroutineScope(Dispatchers.IO).launch {
                setup.release()
                runCatching { store?.load() }
            }
        }
    }
    DisposableEffect(join) {
        val j = join
        onDispose { if (j != null) CoroutineScope(Dispatchers.IO).launch { j.close() } }
    }

    // The primary notices the cable on its own; the cable screens step aside when it does.
    val phase = setup?.phase
    LaunchedEffect(phase) {
        if ((step == AddStep.Cable1 || step == AddStep.Cable2) &&
            phase in setOf(NodeSetup.Phase.Finding, NodeSetup.Phase.Found, NodeSetup.Phase.Connecting, NodeSetup.Phase.Ready)
        ) step = AddStep.Finding
    }
    val j = join
    LaunchedEffect(j?.done) { if (j?.done == true) step = AddStep.Done }
    if (step == AddStep.Done && j != null && j.backhaul == Backhaul.Wireless) {
        LaunchedEffect(j) { while (true) { j.checkLink(); delay(5_000) } }
    }


    fun back() {
        when (step) {
            AddStep.Cable1 -> onBack()
            AddStep.Cable2 -> step = AddStep.Cable1
            AddStep.Finding -> step = AddStep.Cable2
            AddStep.Password -> step = AddStep.Finding
            AddStep.Review -> step = AddStep.Password
            AddStep.Progress -> if (j?.applying != true) step = AddStep.Review
            AddStep.Done -> onDone()
        }
    }
    BackHandler { back() }

    fun retryDiscovery() {
        if (setup == null) return
        scope.launch { setup.release(); setup.run() }
        step = AddStep.Cable1
    }

    fun signIn() {
        if (signing || setup == null || store == null) return
        if (join != null) { step = AddStep.Review; return }
        scope.launch {
            signing = true
            signInError = null
            val session = setup.connect()
            if (session != null) {
                // The guest and IoT trunks on this router, before the node is told to use them.
                runCatching { store.ensureTrunks() }
                val nj = hooks.newJoinVia(setup)
                if (nj != null) {
                    nj.beforeFollow = { setup.release(keepCable = true) }
                    runCatching { nj.load() }
                    join = nj
                    step = AddStep.Review
                } else {
                    signInError = UiText.res(R.string.addnode_error_start)
                }
            } else {
                // A failsafe answer has a page of its own; its error isn't repeated under it.
                signInError = if (setup.failsafe) null else setup.error
            }
            signing = false
        }
    }

    val primaryName = primary?.name ?: stringResource(R.string.addnode_this_router)
    val candidates = hooks.saved.filter { primary != null && it.identity != primary.identity && !it.isMeshNode }
    val model = setup?.board?.model?.ifBlank { null }
    val socket = setup?.portLabel?.resolve() ?: "?"
    val newRouter = stringResource(R.string.addnode_new_router)
    val setupError = setup?.error?.resolve()
    // The primary's real sockets, the held one marked from the setup's own reading. The Mesh
    // page's read is cancelled when this screen replaces it, so the wizard reads for itself.
    LaunchedEffect(store) { if (store != null && !store.loaded) runCatching { store.load() } }
    val sockets = store?.caseSockets(setup?.port).orEmpty()

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
            // Top bar: an X, because the guide is a modal flow rather than a page in a stack.
            Row(
                Modifier.fillMaxWidth().height(52.dp).background(Wrt.BgBar).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(WrtIcons.Close, stringResource(R.string.common_close), Modifier.size(22.dp).clickable { onBack() }, tint = Wrt.TextPrimary)
                Text(stringResource(R.string.addnode_title), style = sans(16f, 650), modifier = Modifier.weight(1f))
                primary?.let { MonoTag(it.name, size = 10.5f) }
            }
            // Progress: five segments and the step label.
            val idx = when (step) {
                AddStep.Cable1 -> 1; AddStep.Cable2 -> 2; AddStep.Finding -> 3; AddStep.Password -> 4; else -> 5
            }
            Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    (1..5).forEach { i ->
                        val c by animateColorAsState(if (i <= idx) Wrt.AccentInk else Wrt.ProgressTrack, tween(300), label = "seg$i") // i18n-keep: animation label
                        Box(Modifier.weight(1f).height(3.dp).background(c, RoundedCornerShape(2.dp)))
                    }
                }
                Text(
                    when (step) {
                        AddStep.Progress -> stringResource(R.string.addnode_stage_joining)
                        AddStep.Done -> stringResource(R.string.addnode_stage_done)
                        else -> stringResource(R.string.addnode_stage_step, idx, 5)
                    },
                    style = mono(10f, 500, Wrt.TextDim, letterSpacing = 1.sp),
                )
            }

            if (primary == null || store == null || setup == null) {
                Text(stringResource(R.string.addnode_not_connected), style = sans(12f, 400, Wrt.TextDim), modifier = Modifier.padding(14.dp))
                return@Column
            }

            AnimatedContent(
                targetState = step,
                modifier = Modifier.weight(1f),
                transitionSpec = {
                    if (reduced) fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                    else (slideInHorizontally(tween(250, easing = FastOutSlowInEasing)) { it / 8 } + fadeIn(tween(250))) togetherWith fadeOut(tween(120))
                },
                label = "addStep", // i18n-keep: animation label
            ) { s ->
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    when (s) {
                        AddStep.Cable1 -> {
                            HeroWell { BigRouter(primaryName, isPrimary = true, sockets = sockets, socketLabel = socket, reduced = reduced) }
                            Headline(
                                stringResource(R.string.addnode_cable1_title, socket, primaryName),
                                stringResource(R.string.addnode_cable1_body),
                            )
                        }
                        AddStep.Cable2 -> {
                            HeroWell { BigRouter(newRouter, isPrimary = false, sockets = emptyList(), socketLabel = socket, reduced = reduced) }
                            Headline(
                                stringResource(R.string.addnode_cable2_title),
                                stringResource(R.string.addnode_cable2_body),
                            )
                        }
                        AddStep.Finding -> {
                            val found = phase == NodeSetup.Phase.Found || phase == NodeSetup.Phase.Connecting || phase == NodeSetup.Phase.Ready
                            HeroWell {
                                RouterPair(
                                    if (found) PairPhase.Found else PairPhase.Finding,
                                    primaryName, model ?: newRouter, sockets, socket, reduced, newRouter,
                                )
                            }
                            when {
                                phase == NodeSetup.Phase.Failed -> Headline(
                                    stringResource(R.string.addnode_find_failed),
                                    setupError ?: stringResource(R.string.addnode_find_failed_body, socket),
                                )
                                found -> Headline(
                                    if (model != null) stringResource(R.string.addnode_found_model, model) else stringResource(R.string.addnode_found),
                                    stringResource(R.string.addnode_found_body, socket),
                                )
                                phase == NodeSetup.Phase.Finding -> Headline(
                                    stringResource(R.string.addnode_finding),
                                    stringResource(R.string.addnode_finding_body, primaryName, socket),
                                )
                                else -> Headline(stringResource(R.string.addnode_waiting), stringResource(R.string.addnode_waiting_body, socket))
                            }
                            if (setup.candidates.size > 1) {
                                Note(pluralStringResource(R.plurals.addnode_candidates, setup.candidates.size, setup.candidates.size), Wrt.Amber)
                            }
                        }
                        AddStep.Password -> {
                            val refused = phase == NodeSetup.Phase.Failed
                            HeroWell {
                                RouterPair(
                                    if (signing || wiping) PairPhase.Signing else if (refused) PairPhase.Failed else PairPhase.Found,
                                    primaryName, model ?: newRouter, sockets, socket, reduced, newRouter,
                                )
                            }
                            if (setup.failsafe) {
                                Headline(stringResource(R.string.addnode_failsafe_title), stringResource(R.string.addnode_failsafe_body))
                                Note(stringResource(R.string.addnode_failsafe_note, primaryName), Wrt.Amber)
                                signInError?.let { Text(it.resolve(), style = mono(11f, 500, Wrt.Red)) }
                            } else {
                                Headline(stringResource(R.string.addnode_password_title), stringResource(R.string.addnode_password_body, primaryName))
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(stringResource(R.string.addnode_password_label), style = mono(10f, 500, Wrt.TextDim, letterSpacing = 1.sp))
                                    FormTextField(setup.password, { setup.password = it }, password = true, masked = true)
                                    signInError?.let { Text(it.resolve(), style = mono(11f, 500, Wrt.Red)) }
                                }
                            }
                        }
                        AddStep.Review -> {
                            val jj = join
                            if (jj == null) Headline(stringResource(R.string.addnode_ready), stringResource(R.string.addnode_reading))
                            else ReviewBody(jj, primaryName, socket)
                        }
                        AddStep.Progress -> {
                            val jj = join
                            val failed = jj != null && !jj.applying && !jj.done && jj.error != null
                            if (failed) {
                                Headline(
                                    stringResource(R.string.addnode_failed),
                                    if (jj!!.rolledBack) stringResource(R.string.addnode_failed_rolled_back, primaryName, jj.name)
                                    else jj.error?.resolve() ?: stringResource(R.string.addnode_failed_stopped),
                                )
                            } else {
                                Headline(stringResource(R.string.addnode_joining), stringResource(R.string.addnode_joining_body, primaryName))
                            }
                            if (jj != null) ProgressList(jj.steps, reduced)
                        }
                        AddStep.Done -> {
                            val jj = join
                            val wired = jj?.backhaul != Backhaul.Wireless
                            HeroWell(height = 92.dp) {
                                MeshTopology(
                                    primaryName,
                                    listOf(TopoNode(jj?.name ?: stringResource(R.string.addnode_node), wired, true, jj?.linkSignalDbm, TopoSync.Ok)),
                                    pushing = false, height = 92.dp,
                                )
                            }
                            Headline(
                                if (jj != null) stringResource(R.string.addnode_done_title, jj.name, primaryName)
                                else stringResource(R.string.addnode_done_title_unnamed, primaryName),
                                if (wired) stringResource(R.string.addnode_done_wired)
                                else stringResource(R.string.addnode_done_wireless, primaryName),
                            )
                        }
                    }
                }
            }

            // Pinned footer: the one status line and the one button.
            val status: Triple<String, Color, Boolean>? = when (step) {
                AddStep.Cable1, AddStep.Cable2 -> when (phase) {
                    NodeSetup.Phase.Isolating -> Triple(stringResource(R.string.addnode_status_isolating), Wrt.AccentInk, true)
                    NodeSetup.Phase.Failed -> Triple(setupError ?: stringResource(R.string.addnode_status_failed), Wrt.Red, false)
                    else -> Triple(stringResource(R.string.addnode_status_held, socket), Wrt.TextDim, true)
                }
                AddStep.Finding -> when (phase) {
                    NodeSetup.Phase.Found, NodeSetup.Phase.Connecting, NodeSetup.Phase.Ready ->
                        Triple(stringResource(R.string.addnode_status_answers, socket), Wrt.Green, false)
                    NodeSetup.Phase.Finding -> Triple(stringResource(R.string.addnode_status_finding, socket), Wrt.AccentInk, true)
                    NodeSetup.Phase.Failed -> Triple(setupError ?: stringResource(R.string.addnode_status_failed), Wrt.Red, false)
                    else -> Triple(stringResource(R.string.addnode_status_held, socket), Wrt.TextDim, true)
                }
                AddStep.Password -> when {
                    wiping -> Triple(stringResource(R.string.addnode_status_resetting, primaryName), Wrt.AccentInk, true)
                    signing -> Triple(stringResource(R.string.addnode_status_signing, primaryName), Wrt.AccentInk, true)
                    setup.failsafe -> Triple(stringResource(R.string.addnode_status_failsafe), Wrt.Amber, false)
                    phase == NodeSetup.Phase.Failed ->
                        Triple(setupError?.removeSuffix(".") ?: stringResource(R.string.addnode_status_sign_in_failed), Wrt.Red, false)
                    model != null -> Triple(stringResource(R.string.addnode_status_reached_model, model, socket), Wrt.Green, false)
                    else -> Triple(stringResource(R.string.addnode_status_reached, socket), Wrt.Green, false)
                }
                AddStep.Done -> {
                    val jj = join
                    val address = jj?.newAddress.toString()
                    when {
                        jj == null -> null
                        jj.backhaul != Backhaul.Wireless -> Triple(stringResource(R.string.addnode_status_wired, address), Wrt.Green, false)
                        !jj.linkChecked -> Triple(stringResource(R.string.addnode_status_checking, address), Wrt.TextDim, true)
                        jj.linkSignalDbm == null -> Triple(stringResource(R.string.addnode_status_no_peer, address), Wrt.Amber, true)
                        jj.linkSignalDbm!! < -75 ->
                            Triple(stringResource(R.string.addnode_status_weak, address, jj.linkSignalDbm!!), Wrt.Amber, false)
                        else -> Triple(stringResource(R.string.addnode_status_signal, address, jj.linkSignalDbm!!), Wrt.Green, false)
                    }
                }
                else -> null
            }
            val found = phase == NodeSetup.Phase.Found || phase == NodeSetup.Phase.Connecting || phase == NodeSetup.Phase.Ready
            val plan = if (step == AddStep.Review) join?.plan() else null
            val joinFailed = step == AddStep.Progress && join?.let { !it.applying && !it.done && it.error != null } == true
            val (primaryLabel, primaryEnabled, primaryColor, primaryHold, primaryGo) = when (step) {
                AddStep.Cable1 -> FooterAction(stringResource(R.string.addnode_next), phase != NodeSetup.Phase.Failed, Wrt.Accent) { step = AddStep.Cable2 }
                AddStep.Cable2 -> FooterAction(stringResource(R.string.addnode_plugged_in), true, Wrt.Accent) { step = AddStep.Finding }
                AddStep.Finding ->
                    if (phase == NodeSetup.Phase.Failed) FooterAction(stringResource(R.string.addnode_try_again), true, Wrt.AmberFill) { retryDiscovery() }
                    else FooterAction(stringResource(R.string.common_continue), found, Wrt.Accent) { step = AddStep.Password }
                AddStep.Password ->
                    if (setup.failsafe) FooterAction(
                        stringResource(if (wiping) R.string.addnode_resetting else R.string.addnode_reset),
                        !wiping, Wrt.Red, hold = stringResource(R.string.addnode_reset_hold),
                    ) {
                        scope.launch {
                            wiping = true
                            if (setup.wipeAndReboot()) { step = AddStep.Finding; setup.run() }
                            wiping = false
                        }
                    }
                    else FooterAction(stringResource(if (signing) R.string.addnode_signing_in else R.string.addnode_sign_in), !signing, Wrt.Accent) { signIn() }
                AddStep.Review -> FooterAction(
                    stringResource(R.string.addnode_join), plan != null && plan.problems.isEmpty(), Wrt.Accent,
                ) {
                    val jj = join ?: return@FooterAction
                    step = AddStep.Progress
                    scope.launch { jj.apply { outcome -> hooks.persistVia(setup, jj, outcome) } }
                }
                AddStep.Progress ->
                    if (joinFailed) FooterAction(stringResource(R.string.addnode_try_again), true, Wrt.AmberFill) { step = AddStep.Review }
                    else FooterAction(stringResource(R.string.addnode_joining), false, Wrt.Accent) {}
                AddStep.Done -> FooterAction(
                    join?.name?.let { stringResource(R.string.addnode_open_named, it) } ?: stringResource(R.string.addnode_open_node),
                    true, Wrt.Accent,
                ) {
                    val row = hooks.saved.firstOrNull { it.identity == setup.identity }
                    if (row != null) hooks.onOpenRouter(row) else onDone()
                }
            }
            val back = stringResource(R.string.common_back)
            val toMesh = stringResource(R.string.addnode_back_to_mesh)
            val ghost: Pair<String, () -> Unit>? = when (step) {
                AddStep.Cable1 -> if (candidates.isNotEmpty()) stringResource(R.string.addnode_join_saved) to { showSaved = true } else null
                AddStep.Cable2 -> back to { step = AddStep.Cable1 }
                AddStep.Finding ->
                    if (phase == NodeSetup.Phase.Failed) back to { step = AddStep.Cable2 }
                    else if (found) stringResource(R.string.addnode_wrong_router) to { retryDiscovery() }
                    else back to { step = AddStep.Cable2 }
                AddStep.Password -> back to { step = AddStep.Finding }
                AddStep.Review -> back to { step = AddStep.Password }
                AddStep.Progress -> if (joinFailed) toMesh to { onBack() } else null
                AddStep.Done -> toMesh to { onDone() }
            }
            Column(
                Modifier.fillMaxWidth().background(Wrt.BgScreen).padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderRow).offset(y = (-12).dp))
                status?.let { (text, tone, pulse) ->
                    Row(Modifier.height(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusDot(tone, 8.dp, pulse = pulse && !reduced, periodMs = 1600)
                        Text(text, style = mono(11f, 500, tone), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (primaryHold != null) {
                    HoldButton(primaryLabel, primaryHold, Modifier.fillMaxWidth(), danger = true, enabled = primaryEnabled, height = 48.dp) { primaryGo() }
                } else {
                    PrimaryButton(primaryLabel, Modifier.alpha(if (primaryEnabled) 1f else 0.4f), color = primaryColor) { if (primaryEnabled) primaryGo() }
                }
                ghost?.let { (label, go) -> GhostButton(label, onClick = go) }
            }
        }
        SheetHost(visible = showSaved, onDismiss = { showSaved = false }) {
            Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 6.dp, bottom = 18.dp)) {
                Text(stringResource(R.string.addnode_saved_title), style = sans(16f, 650))
                Text(
                    stringResource(R.string.addnode_saved_body, primaryName),
                    style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 18.sp), modifier = Modifier.padding(top = 8.dp),
                )
                candidates.forEach { r ->
                    Row(
                        Modifier.fillMaxWidth().padding(top = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(r.name, style = sans(13f, 600), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOf(r.host, r.model).filter { it.isNotBlank() }.joinToString(" · "), style = mono(10.5f, 500, Wrt.TextDim), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        GhostButton(stringResource(R.string.addnode_connect_join), Modifier.width(132.dp), border = Wrt.AccentInk.copy(alpha = 0.5f), textColor = Wrt.AccentInk) {
                            primary?.let { hooks.onConnectToJoin(r, it) }
                        }
                    }
                }
            }
        }
    }
}

/** [hold] set makes the footer a hold-to-confirm rather than a tap, with that as its held label. */
private data class FooterAction(val label: String, val enabled: Boolean, val color: Color, val hold: String? = null, val go: () -> Unit)

@Composable
private fun HeroWell(height: androidx.compose.ui.unit.Dp? = null, content: @Composable () -> Unit) {
    Box(
        Modifier.fillMaxWidth().then(if (height != null) Modifier.height(height) else Modifier).clip(RoundedCornerShape(14.dp)).background(Wrt.BgDeep),
        contentAlignment = Alignment.TopCenter,
    ) {
        // The drawings fill their width at a fixed aspect ratio, drawn for a phone. On a
        // foldable's inner screen that width is 630 dp and the router grew 430 dp tall,
        // pushing the headline off the first screen; the well still spans the page, the
        // drawing inside it stops at the phone's width and sits centred.
        Box(Modifier.widthIn(max = HeroDrawingMaxWidth).fillMaxWidth()) { content() }
    }
}

/** A phone's content width: what every hero drawing was drawn for. */
private val HeroDrawingMaxWidth = 340.dp

@Composable
private fun Headline(title: String, sub: String) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = sans(22f, 650, lineHeight = 28.sp))
        Text(sub, style = sans(13f, 400, Wrt.TextSecondary, lineHeight = 19.sp))
    }
}

@Composable
private fun Note(text: String, tone: Color) {
    Text(text, style = sans(11f, 400, tone, lineHeight = 16.sp))
}

@Composable
private fun ReviewBody(join: MeshJoin, primaryName: String, socket: String) {
    val plan = join.plan()
    val p = join.profile
    Headline(
        stringResource(R.string.addnode_ready),
        if (join.name.isBlank()) stringResource(R.string.addnode_ready_body_unnamed, primaryName)
        else stringResource(R.string.addnode_ready_body, join.name, primaryName),
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.mesh_join_field_name), style = mono(10f, 500, Wrt.TextDim, letterSpacing = 1.sp))
        FormTextField(join.name, { join.name = it })
        Text(stringResource(R.string.mesh_join_hostname, MeshOps.hostnameOf(join.name)), style = mono(10f, 500, Wrt.TextDim))
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.mesh_join_field_backhaul), style = mono(10f, 500, Wrt.TextDim, letterSpacing = 1.sp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Backhaul.entries.forEach { b -> FilterChip(stringResource(b.label), selected = join.backhaul == b) { join.backhaul = b } }
        }
        Note(
            when (join.backhaul) {
                Backhaul.Wired -> stringResource(R.string.addnode_backhaul_wired)
                Backhaul.Wireless -> if (p.wirelessReady) stringResource(R.string.addnode_backhaul_wireless, p.meshId.orEmpty(), p.meshBand.orEmpty(), primaryName)
                else stringResource(R.string.addnode_backhaul_no_link, primaryName)
            },
            if (join.backhaul == Backhaul.Wireless && !p.wirelessReady) Wrt.Amber else Wrt.TextDim,
        )
    }
    val bands = join.state?.radios?.map { it.band }?.toSet().orEmpty()
    val copied = p.ssids.count { it.band in bands } + p.extras.sumOf { x -> x.ssids.count { it.band in bands } }
    Column(
        Modifier.fillMaxWidth().border(1.dp, Wrt.BorderCard, RoundedCornerShape(14.dp)).background(Wrt.BgCard, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 4.dp),
    ) {
        ReviewRow(stringResource(R.string.mesh_review_address), plan?.address ?: "…", first = true)
        ReviewRow(
            stringResource(R.string.addnode_review_wifi),
            if (join.loaded) pluralStringResource(R.plurals.addnode_review_ssids, copied, copied) else "…",
        )
        ReviewRow(stringResource(R.string.mesh_review_backhaul), "${stringResource(join.backhaul.inline)} · $socket")
        plan?.swap?.let { ReviewRow(stringResource(R.string.mesh_review_package), it.install) }
        ReviewRow(stringResource(R.string.addnode_review_backup), stringResource(R.string.addnode_review_backup_value))
    }
    Note(
        if (join.name.isBlank()) stringResource(R.string.addnode_review_note_unnamed, primaryName, MeshOps.ROLLBACK_SECONDS)
        else stringResource(R.string.addnode_review_note, join.name, primaryName, MeshOps.ROLLBACK_SECONDS),
        Wrt.TextDim,
    )
    plan?.problems?.forEach { Note(it.resolve(), Wrt.Red) }
    join.error?.let { Note(it.resolve(), Wrt.Red) }
}

@Composable
private fun ReviewRow(label: String, value: String, first: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().then(if (first) Modifier else Modifier.rowTopLine()).padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = mono(12f, 400, Wrt.TextDim))
        Text(value, style = mono(12f, 400, Wrt.TextPrimary), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun Modifier.rowTopLine(): Modifier = drawBehind {
    drawLine(Wrt.BorderRow, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx())
}

// ---------------------------------------------------------------------------
// The join's progress: a ticked list with one spinner that walks down it
// ---------------------------------------------------------------------------

@Composable
private fun ProgressList(steps: List<JoinStep>, reduced: Boolean) {
    val running = steps.indexOfFirst { it.state == JoinStep.State.Running }
    val rowH = 46.dp
    Box(Modifier.fillMaxWidth()) {
        Column {
            steps.forEach { s ->
                Row(Modifier.fillMaxWidth().height(rowH).padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                        when (s.state) {
                            JoinStep.State.Pending, JoinStep.State.Running -> Box(Modifier.size(14.dp).border(1.5.dp, Wrt.DotOff, RoundedCornerShape(50)))
                            JoinStep.State.Done -> Tick(reduced)
                            JoinStep.State.Failed -> Icon(WrtIcons.Close, null, Modifier.size(16.dp), tint = Wrt.Red)
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(s.label.resolve(), style = sans(12.5f, 400, if (s.state == JoinStep.State.Pending) Wrt.TextDim else Wrt.TextPrimary), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val said = s.detail?.resolve() ?: s.archiveDetail
                        val detail = when (s.state) {
                            JoinStep.State.Running -> said ?: stringResource(R.string.addnode_step_running)
                            JoinStep.State.Done, JoinStep.State.Failed -> said
                            JoinStep.State.Pending -> null
                        }
                        detail?.let { Text(it, style = mono(10.5f, 400, if (s.state == JoinStep.State.Failed) Wrt.Red else Wrt.TextDim), maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }
        if (running >= 0) {
            val top by animateDpAsState(rowH * running + 2.dp, tween(300, easing = FastOutSlowInEasing), label = "spinnerTop") // i18n-keep: animation label
            Box(Modifier.offset(y = top).size(20.dp), contentAlignment = Alignment.Center) { Spinner(reduced) }
        }
    }
}

@Composable
private fun Spinner(reduced: Boolean) {
    val rot by rememberInfiniteTransition(label = "spin").animateFloat( // i18n-keep: animation label
        0f, 360f, infiniteRepeatable(tween(1000, easing = LinearEasing), RepeatMode.Restart), label = "spinRot", // i18n-keep: animation label
    )
    Canvas(Modifier.size(14.dp)) {
        val w = 1.5.dp.toPx()
        drawCircle(Wrt.BorderHair, style = Stroke(w))
        drawArc(Wrt.AccentInk, if (reduced) -90f else rot - 90f, 90f, false, style = Stroke(w, cap = StrokeCap.Round))
    }
}

/** A tick that draws itself in over 250 ms the first time it appears. */
@Composable
private fun Tick(reduced: Boolean) {
    val progress = remember { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(Unit) { if (!reduced) progress.animateTo(1f, tween(250, easing = FastOutSlowInEasing)) }
    Canvas(Modifier.size(20.dp)) {
        val u = size.width / 24f
        val path = Path().apply { moveTo(5f * u, 12.5f * u); lineTo(9.5f * u, 17f * u); lineTo(19f * u, 7f * u) }
        val m = PathMeasure().apply { setPath(path, false) }
        val seg = Path()
        m.getSegment(0f, m.length * progress.value, seg, true)
        drawPath(seg, Wrt.Green, style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

// ---------------------------------------------------------------------------
// Illustrations
// ---------------------------------------------------------------------------

/** Which of the four LAN sockets a label like `lan2` or `port 3` names, on the stock drawing. */
internal fun heldSocketIndex(label: String): Int =
    Regex("(\\d+)").find(label)?.value?.toIntOrNull()?.coerceIn(1, 4) ?: 2 // i18n-keep: regex

/** The router nobody has read yet: one WAN and four LANs, as the design drew it. */
internal fun stockSockets(): List<CaseSocket> =
    listOf(CaseSocket("wan", UiText.verbatim("WAN"), SocketRole.Wan)) + // i18n-keep: interface names on the case
        (1..4).map { CaseSocket("lan$it", UiText.verbatim("lan$it"), SocketRole.Lan) } // i18n-keep: interface names on the case

/**
 * The socket the plug goes into. On a real socket list it is the held one; on the stock
 * drawing the number in the label picks it, as it always did. Never off the end.
 */
internal fun targetIndex(sockets: List<CaseSocket>, socketLabel: String, isPrimary: Boolean): Int {
    val held = sockets.indexOfFirst { it.role == SocketRole.Held }
    if (held >= 0) return held
    if (!isPrimary) return sockets.indexOfFirst { it.role == SocketRole.Lan }.coerceAtLeast(0)
    return heldSocketIndex(socketLabel).coerceIn(0, (sockets.size - 1).coerceAtLeast(0))
}

/**
 * One router, side-on and zoomed in on its socket row, so WAN vs LAN is unmistakable. On the
 * primary the held socket is the one lit; on the new router any LAN socket will do and the
 * WAN socket carries a red cross. A plug seats itself into the target socket on a loop.
 */
@Composable
private fun BigRouter(name: String, isPrimary: Boolean, sockets: List<CaseSocket>, socketLabel: String, reduced: Boolean) {
    val measurer = rememberTextMeasurer()
    // The primary is drawn as it is. The new router is one nobody has read yet, so it is
    // always the stock one: how many sockets it has is not known until it has signed in.
    val socks = if (isPrimary) sockets.ifEmpty { stockSockets() } else stockSockets()
    val loop = rememberInfiniteTransition(label = "bigRouter") // i18n-keep: animation label
    val t by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart), label = "plug") // i18n-keep: animation label
    val breathe by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart), label = "breathe") // i18n-keep: animation label
    val target = targetIndex(socks, socketLabel, isPrimary)
    val labelStyle = mono(10f, 500, Wrt.TextDim)
    // Resolved here: the drawing below runs outside composition.
    val socketLabels = socks.map { it.label.resolve() }
    val callout = if (isPrimary) stringResource(R.string.addnode_socket_held, socketLabel) else stringResource(R.string.addnode_socket_any)
    Canvas(Modifier.fillMaxWidth().aspectRatio(320f / 220f)) {
        val u = size.width / 320f
        val stroke = 1.5.dp.toPx()
        val bx = 20f; val by = 36f; val bw = 280f; val bh = 100f
        val n = socks.size
        // Two sockets sit at the stock size; a switch with eight shrinks them to fit the case.
        val gap = 12f; val sh = 28f; val sy = 84f
        val sw = minOf(36f, (bw - 40f - gap * (n - 1)) / n)
        val sx0 = bx + (bw - (n * sw + (n - 1) * gap)) / 2f
        fun sx(i: Int) = sx0 + i * (sw + gap)
        val tx = sx(target) + sw / 2f
        // body
        drawRoundRect(Wrt.TextSecondary, Offset(bx * u, by * u), Size(bw * u, bh * u), CornerRadius(10f * u), style = Stroke(stroke))
        drawCircle(if (isPrimary) Wrt.Green else Wrt.DotOff, 3f * u, Offset((bx + bw - 16f) * u, (by + 14f) * u))
        text(measurer, name, (bx + 2f) * u, (by + bh + 18f) * u, mono(11f, 500, Wrt.TextSecondary), centered = false)
        // sockets
        val breathing = 0.5f + 0.5f * (0.5f - 0.5f * cos(2.0 * PI * breathe).toFloat())
        socks.forEachIndexed { i, s ->
            val x = sx(i)
            val wan = s.role == SocketRole.Wan
            val tgt = i == target
            val free = s.role == SocketRole.Free
            val col = if (wan) Wrt.Blue else if (tgt) Wrt.AccentInk else if (isPrimary) Wrt.TextSecondary else Wrt.AccentInk
            val op = when {
                wan -> if (isPrimary) 0.6f else 0.9f
                tgt -> if (reduced) 1f else breathing
                free -> 0.25f
                isPrimary -> 0.4f
                else -> 0.55f
            }
            val c = col.copy(alpha = op)
            // The notch and the contact line are drawn at the socket's own width.
            val nx = x + sw / 3f; val nw = sw / 3f
            val lx0 = x + sw * 0.22f; val lx1 = x + sw * 0.78f
            drawRoundRect(c, Offset(x * u, sy * u), Size(sw * u, sh * u), CornerRadius(4f * u), style = Stroke(stroke))
            drawRect(Wrt.BgDeep, Offset(nx * u, sy * u), Size(nw * u, 5f * u))
            drawRect(c, Offset(nx * u, sy * u), Size(nw * u, 5f * u), style = Stroke(1.3.dp.toPx()))
            drawLine(c.copy(alpha = op * 0.6f), Offset(lx0 * u, (sy + 20f) * u), Offset(lx1 * u, (sy + 20f) * u), 1.dp.toPx())
            if (!tgt) {
                val label = if (wan) "WAN" else if (isPrimary) socketLabels[i] else "LAN" // i18n-keep: socket names printed on routers
                text(measurer, label, (x + sw / 2f) * u, (sy + sh + 14f) * u, labelStyle.copy(color = if (wan) Wrt.Blue else Wrt.TextDim))
            }
            if (wan && !isPrimary) {
                drawLine(Wrt.Red, Offset(lx0 * u, (sy + 6f) * u), Offset(lx1 * u, (sy + 22f) * u), stroke, StrokeCap.Round)
                drawLine(Wrt.Red, Offset(lx1 * u, (sy + 6f) * u), Offset(lx0 * u, (sy + 22f) * u), stroke, StrokeCap.Round)
            }
        }
        // callout over the target socket
        val cb = Path().apply {
            moveTo((sx(target) - 2f) * u, (sy - 6f) * u); lineTo((sx(target) - 2f) * u, (sy - 9f) * u)
            lineTo((sx(target) + sw + 2f) * u, (sy - 9f) * u); lineTo((sx(target) + sw + 2f) * u, (sy - 6f) * u)
        }
        drawPath(cb, Wrt.AccentInk, style = Stroke(1.dp.toPx()))
        text(measurer, callout, tx * u, (sy - 14f) * u, labelStyle.copy(color = Wrt.AccentInk))
        // plug: free → seated over the first quarter, held, then fades out and starts again
        val seat = sy + 4f
        val free = sy + 92f
        val (py, alpha) = if (reduced) seat to 1f else {
            val k = (t / 0.25f).coerceIn(0f, 1f)
            val e = FastOutSlowInEasing.transform(k)
            (free + (seat - free) * e) to (if (t < 0.85f) 1f else 1f - (t - 0.85f) / 0.15f)
        }
        val pc = Wrt.TextPrimary.copy(alpha = alpha)
        drawRoundRect(Wrt.BgDeep, Offset((tx - 13f) * u, py * u), Size(26f * u, 40f * u), CornerRadius(3f * u))
        drawRoundRect(pc, Offset((tx - 13f) * u, py * u), Size(26f * u, 40f * u), CornerRadius(3f * u), style = Stroke(stroke))
        drawRoundRect(pc, Offset((tx + 13f) * u, (py + 8f) * u), Size(6f * u, 18f * u), CornerRadius(1f * u), style = Stroke(1.3.dp.toPx()))
        listOf(-7f, -2.5f, 2.5f, 7f).forEach { dx ->
            drawLine(pc, Offset((tx + dx) * u, (py + 4f) * u), Offset((tx + dx) * u, (py + 14f) * u), 1.2.dp.toPx())
        }
        drawLine(Wrt.TextSecondary.copy(alpha = alpha), Offset(tx * u, (py + 40f) * u), Offset(tx * u, (py + 100f) * u), stroke)
        if (!reduced) {
            val ring = when {
                t < 0.25f -> 0f
                t < 0.28f -> (t - 0.25f) / 0.03f
                t < 0.42f -> 1f - (t - 0.28f) / 0.14f
                else -> 0f
            }
            if (ring > 0f) drawCircle(Wrt.AccentInk.copy(alpha = ring), 26f * u, Offset(tx * u, (sy + sh / 2f) * u), style = Stroke(stroke))
        }
    }
}

private enum class PairPhase { Finding, Found, Signing, Failed }

/** Two routers joined by a cable: a pulse runs along it while the primary looks, a tick lands when it finds. */
@Composable
private fun RouterPair(
    phase: PairPhase,
    primaryName: String,
    nodeName: String,
    sockets: List<CaseSocket>,
    socketLabel: String,
    reduced: Boolean,
    /** The new router's name before it is found. */
    unknownName: String,
) {
    val measurer = rememberTextMeasurer()
    val loop = rememberInfiniteTransition(label = "pair") // i18n-keep: animation label
    val pulse by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "cablePulse") // i18n-keep: animation label
    val found = remember { Animatable(0f) }
    LaunchedEffect(phase) {
        if (phase == PairPhase.Finding) found.snapTo(0f)
        else if (reduced) found.snapTo(1f)
        else if (found.value < 1f) found.animateTo(1f, tween(700, easing = FastOutSlowInEasing))
    }
    val primarySocks = sockets.ifEmpty { stockSockets() }
    val held = targetIndex(primarySocks, socketLabel, isPrimary = true)
    val labelStyle = mono(10f, 500, Wrt.TextSecondary)
    Canvas(Modifier.fillMaxWidth().aspectRatio(332f / 150f)) {
        val u = size.width / 332f
        val stroke = 1.5.dp.toPx()
        fun socket(x: Float, col: Color, op: Float) {
            val c = col.copy(alpha = op)
            drawRoundRect(c, Offset(x * u, 46f * u), Size(16f * u, 12f * u), CornerRadius(2f * u), style = Stroke(stroke))
            drawRect(Wrt.BgDeep, Offset((x + 5f) * u, 46f * u), Size(6f * u, 3f * u))
            drawRect(c, Offset((x + 5f) * u, 46f * u), Size(6f * u, 3f * u), style = Stroke(1.2.dp.toPx()))
        }
        /** Draws a router's socket row and answers with the x of each socket's centre. */
        fun router(x: Float, name: String, socks: List<CaseSocket>, heldIndex: Int?, pip: Color): List<Float> {
            drawRoundRect(Wrt.TextSecondary, Offset(x * u, 22f * u), Size(120f * u, 42f * u), CornerRadius(6f * u), style = Stroke(stroke))
            drawCircle(pip, 2.5f * u, Offset((x + 110f) * u, 31f * u))
            // Sockets sit 20 apart as drawn; a wider chip packs them tighter to stay on the case.
            val pitch = minOf(20f, (96f - 16f) / (socks.size - 1).coerceAtLeast(1))
            text(measurer, name, (x + 60f) * u, 143f * u, labelStyle)
            val centres = ArrayList<Float>(socks.size)
            for (i in socks.indices) {
                val role = socks[i].role
                val sx = x + 12f + pitch * i
                val col = when {
                    heldIndex == i -> Wrt.AccentInk
                    role == SocketRole.Wan -> Wrt.Blue
                    else -> Wrt.TextSecondary
                }
                val op = when {
                    heldIndex == i -> 1f
                    role == SocketRole.Wan -> 0.6f
                    role == SocketRole.Free -> 0.25f
                    else -> 0.45f
                }
                socket(sx, col, op)
                centres += sx + 8f
            }
            return centres
        }
        val isFound = phase != PairPhase.Finding
        val nodeSocks = stockSockets()
        val nodeLit = targetIndex(nodeSocks, socketLabel, isPrimary = false)
        val primaryXs = router(14f, primaryName, primarySocks, held, Wrt.Green)
        val nodeXs = router(198f, if (isFound) nodeName else unknownName, nodeSocks, nodeLit, if (!isFound) Wrt.DotOff else if (phase == PairPhase.Failed) Wrt.Red else Wrt.Green)
        // cable: from the primary's held socket to the new router's first LAN socket
        val a = primaryXs.getOrElse(held) { primaryXs.last() }; val b = nodeXs.getOrElse(nodeLit) { nodeXs.last() }
        val cable = Path().apply { moveTo(a * u, 66f * u); cubicTo(a * u, 120f * u, b * u, 120f * u, b * u, 66f * u) }
        val cableCol = when (phase) { PairPhase.Failed -> Wrt.Red; PairPhase.Signing -> Wrt.AccentInk; else -> Wrt.TextSecondary }
        drawPath(cable, cableCol, style = Stroke(stroke))
        fun plug(x: Float) {
            drawRoundRect(Wrt.BgDeep, Offset((x - 6f) * u, 48f * u), Size(12f * u, 18f * u), CornerRadius(1.5f * u))
            drawRoundRect(Wrt.TextPrimary, Offset((x - 6f) * u, 48f * u), Size(12f * u, 18f * u), CornerRadius(1.5f * u), style = Stroke(stroke))
            drawRoundRect(Wrt.TextPrimary, Offset((x + 6f) * u, 52f * u), Size(3f * u, 8f * u), CornerRadius(0.5f * u), style = Stroke(1.2.dp.toPx()))
            listOf(-3f, -1f, 1f, 3f).forEach { dx -> drawLine(Wrt.TextPrimary, Offset((x + dx) * u, 50f * u), Offset((x + dx) * u, 55f * u), 1.dp.toPx()) }
        }
        plug(a); plug(b)
        if (phase == PairPhase.Finding && !reduced) {
            val m = PathMeasure().apply { setPath(cable, false) }
            val segLen = 16f * u
            val start = pulse * (m.length - segLen)
            val seg = Path()
            m.getSegment(start, start + segLen, seg, true)
            drawPath(seg, Wrt.AccentInk, style = Stroke(stroke, cap = StrokeCap.Round))
        }
        if (isFound && phase != PairPhase.Failed) {
            // ring out of the node's pip, then the tick draws in
            val f = found.value
            val ringP = (f / 0.55f).coerceIn(0f, 1f)
            if (ringP < 1f || reduced) {
                val r = 4f + 8f * ringP
                val op = if (reduced) 0.6f else 0.9f * (1f - ringP)
                drawCircle(Wrt.Green.copy(alpha = op), (if (reduced) 8f else r) * u, Offset(308f * u, 31f * u), style = Stroke(1.2.dp.toPx()))
            }
            val tickP = ((f - 0.4f) / 0.6f).coerceIn(0f, 1f)
            if (tickP > 0f) {
                val tick = Path().apply { moveTo(300f * u, 10f * u); lineTo(305f * u, 15f * u); lineTo(314f * u, 5f * u) }
                val m = PathMeasure().apply { setPath(tick, false) }
                val seg = Path()
                m.getSegment(0f, m.length * tickP, seg, true)
                drawPath(seg, Wrt.Green, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

private fun DrawScope.text(measurer: TextMeasurer, s: String, x: Float, baseline: Float, style: TextStyle, centered: Boolean = true) {
    val laid = measurer.measure(AnnotatedString(s), style)
    drawText(laid, topLeft = Offset(if (centered) x - laid.size.width / 2f else x, baseline - laid.size.height * 0.8f))
}
