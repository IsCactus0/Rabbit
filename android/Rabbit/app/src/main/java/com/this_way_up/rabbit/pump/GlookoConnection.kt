package com.this_way_up.rabbit.pump

import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.data.remote.PumpCollectionStatus
import com.this_way_up.rabbit.text.UiText
import com.this_way_up.rabbit.text.text
import java.time.LocalDate

/**
 * How the Rabbit server's connection to Glooko, which the pump uploads to, is doing: Settings' Glooko row. The phone
 * never signs in to Glooko: the login is kept on the server.
 */
data class GlookoConnection(
    val serverConfigured: Boolean = false,
    /** What the server last said. Null until it has answered. */
    val status: PumpCollectionStatus? = null,
    /** Whether the last request for [status] failed, so it may be out of date. */
    val statusFailed: Boolean = false,
    /** Whether a check started from Settings was cut off before the server could say how it went. */
    val checkUnfinished: Boolean = false,
) {
    /** Whether the server can be asked to read Glooko now. */
    val canCheck: Boolean get() = serverConfigured && status?.collectorEnabled != false

    /** Whether the last attempt went wrong, so the row offers to try again rather than to check. */
    val failing: Boolean get() = statusFailed || checkUnfinished || (status?.consecutiveFailures ?: 0) > 0

    /** What's wrong, or when the server last read Glooko and how far its data reaches. */
    fun summary(today: LocalDate): UiText {
        val status = status
        return when {
            !serverConfigured -> text(R.string.server_set_up_first)
            statusFailed -> text(R.string.settings_glooko_unknown)
            status == null -> text(R.string.settings_glooko_loading)
            !status.collectorEnabled -> text(R.string.settings_glooko_off)
            checkUnfinished -> text(R.string.settings_glooko_unfinished)
            status.consecutiveFailures > 0 && status.lastErrorType == SIGN_IN_ERROR -> text(R.string.settings_glooko_sign_in)
            // As after a refused sign-in, the server stops checking by itself (PumpCollectorService).
            status.consecutiveFailures > 0 && status.lastHttpStatusCode == FORBIDDEN -> text(R.string.settings_glooko_refused)
            status.consecutiveFailures > 0 -> status.lastSuccessAt
                ?.let { text(R.string.settings_glooko_failing, untilText(it, today)) } ?: text(R.string.settings_glooko_never_worked)
            status.lastSuccessAt == null -> text(R.string.settings_glooko_waiting)
            status.latestRecordAt == null -> text(R.string.settings_glooko_empty, untilText(status.lastSuccessAt, today))
            else -> text(R.string.settings_glooko_working, untilText(status.lastSuccessAt, today), untilText(status.latestRecordAt, today))
        }
    }

    private companion object {
        const val SIGN_IN_ERROR = "GlookoSignInException"
        const val FORBIDDEN = 403
    }
}
