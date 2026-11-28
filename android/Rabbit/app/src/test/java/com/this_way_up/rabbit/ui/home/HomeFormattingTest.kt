package com.this_way_up.rabbit.ui.home

import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.plural
import com.this_way_up.rabbit.text.text
import com.this_way_up.rabbit.ui.components.dateText
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.Locale

class HomeFormattingTest {
    @Test fun sleepIsShownAsHoursAndMinutes() {
        assertEquals(text(R.string.duration_hours_minutes, 7, 20), sleepText(Duration.ofMinutes(440)))
        assertEquals(text(R.string.duration_minutes, 45), sleepText(Duration.ofMinutes(45)))
    }

    @Test fun readingAgeIsRelative() {
        val now = Instant.parse("2026-10-15T06:00:00Z")
        assertEquals(text(R.string.glucose_age_now), ageText(now.minusSeconds(20), now))
        assertEquals(plural(R.plurals.glucose_age_minutes, 5), ageText(now.minusSeconds(300), now))
        assertEquals(plural(R.plurals.glucose_age_hours, 3), ageText(now.minusSeconds(3 * 3600), now))
    }

    @Test fun dateMatchesTheDesign() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.UK)
            assertEquals("Thursday, 15 October.", dateText(LocalDate.of(2026, 10, 15)))
        } finally { Locale.setDefault(original) }
    }
}
