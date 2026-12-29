package com.vivekkaushik.wrtpulse.ui.screens

import androidx.compose.animation.core.Animatable
import com.vivekkaushik.wrtpulse.ui.rememberHoldHaptics
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.Demo
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.SetupPanes
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.LocalWindowLayout
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.launch

@Composable
fun HostKeyScreen(
    routerName: String,
    savedKey: String = Demo.SAVED_HOST_KEY,
    presentedKey: String = Demo.NEW_HOST_KEY,
    /** Null shows the design-time wording, dated as the demo data is. */
    savedLabel: String? = null,
    subtitle: String? = null,
    onDisconnect: () -> Unit,
    onTrust: () -> Unit,
) {
    val twoPanes = LocalWindowLayout.current.twoPanes
    val warning: @Composable ColumnScope.() -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusDot(Wrt.Red, 7.dp)
            Text(stringResource(R.string.hostkey_blocked), style = mono(10f, 600, Wrt.Red, letterSpacing = 0.16.em))
        }
        Icon(WrtIcons.Shield, null, Modifier.padding(top = 30.dp).size(46.dp), tint = Wrt.Red)
        Text(
            stringResource(R.string.hostkey_title),
            style = sans(23f, 650, Wrt.DangerText, lineHeight = 28.sp, letterSpacing = (-0.01).em),
            modifier = Modifier.padding(top = 16.dp),
        )
        Text(
            subtitle ?: stringResource(R.string.hostkey_subtitle_demo, routerName),
            style = sans(13f, 400, Wrt.DangerBody, lineHeight = 21.sp),
            modifier = Modifier.padding(top = 10.dp),
        )
    }
    val decision: @Composable ColumnScope.() -> Unit = {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 18.dp)
                .border(1.dp, Wrt.Red.copy(alpha = 0.35f), RoundedCornerShape(13.dp))
                .background(Wrt.DangerCode, RoundedCornerShape(13.dp))
                .padding(horizontal = 15.dp, vertical = 13.dp)
        ) {
            Text(savedLabel ?: stringResource(R.string.hostkey_saved_demo), style = mono(9f, 600, Wrt.DangerDim, letterSpacing = 0.14.em))
            Text(savedKey, style = mono(10.5f, 500, Wrt.DangerMono, lineHeight = 16.sp), modifier = Modifier.padding(top = 5.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 11.dp)
                    .height(1.dp)
                    .background(Wrt.Red.copy(alpha = 0.2f))
            )
            Text(stringResource(R.string.hostkey_presented), style = mono(9f, 600, Wrt.Red, letterSpacing = 0.14.em))
            Text(presentedKey, style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp), modifier = Modifier.padding(top = 5.dp))
        }
        Text(
            stringResource(R.string.hostkey_question),
            style = sans(12.5f, 400, Wrt.DangerBody, lineHeight = 19.sp),
            modifier = Modifier.padding(top = 14.dp),
        )
        Spacer(if (twoPanes) Modifier.height(22.dp) else Modifier.weight(1f))
        Box(
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .background(Wrt.RedFill, RoundedCornerShape(12.dp))
                .clickable(onClick = onDisconnect),
            contentAlignment = Alignment.Center,
        ) {
            Text(stringResource(R.string.hostkey_disconnect), style = sans(14.5f, 650, Wrt.OnRed))
        }
        HoldToTrustButton(onTrust)
        Text(
            stringResource(R.string.hostkey_hold_hint),
            style = sans(10.5f, 400, Wrt.DangerDim),
            modifier = Modifier.fillMaxWidth().padding(top = 9.dp),
            textAlign = TextAlign.Center,
        )
    }
    if (twoPanes) SetupPanes(Wrt.DangerBg, Wrt.DangerCodeBorder, left = warning, right = decision)
    else Column(
        Modifier
            .fillMaxSize()
            .background(Wrt.DangerBg)
            .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 24.dp)
    ) {
        warning()
        decision()
    }
}

/** Destructive confirm per the motion spec: fills over a 3 s hold; releasing early cancels. */
@Composable
private fun HoldToTrustButton(onTrust: () -> Unit) {
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptics = rememberHoldHaptics()
    var completed by remember { mutableStateOf(false) }
    // True from press until release or completion — see HoldToConfirm for why.
    var live by remember { mutableStateOf(false) }
    Box(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .height(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, Wrt.Red.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent()
                        val pressed = currentEvent.changes.any { it.pressed }
                        if (pressed && !completed && !progress.isRunning) {
                            live = true
                            scope.launch {
                                val train = launch { haptics.train { progress.value } }
                                progress.animateTo(1f, tween(((1f - progress.value) * 3000).toInt(), easing = LinearEasing))
                                train.cancel()
                                if (progress.value >= 1f) {
                                    completed = true
                                    live = false
                                    haptics.confirm()
                                    onTrust()
                                }
                            }
                        } else if (!pressed && !completed) {
                            val wasLive = live
                            live = false
                            scope.launch {
                                progress.stop()
                                if (wasLive) haptics.release()
                                progress.animateTo(0f, tween(180))
                            }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // radial-ish linear fill while holding
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .fillMaxWidth(progress.value)
                .height(44.dp)
                .background(Wrt.Red.copy(alpha = 0.28f))
        )
        Text(stringResource(R.string.hostkey_trust), style = sans(13f, 600, Wrt.DangerOutlineText))
    }
}
