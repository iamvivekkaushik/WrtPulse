package com.vivekkaushik.wrtpulse.ui.screens

import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.annotation.StringRes
import com.vivekkaushik.wrtpulse.BuildConfig
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.LeftPane
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.LocalWindowLayout
import com.vivekkaushik.wrtpulse.ui.theme.Wrt

/** One third-party library the app ships with. Versions come from BuildConfig, see [AppLibraries]. */
data class AppLibrary(
    val name: String,
    val version: String,
    val license: String,
    val url: String,
    /** What the app uses it for, in one line. */
    @param:StringRes val role: Int,
)

/**
 * The libraries compiled into the release, with the versions Gradle actually resolved. Test-only
 * dependencies (JUnit, Espresso, org.json) are not shipped and are not listed.
 */
object AppLibraries {
    const val APACHE = "Apache-2.0" // i18n-keep: an SPDX licence id

    val all: List<AppLibrary> = listOf(
        AppLibrary(
            "Kotlin", BuildConfig.LIB_KOTLIN, APACHE, // i18n-keep: the library's name and licence
            "https://kotlinlang.org", R.string.about_lib_kotlin, // i18n-keep: its project page
        ),
        AppLibrary(
            "kotlinx.coroutines", BuildConfig.LIB_COROUTINES, APACHE, // i18n-keep: the library's name and licence
            "https://github.com/Kotlin/kotlinx.coroutines", R.string.about_lib_coroutines, // i18n-keep: its project page
        ),
        AppLibrary(
            "Jetpack Compose", "BOM ${BuildConfig.LIB_COMPOSE_BOM}", APACHE, // i18n-keep-all: the library's name and licence
            "https://developer.android.com/jetpack/compose", R.string.about_lib_compose, // i18n-keep: its project page
        ),
        AppLibrary(
            "AndroidX Activity Compose", BuildConfig.LIB_ACTIVITY_COMPOSE, APACHE, // i18n-keep: the library's name and licence
            "https://developer.android.com/jetpack/androidx/releases/activity", R.string.about_lib_activity, // i18n-keep: its project page
        ),
        AppLibrary(
            "AndroidX Core KTX", BuildConfig.LIB_CORE_KTX, APACHE, // i18n-keep: the library's name and licence
            "https://developer.android.com/jetpack/androidx/releases/core", R.string.about_lib_core, // i18n-keep: its project page
        ),
        AppLibrary(
            "AndroidX Lifecycle", BuildConfig.LIB_LIFECYCLE, APACHE, // i18n-keep: the library's name and licence
            "https://developer.android.com/jetpack/androidx/releases/lifecycle", R.string.about_lib_lifecycle, // i18n-keep: its project page
        ),
        AppLibrary(
            "Room", BuildConfig.LIB_ROOM, APACHE, // i18n-keep: the library's name and licence
            "https://developer.android.com/jetpack/androidx/releases/room", R.string.about_lib_room, // i18n-keep: its project page
        ),
        AppLibrary(
            "AndroidX Biometric", BuildConfig.LIB_BIOMETRIC, APACHE, // i18n-keep: the library's name and licence
            "https://developer.android.com/jetpack/androidx/releases/biometric", R.string.about_lib_biometric, // i18n-keep: its project page
        ),
        AppLibrary(
            "JSch (mwiede fork)", BuildConfig.LIB_JSCH, "BSD-3-Clause", // i18n-keep-all: the library's name and licence
            "https://github.com/mwiede/jsch", R.string.about_lib_jsch, // i18n-keep: its project page
        ),
        AppLibrary(
            "Bouncy Castle", BuildConfig.LIB_BOUNCYCASTLE, "MIT", // i18n-keep-all: the library's name and licence
            "https://www.bouncycastle.org/java.html", R.string.about_lib_bouncycastle, // i18n-keep: its project page
        ),
        AppLibrary(
            "ZXing core", BuildConfig.LIB_ZXING, APACHE, // i18n-keep: the library's name and licence
            "https://github.com/zxing/zxing", R.string.about_lib_zxing, // i18n-keep: its project page
        ),
        AppLibrary(
            "AndroidX WorkManager", BuildConfig.LIB_WORK, APACHE, // i18n-keep: the library's name and licence
            "https://developer.android.com/jetpack/androidx/releases/work", R.string.about_lib_work, // i18n-keep: its project page
        ),
        AppLibrary(
            "Jetpack Glance", BuildConfig.LIB_GLANCE, APACHE, // i18n-keep: the library's name and licence
            "https://developer.android.com/jetpack/androidx/releases/glance", R.string.about_lib_glance, // i18n-keep: its project page
        ),
    )
}

object AppLinks {
    const val SOURCE = "https://github.com/iamvivekkaushik/WrtPulse" // i18n-keep: a URL
    const val WEBSITE = "https://wrtpulse.vivekkaushik.com/" // i18n-keep: a URL
    const val PRIVACY = "https://wrtpulse.vivekkaushik.com/privacy.html" // i18n-keep: a URL
    const val PLAY = "https://play.google.com/store/apps/details?id=${BuildConfig.APPLICATION_ID}" // i18n-keep: a URL
    const val ISSUES = "https://github.com/iamvivekkaushik/WrtPulse/issues" // i18n-keep: a URL

