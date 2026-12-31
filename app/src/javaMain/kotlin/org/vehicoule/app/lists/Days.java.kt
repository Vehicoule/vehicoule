package org.vehicoule.app.lists

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

internal actual fun dayOf(ms: Long) =
    Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()

internal actual fun nameOf(day: Long, near: Boolean): String {
    val language = Locale.getDefault()
    val name =
        if (near) DateTimeFormatter.ofPattern("EEEE", language)
        else DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(language)
    return LocalDate.ofEpochDay(day).format(name).replaceFirstChar { it.titlecase(language) }
}
