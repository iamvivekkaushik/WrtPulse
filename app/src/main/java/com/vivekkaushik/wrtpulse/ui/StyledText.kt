package com.vivekkaushik.wrtpulse.ui

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString

/**
 * A sentence with some of its values set apart (a mono address, a bold verdict), kept whole as
 * one resource (#18): each `%1$s` or `%1$d` slot of [pattern] is filled with that argument and
 * its own spans, so a translation can move the values wherever its grammar puts them.
 */
fun styledFormat(pattern: String, vararg args: AnnotatedString): AnnotatedString = buildAnnotatedString {
    var at = 0
    SLOT.findAll(pattern).forEach { m ->
        append(pattern.substring(at, m.range.first))
        append(args[m.groupValues[1].toInt() - 1])
        at = m.range.last + 1
    }
    append(pattern.substring(at))
}

/** [styledFormat] over a string resource's pattern. */
@Composable
@ReadOnlyComposable
fun styledResource(@StringRes id: Int, vararg args: AnnotatedString): AnnotatedString =
    styledFormat(stringResource(id), *args)

/** [styledFormat] over a plural's pattern for [count]; the count itself is one of [args] when the sentence shows it. */
@Composable
fun styledPlural(@PluralsRes id: Int, count: Int, vararg args: AnnotatedString): AnnotatedString =
    styledFormat(pluralStringResource(id, count), *args)

private val SLOT = Regex("""%(\d+)\$[sd]""") // i18n-keep: a format slot