    /**
     * A new issue with the build and the Android version already in its body. It is a URL,
     * so the reporter sees both, and can delete them, before anything is sent.
     */
    fun newIssue(): String {
        // English on purpose: the issue is read by the developer, whatever the reporter's language.
        val body = "\n\n---\nWrtPulse ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE}) · Android ${Build.VERSION.RELEASE}" // i18n-keep: issue text for the developer
        return "$ISSUES/new?body=" + Uri.encode(body) // i18n-keep: a URL query
    }
}

/**
 * What the app is, which build this is, and what it is built from. Works with no router connected.
 * [onRate] opens the Play listing; null on a build not installed from Play, which hides the row.
 */
@Composable
fun AboutScreen(
    onBack: (() -> Unit)?,
    onRate: (() -> Unit)? = null,
    split: Boolean = LocalWindowLayout.current.twoPanes,
) {
    val uri = LocalUriHandler.current
    val twoPanes = split
    Row(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
    Column(if (twoPanes) LeftPane else Modifier.weight(1f)) {
        FormTopBar(stringResource(R.string.system_row_about), onBack)
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AboutCard {
                Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.app_name), style = sans(17f, 650))
                        MonoTag(stringResource(R.string.system_about_version, BuildConfig.VERSION_NAME), color = Wrt.AccentInk, border = Wrt.AccentInk.copy(alpha = 0.5f))
                        if (BuildConfig.DEBUG) MonoTag(BuildConfig.BUILD_TYPE, color = Wrt.Amber, border = Wrt.Amber.copy(alpha = 0.5f))
                    }
                    Text(
                        stringResource(R.string.about_tagline),
                        style = sans(11.5f, 400, Wrt.TextSecondary),
                    )
                }
                Divider()
                KeyValue(stringResource(R.string.about_version), stringResource(R.string.about_version_build, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
                KeyValue(stringResource(R.string.about_package), BuildConfig.APPLICATION_ID)
                KeyValue(stringResource(R.string.about_android), "9.0+ (API 28)", last = true) // i18n-keep: a version and API level
            }

            SectionLabel(stringResource(R.string.about_section_links), tracking = 0.14)
            AboutCard {
                LinkRow(stringResource(R.string.about_link_source), AppLinks.SOURCE) { uri.openUri(AppLinks.SOURCE) }
                LinkRow(stringResource(R.string.about_link_website), AppLinks.WEBSITE) { uri.openUri(AppLinks.WEBSITE) }
                if (onRate != null) LinkRow(stringResource(R.string.about_link_rate), AppLinks.PLAY) { onRate() }
                LinkRow(stringResource(R.string.about_link_report), AppLinks.ISSUES) { uri.openUri(AppLinks.newIssue()) }
                LinkRow(stringResource(R.string.about_link_privacy), AppLinks.PRIVACY, last = true) { uri.openUri(AppLinks.PRIVACY) }
            }

            if (!twoPanes) Libraries()
        }
    }
    if (twoPanes) {
        Box(Modifier.width(1.dp).fillMaxHeight().background(Wrt.BorderHair))
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) { Libraries() }
    }
    }
}

@Composable
private fun Libraries() {
    val uri = LocalUriHandler.current
    SectionLabel(stringResource(R.string.about_section_libraries), tracking = 0.14)
    Text(
        stringResource(R.string.about_libraries_note),
        style = sans(10.5f, 400, Wrt.TextDim),
    )
    AboutCard {
        AppLibraries.all.forEachIndexed { i, lib ->
            LibraryRow(lib, last = i == AppLibraries.all.lastIndex) { uri.openUri(lib.url) }
        }
    }
    Spacer(Modifier.height(12.dp))
}

@Composable
private fun AboutCard(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 2.dp)
    ) { content() }
}

@Composable
private fun Divider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderHair))
}

@Composable
private fun KeyValue(key: String, value: String, last: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(key, style = sans(13f, 600))
        FlexSpacer()
        Text(value, style = mono(10.5f, 500, Wrt.TextTertiary))
    }
    if (!last) Divider()
}

@Composable
private fun LinkRow(title: String, url: String, last: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = sans(13f, 600))
            Text(
                url.removePrefix("https://"), // i18n-keep: a URL scheme
                style = mono(10f, 500, Wrt.TextDim),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Icon(WrtIcons.ShareUp, null, Modifier.size(13.dp), tint = Wrt.TextDim)
    }
    if (!last) Divider()
}

@Composable
private fun LibraryRow(lib: AppLibrary, last: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(lib.name, style = sans(13f, 600))
            // The licence sits on the second line: next to the name it fights the version
            // column for width and wraps on the longer names.
            Row(
                Modifier.padding(top = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                MonoTag(lib.license)
                Text(stringResource(lib.role), style = sans(10.5f, 400, Wrt.TextDim))
            }
        }
        Text(lib.version, style = mono(10.5f, 500, Wrt.TextTertiary))
        Icon(WrtIcons.ChevronRight, null, Modifier.size(13.dp), tint = Wrt.TextDim)
    }
    if (!last) Divider()
}
