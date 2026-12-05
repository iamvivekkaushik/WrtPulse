package com.vivekkaushik.wrtpulse.text

import android.content.Context
import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.SshException

/**
 * Text the user reads, made where there is no Context (stores, ops, workers) and turned into a
 * string only where it is shown (#18). Stores hold `UiText` in their state; the screen calls
 * [resolve] at the `Text` site, a notification or the widget calls `resolve(context)`.
 *
 * Arguments may themselves be [UiText] (a "Failed: %1$s" around a message) and are resolved
 * first. Router output, exception messages and anything else that is not ours to translate
 * goes in as [Verbatim].
 *
 * Data classes with list arguments, so tests can compare a whole message with `assertEquals`.
 */
sealed interface UiText {

    data class Res(@param:StringRes val id: Int, val args: List<Any> = emptyList()) : UiText

    /** A count in the sentence. With no [args] the count itself is `%1$d`. */
    data class Plural(@param:PluralsRes val id: Int, val count: Int, val args: List<Any> = listOf(count)) : UiText

    /** Shown as is, in every language: router output, an exception's message, a name. */
    data class Verbatim(val text: String) : UiText

    companion object {
        fun res(@StringRes id: Int, vararg args: Any): UiText = Res(id, args.toList())
        fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): UiText =
            Plural(id, count, if (args.isEmpty()) listOf(count) else args.toList())
        fun verbatim(text: String?): UiText = Verbatim(text.orEmpty())
    }
}

/**
 * An exception's message, for a store to show. The transport's failures
 * ([SshException]) are worded from resources, with the router's address, the command and its
 * stderr as they are; anything else (a library's own exception) is shown as its message says.
 */
fun Throwable.uiText(): UiText = when (this) {
    is SshException.Unreachable -> UiText.res(R.string.net_unreachable, target.label)
    is SshException.AuthFailed -> UiText.res(R.string.net_auth_failed, target.label)
    is SshException.UnknownHostKey -> UiText.res(R.string.net_unknown_host_key, target.label)
    is SshException.HostKeyChanged -> UiText.res(R.string.net_host_key_changed, target.label)
    is SshException.CommandFailed ->
        if (stderr.isEmpty()) UiText.res(R.string.net_command_failed, command, exitCode)
        else UiText.res(R.string.net_command_failed_said, command, exitCode, stderr)
    is SshException.Disconnected -> UiText.res(R.string.net_disconnected)
    is SshException.Timeout ->
        connectingTo?.let { UiText.res(R.string.net_timeout_connecting, it.label) } ?: UiText.res(R.string.net_timeout, what)
    else -> UiText.verbatim(message)
}

/** The router's exit code a failure carries, for the journal: only a command that ran and failed has one. */
fun Throwable.exitCode(): Int? = (this as? SshException.CommandFailed)?.exitCode

/** For code with a Context and no composition: notifications, the widget, workers. */
fun UiText.resolve(context: Context): String = resolve(context.resources)

fun UiText.resolve(resources: Resources): String = when (this) {
    is UiText.Verbatim -> text
    is UiText.Res ->
        if (args.isEmpty()) resources.getString(id)
        else resources.getString(id, *args.map { if (it is UiText) it.resolve(resources) else it }.toTypedArray())
    is UiText.Plural ->
        resources.getQuantityString(id, count, *args.map { if (it is UiText) it.resolve(resources) else it }.toTypedArray())
}

/** At the `Text` site. Recomposes when the configuration (the language) changes. */
@Composable
@ReadOnlyComposable
fun UiText.resolve(): String = when (this) {
    is UiText.Verbatim -> text
    is UiText.Res ->
        if (args.isEmpty()) stringResource(id)
        else stringResource(id, *args.map { if (it is UiText) it.resolve() else it }.toTypedArray())
    is UiText.Plural ->
        pluralStringResource(id, count, *args.map { if (it is UiText) it.resolve() else it }.toTypedArray())
}

/**
 * What an action came to: the sentence to show, and whether it worked — kept apart so nothing
 * has to read "Failed" off the front of a translated sentence. [NotSent] is a refusal before
 * anything reached the router (the journal keeps no entry for it). [exitCode] is the router's,
 * when a failure has one — the journal stores it rather than reading it out of the words.
 */
data class Outcome(val text: UiText, val kind: Kind, val exitCode: Int? = null) {
    enum class Kind { Done, Failed, NotSent }

    val ok: Boolean get() = kind == Kind.Done

    companion object {
        fun done(text: UiText) = Outcome(text, Kind.Done)
        fun failed(text: UiText, exitCode: Int? = null) = Outcome(text, Kind.Failed, exitCode)
        fun notSent(text: UiText) = Outcome(text, Kind.NotSent)
    }
}
