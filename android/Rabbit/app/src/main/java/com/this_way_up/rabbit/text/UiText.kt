package com.this_way_up.rabbit.text

import androidx.compose.ui.platform.LocalResources
import android.content.Context
import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable

/**
 * Text that code without an Android context (models, timeline building, formatting) can describe, and a screen or
 * notification then turns into words: a string resource with its arguments, a plural, text as typed (names, notes),
 * or several of those joined. All the app's wording lives in res/values/strings.xml.
 *
 * Arguments may themselves be [UiText]; they're resolved first. Equality compares the resource and arguments, so
 * unit tests can check what's shown without Android resources.
 */
sealed interface UiText {
    data class Res(@StringRes val id: Int, val args: List<Any> = emptyList()) : UiText
    data class Plural(@PluralsRes val id: Int, val count: Int, val args: List<Any> = listOf(count)) : UiText
    /** Text that isn't the app's own wording: what the user typed, a food's name, a server's message. */
    data class Raw(val value: String) : UiText
    data class Joined(val parts: List<UiText>, val separator: String = SEPARATOR) : UiText

    companion object {
        /** Between parts of a line: "32m · 5.2 km · 310 kcal". */
        const val SEPARATOR = " · "
    }
}

fun text(@StringRes id: Int, vararg args: Any): UiText = UiText.Res(id, args.toList())

/** A plural; with no [args] the count is the only argument. */
fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): UiText =
    UiText.Plural(id, count, if (args.isEmpty()) listOf(count) else args.toList())

fun raw(value: String): UiText = UiText.Raw(value)

/** These parts joined with " · " (or [separator]); null when there are none. */
fun List<UiText>.joined(separator: String = UiText.SEPARATOR): UiText? =
    if (isEmpty()) null else if (size == 1) first() else UiText.Joined(this, separator)

fun UiText.resolve(resources: Resources): String = when (this) {
    is UiText.Res -> if (args.isEmpty()) resources.getString(id) else resources.getString(id, *resolved(args, resources))
    is UiText.Plural -> resources.getQuantityString(id, count, *resolved(args, resources))
    is UiText.Raw -> value
    is UiText.Joined -> parts.joinToString(separator) { it.resolve(resources) }
}

fun UiText.resolve(context: Context): String = resolve(context.resources)

/** The words for this text, in a composable. */
@Composable
@ReadOnlyComposable
fun UiText.resolve(): String = resolve(LocalResources.current)

private fun resolved(args: List<Any>, resources: Resources): Array<Any> =
    args.map { if (it is UiText) it.resolve(resources) else it }.toTypedArray()
