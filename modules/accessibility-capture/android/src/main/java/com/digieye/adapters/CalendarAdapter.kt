package com.digieye.adapters

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.util.Log
import com.digieye.core.PermissionHelper
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class CalendarAdapter(private val context: Context) {

    companion object {
        private const val TAG = "CalendarAdapter"
        private const val MAX_RESULTS = 5
        private const val DEFAULT_EVENT_DURATION_MS = 60 * 60 * 1000L
        private const val ALL_DAY_DURATION_MS = 24 * 60 * 60 * 1000L
        private const val DEFAULT_REMINDER_MINUTES = 15
        private const val CALENDAR_READ_REQUEST_KEY = "calendar_read"
        private const val CALENDAR_WRITE_REQUEST_KEY = "calendar_write"
    }

    private data class CalendarEvent(
        val title: String,
        val startTime: Long,
        val endTime: Long?,
        val isAllDay: Boolean,
        val location: String?
    )

    data class ParsedDateTime(
        val startTimeMillis: Long,
        val endTimeMillis: Long,
        val isAllDay: Boolean
    )

    private val permissionHelper = PermissionHelper(context)

    fun getEventsToday(): String {
        val permissionMessage = ensureCalendarReadPermissionMessage()
        if (permissionMessage != null) return permissionMessage

        val calendar = Calendar.getInstance()
        val start = startOfDay(calendar)
        val end = (start.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 1) }
        return describeEventsInRange(
            startMillis = start.timeInMillis,
            endMillis = end.timeInMillis,
            emptyMessage = "No events today.",
            includeDate = false
        )
    }

    fun getEventsTomorrow(): String {
        val permissionMessage = ensureCalendarReadPermissionMessage()
        if (permissionMessage != null) return permissionMessage

        val calendar = Calendar.getInstance()
        val start = startOfDay(calendar).apply { add(Calendar.DAY_OF_YEAR, 1) }
        val end = (start.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 1) }
        return describeEventsInRange(
            startMillis = start.timeInMillis,
            endMillis = end.timeInMillis,
            emptyMessage = "No events tomorrow.",
            includeDate = false
        )
    }

    fun getEventsThisWeek(): String {
        val permissionMessage = ensureCalendarReadPermissionMessage()
        if (permissionMessage != null) return permissionMessage

        val calendar = Calendar.getInstance()
        val start = startOfDay(calendar)
        val end = (start.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 7) }
        return describeEventsInRange(
            startMillis = start.timeInMillis,
            endMillis = end.timeInMillis,
            emptyMessage = "No events in the next 7 days.",
            includeDate = true
        )
    }

    fun addEvent(title: String, datetime: String, location: String? = null): String {
        val permissionMessage = ensureCalendarWritePermissionMessage()
        if (permissionMessage != null) return permissionMessage

        val parsed = parseDateTime(datetime)
            ?: return "I couldn't understand the date and time '$datetime'. Try something like 'tomorrow at 3pm' or '2026-03-30T15:00'."

        return try {
            val inserted = insertCalendarEvent(
                title = title,
                parsed = parsed,
                location = location,
                reminderMinutes = null
            )
            if (inserted) {
                return "Added $title, ${formatConfirmationDate(parsed)}${formatLocationSuffix(location)}."
            }

            launchInsertIntent(title, parsed, location)
        } catch (e: SecurityException) {
            "I need calendar permission to do that. Please grant calendar access in Settings."
        } catch (e: Exception) {
            Log.e(TAG, "Error adding calendar event", e)
            "I couldn't add the event: ${e.message}"
        }
    }

    fun setAlarm(time: String): String {
        val parsedTime = parseTimeOfDay(time)
            ?: return "I couldn't understand the alarm time '$time'. Try something like 7am, 14:30, or seven thirty."

        val hour = parsedTime.first
        val minute = parsedTime.second

        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Opening alarm for ${formatHourMinute(hour, minute)}."
        } catch (e: Exception) {
            Log.e(TAG, "Error setting alarm", e)
            "I couldn't set the alarm: ${e.message}"
        }
    }

    fun cancelAlarm(): String {
        return try {
            val intent = Intent(AlarmClock.ACTION_DISMISS_ALARM).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Opening the alarm app to dismiss an alarm."
        } catch (e: Exception) {
            Log.e(TAG, "Error cancelling alarm", e)
            "I couldn't cancel the alarm: ${e.message}"
        }
    }

    fun setTimer(duration: String): String {
        val totalSeconds = parseDurationSeconds(duration)
            ?: return "I couldn't understand the timer duration '$duration'. Try something like 10 minutes, 1 hour 30 minutes, or 90 seconds."

        return try {
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, totalSeconds)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Opening a timer for ${formatDurationFromSeconds(totalSeconds)}."
        } catch (e: Exception) {
            Log.e(TAG, "Error setting timer", e)
            "I couldn't set the timer: ${e.message}"
        }
    }

    fun setReminder(text: String, datetime: String): String {
        val permissionMessage = ensureCalendarWritePermissionMessage()
        if (permissionMessage != null) return permissionMessage

        val parsed = parseDateTime(datetime)
            ?: return "I couldn't understand the reminder date and time '$datetime'. Try something like 'tomorrow at 3pm' or '2026-03-30T15:00'."

        return try {
            val reminderMinutes = if (parsed.isAllDay) 0 else DEFAULT_REMINDER_MINUTES
            val inserted = insertCalendarEvent(
                title = text,
                parsed = parsed,
                location = null,
                reminderMinutes = reminderMinutes
            )
            if (inserted) {
                return "Added reminder '$text', ${formatConfirmationDate(parsed)}."
            }

            val fallbackMessage = launchInsertIntent(text, parsed, location = null)
            "$fallbackMessage. You may need to add the reminder alert manually."
        } catch (e: SecurityException) {
            "I need calendar permission to set reminders. Please grant calendar access in Settings."
        } catch (e: Exception) {
            Log.e(TAG, "Error setting reminder", e)
            "I couldn't set the reminder: ${e.message}"
        }
    }

    fun parseDateTime(input: String): ParsedDateTime? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null

        parseIsoDateTime(trimmed)?.let { return it }
        parseRelativeDateTime(trimmed)?.let { return it }
        parseWeekdayDateTime(trimmed)?.let { return it }
        parseCalendarDateTime(trimmed)?.let { return it }

        return null
    }

    private fun describeEventsInRange(
        startMillis: Long,
        endMillis: Long,
        emptyMessage: String,
        includeDate: Boolean
    ): String {
        return try {
            val events = queryEvents(startMillis, endMillis)
            if (events.isEmpty()) {
                return emptyMessage
            }

            val lines = events.take(MAX_RESULTS).mapIndexed { index, event ->
                "${index + 1}. ${formatEvent(event, includeDate)}"
            }

            val prefix = if (events.size == 1) {
                "I found 1 event. "
            } else {
                "I found ${events.size.coerceAtMost(MAX_RESULTS)} events. "
            }

            prefix + lines.joinToString(" ")
        } catch (e: SecurityException) {
            "I need calendar permission to read your events. Please grant calendar access in Settings."
        } catch (e: Exception) {
            Log.e(TAG, "Error reading calendar events", e)
            "I couldn't read the calendar: ${e.message}"
        }
    }

    private fun queryEvents(startMillis: Long, endMillis: Long): List<CalendarEvent> {
        val events = mutableListOf<CalendarEvent>()
        val projection = arrayOf(
            CalendarContract.Events.TITLE,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.DTEND,
            CalendarContract.Events.ALL_DAY,
            CalendarContract.Events.EVENT_LOCATION
        )
        val selection = buildString {
            append("${CalendarContract.Events.DELETED} = 0")
            append(" AND ${CalendarContract.Events.DTSTART} < ?")
            append(" AND (${CalendarContract.Events.DTEND} IS NULL OR ${CalendarContract.Events.DTEND} >= ?)")
        }
        val selectionArgs = arrayOf(endMillis.toString(), startMillis.toString())
        val sortOrder = "${CalendarContract.Events.DTSTART} ASC"

        context.contentResolver.query(
            CalendarContract.Events.CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            sortOrder
        )?.use { cursor ->
            val titleIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.TITLE)
            val startIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.DTSTART)
            val endIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.DTEND)
            val allDayIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.ALL_DAY)
            val locationIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.EVENT_LOCATION)

            while (cursor.moveToNext() && events.size < MAX_RESULTS) {
                val title = cursor.getString(titleIdx)?.takeIf { it.isNotBlank() } ?: "Untitled event"
                val eventStart = cursor.getLong(startIdx)
                val eventEnd = if (cursor.isNull(endIdx)) null else cursor.getLong(endIdx)
                val isAllDay = cursor.getInt(allDayIdx) == 1
                val location = cursor.getString(locationIdx)

                events.add(
                    CalendarEvent(
                        title = title,
                        startTime = eventStart,
                        endTime = eventEnd,
                        isAllDay = isAllDay,
                        location = location
                    )
                )
            }
        }

        return events
    }

    private fun formatEvent(event: CalendarEvent, includeDate: Boolean): String {
        val parts = mutableListOf<String>()

        if (includeDate) {
            parts.add(SimpleDateFormat("EEEE, MMM d", Locale.getDefault()).format(Date(event.startTime)))
        }

        parts.add(event.title)
        parts.add(
            if (event.isAllDay) {
                "all day"
            } else {
                SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(event.startTime))
            }
        )

        if (!event.location.isNullOrBlank()) {
            parts.add(event.location)
        }

        parts.add(formatDuration(event.startTime, event.endTime, event.isAllDay))
        return parts.joinToString(", ")
    }

    private fun formatDuration(startTime: Long, endTime: Long?, isAllDay: Boolean): String {
        if (isAllDay) return "duration: all day"

        val durationMs = (endTime ?: (startTime + DEFAULT_EVENT_DURATION_MS)) - startTime
        val totalMinutes = (durationMs / 60000L).coerceAtLeast(0L)
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60

        return when {
            hours > 0 && minutes > 0 -> "duration: $hours hour${if (hours == 1L) "" else "s"} $minutes minute${if (minutes == 1L) "" else "s"}"
            hours > 0 -> "duration: $hours hour${if (hours == 1L) "" else "s"}"
            else -> "duration: $minutes minute${if (minutes == 1L) "" else "s"}"
        }
    }

    private fun formatConfirmationDate(parsed: ParsedDateTime): String {
        return if (parsed.isAllDay) {
            "for ${SimpleDateFormat("EEEE MMMM d", Locale.getDefault()).format(Date(parsed.startTimeMillis))} (all day)"
        } else {
            SimpleDateFormat("EEEE MMMM d 'at' h:mm a", Locale.getDefault()).format(Date(parsed.startTimeMillis))
        }
    }

    private fun formatHourMinute(hour: Int, minute: Int): String {
        val calendar = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
        }
        return SimpleDateFormat("h:mm a", Locale.getDefault()).format(calendar.time)
    }

    private fun formatLocationSuffix(location: String?): String {
        return if (location.isNullOrBlank()) "" else ", at $location"
    }

    private fun findWritableCalendarId(): Long? {
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.VISIBLE,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL
        )
        val sortOrder = "${CalendarContract.Calendars.IS_PRIMARY} DESC, ${CalendarContract.Calendars.VISIBLE} DESC"

        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            null,
            null,
            sortOrder
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(CalendarContract.Calendars._ID)
            val visibleIdx = cursor.getColumnIndexOrThrow(CalendarContract.Calendars.VISIBLE)
            val accessIdx = cursor.getColumnIndexOrThrow(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL)

            while (cursor.moveToNext()) {
                val isVisible = cursor.getInt(visibleIdx) == 1
                val accessLevel = cursor.getInt(accessIdx)
                if (isVisible && accessLevel >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) {
                    return cursor.getLong(idIdx)
                }
            }
        }

        return null
    }

    private fun insertCalendarEvent(
        title: String,
        parsed: ParsedDateTime,
        location: String?,
        reminderMinutes: Int?
    ): Boolean {
        val calendarId = findWritableCalendarId() ?: return false
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendarId)
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.DTSTART, parsed.startTimeMillis)
            put(CalendarContract.Events.DTEND, parsed.endTimeMillis)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
            put(CalendarContract.Events.ALL_DAY, if (parsed.isAllDay) 1 else 0)
            if (!location.isNullOrBlank()) {
                put(CalendarContract.Events.EVENT_LOCATION, location)
            }
        }

        val inserted = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values) ?: return false
        val eventId = inserted.lastPathSegment?.toLongOrNull() ?: return true

        if (reminderMinutes != null) {
            val reminderValues = ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, eventId)
                put(CalendarContract.Reminders.MINUTES, reminderMinutes)
                put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            }
            context.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, reminderValues)
        }

        return true
    }

    private fun launchInsertIntent(
        title: String,
        parsed: ParsedDateTime,
        location: String?
    ): String {
        return try {
            val intent = Intent(Intent.ACTION_INSERT).apply {
                data = CalendarContract.Events.CONTENT_URI
                putExtra(CalendarContract.Events.TITLE, title)
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, parsed.startTimeMillis)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, parsed.endTimeMillis)
                putExtra(CalendarContract.Events.ALL_DAY, parsed.isAllDay)
                if (!location.isNullOrBlank()) {
                    putExtra(CalendarContract.Events.EVENT_LOCATION, location)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Opening Calendar to add $title, ${formatConfirmationDate(parsed)}${formatLocationSuffix(location)}"
        } catch (e: Exception) {
            Log.e(TAG, "Error launching calendar insert intent", e)
            "I couldn't open the calendar app to add the event."
        }
    }

    private fun parseIsoDateTime(input: String): ParsedDateTime? {
        val dateTimePatterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm",
            "yyyy-MM-dd HH:mm",
            "yyyy-MM-dd h:mm a"
        )
        for (pattern in dateTimePatterns) {
            val formatter = SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
            val parsedDate = formatter.parse(input) ?: continue
            return ParsedDateTime(
                startTimeMillis = parsedDate.time,
                endTimeMillis = parsedDate.time + DEFAULT_EVENT_DURATION_MS,
                isAllDay = false
            )
        }

        val datePatterns = listOf("yyyy-MM-dd", "MMM d yyyy", "MMMM d yyyy", "M/d/yyyy", "M/d")
        for (pattern in datePatterns) {
            val formatter = SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
            val parsedDate = formatter.parse(input) ?: continue
            val calendar = Calendar.getInstance().apply { time = parsedDate }
            if (pattern == "M/d") {
                calendar.set(Calendar.YEAR, Calendar.getInstance().get(Calendar.YEAR))
            }
            val start = startOfDay(calendar)
            return ParsedDateTime(
                startTimeMillis = start.timeInMillis,
                endTimeMillis = start.timeInMillis + ALL_DAY_DURATION_MS,
                isAllDay = true
            )
        }

        return null
    }

    private fun parseRelativeDateTime(input: String): ParsedDateTime? {
        val match = Regex("^(today|tomorrow)(?:\\s+at\\s+(.+))?$", RegexOption.IGNORE_CASE).find(input)
            ?: return null

        val dayToken = match.groupValues[1].lowercase(Locale.US)
        val timeToken = match.groupValues.getOrNull(2)?.trim().orEmpty()
        val base = startOfDay(Calendar.getInstance())
        if (dayToken == "tomorrow") {
            base.add(Calendar.DAY_OF_YEAR, 1)
        }

        if (timeToken.isBlank()) {
            return ParsedDateTime(
                startTimeMillis = base.timeInMillis,
                endTimeMillis = base.timeInMillis + ALL_DAY_DURATION_MS,
                isAllDay = true
            )
        }

        val time = parseTimeOfDay(timeToken) ?: return null
        base.set(Calendar.HOUR_OF_DAY, time.first)
        base.set(Calendar.MINUTE, time.second)
        return ParsedDateTime(
            startTimeMillis = base.timeInMillis,
            endTimeMillis = base.timeInMillis + DEFAULT_EVENT_DURATION_MS,
            isAllDay = false
        )
    }

    private fun parseWeekdayDateTime(input: String): ParsedDateTime? {
        val match = Regex(
            "^(?:next\\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday)(?:\\s+at\\s+(.+))?$",
            RegexOption.IGNORE_CASE
        ).find(input) ?: return null

        val weekdayToken = match.groupValues[1].lowercase(Locale.US)
        val timeToken = match.groupValues.getOrNull(2)?.trim().orEmpty()
        val targetDay = when (weekdayToken) {
            "monday" -> Calendar.MONDAY
            "tuesday" -> Calendar.TUESDAY
            "wednesday" -> Calendar.WEDNESDAY
            "thursday" -> Calendar.THURSDAY
            "friday" -> Calendar.FRIDAY
            "saturday" -> Calendar.SATURDAY
            else -> Calendar.SUNDAY
        }

        val calendar = startOfDay(Calendar.getInstance())
        while (calendar.get(Calendar.DAY_OF_WEEK) != targetDay) {
            calendar.add(Calendar.DAY_OF_YEAR, 1)
        }
        if (calendar.timeInMillis < System.currentTimeMillis()) {
            calendar.add(Calendar.DAY_OF_YEAR, 7)
        }

        if (timeToken.isBlank()) {
            return ParsedDateTime(
                startTimeMillis = calendar.timeInMillis,
                endTimeMillis = calendar.timeInMillis + ALL_DAY_DURATION_MS,
                isAllDay = true
            )
        }

        val time = parseTimeOfDay(timeToken) ?: return null
        calendar.set(Calendar.HOUR_OF_DAY, time.first)
        calendar.set(Calendar.MINUTE, time.second)
        return ParsedDateTime(
            startTimeMillis = calendar.timeInMillis,
            endTimeMillis = calendar.timeInMillis + DEFAULT_EVENT_DURATION_MS,
            isAllDay = false
        )
    }

    private fun parseCalendarDateTime(input: String): ParsedDateTime? {
        val match = Regex("^(.+?)(?:\\s+at\\s+(.+))?$", RegexOption.IGNORE_CASE).find(input) ?: return null
        val dateToken = match.groupValues[1].trim()
        val timeToken = match.groupValues.getOrNull(2)?.trim().orEmpty()

        val datePatterns = listOf("MMMM d, yyyy", "MMMM d yyyy", "MMM d, yyyy", "MMM d yyyy", "M/d/yyyy", "M/d")
        for (pattern in datePatterns) {
            val formatter = SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
            val parsedDate = formatter.parse(dateToken) ?: continue
            val calendar = Calendar.getInstance().apply { time = parsedDate }
            if (pattern == "M/d") {
                calendar.set(Calendar.YEAR, Calendar.getInstance().get(Calendar.YEAR))
            }
            val start = startOfDay(calendar)

            if (timeToken.isBlank()) {
                return ParsedDateTime(
                    startTimeMillis = start.timeInMillis,
                    endTimeMillis = start.timeInMillis + ALL_DAY_DURATION_MS,
                    isAllDay = true
                )
            }

            val time = parseTimeOfDay(timeToken) ?: return null
            start.set(Calendar.HOUR_OF_DAY, time.first)
            start.set(Calendar.MINUTE, time.second)
            return ParsedDateTime(
                startTimeMillis = start.timeInMillis,
                endTimeMillis = start.timeInMillis + DEFAULT_EVENT_DURATION_MS,
                isAllDay = false
            )
        }

        return null
    }

    private fun parseTimeOfDay(input: String): Pair<Int, Int>? {
        val normalized = input.trim().lowercase(Locale.US).replace(".", "")
        return when (normalized) {
            "noon" -> 12 to 0
            "midnight" -> 0 to 0
            else -> {
                val patterns = listOf("h:mm a", "h a", "ha", "H:mm", "HH:mm")
                for (pattern in patterns) {
                    val formatter = SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
                    val parsedDate = formatter.parse(normalized) ?: continue
                    val calendar = Calendar.getInstance().apply { time = parsedDate }
                    return calendar.get(Calendar.HOUR_OF_DAY) to calendar.get(Calendar.MINUTE)
                }
                parseWordTime(normalized)
            }
        }
    }

    private fun parseWordTime(input: String): Pair<Int, Int>? {
        val normalized = input
            .replace("-", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val parts = normalized.split(" ")
        if (parts.isEmpty()) return null

        val meridiem = parts.last().takeIf { it == "am" || it == "pm" }
        val coreParts = if (meridiem != null) parts.dropLast(1) else parts
        if (coreParts.isEmpty()) return null

        val numberWords = mapOf(
            "zero" to 0,
            "one" to 1,
            "two" to 2,
            "three" to 3,
            "four" to 4,
            "five" to 5,
            "six" to 6,
            "seven" to 7,
            "eight" to 8,
            "nine" to 9,
            "ten" to 10,
            "eleven" to 11,
            "twelve" to 12,
            "thirteen" to 13,
            "fourteen" to 14,
            "fifteen" to 15,
            "sixteen" to 16,
            "seventeen" to 17,
            "eighteen" to 18,
            "nineteen" to 19,
            "twenty" to 20,
            "thirty" to 30,
            "forty" to 40,
            "fifty" to 50
        )

        fun parseNumber(words: List<String>): Int? {
            if (words.isEmpty()) return null
            if (words.size == 1) return numberWords[words[0]]
            if (words.size == 2) {
                val tens = numberWords[words[0]] ?: return null
                val ones = numberWords[words[1]] ?: return null
                return tens + ones
            }
            return null
        }

        val hour = numberWords[coreParts.first()] ?: return null
        val minute = when {
            coreParts.size == 1 -> 0
            coreParts.size >= 2 -> {
                if (coreParts[1] == "oh" && coreParts.size >= 3) {
                    parseNumber(coreParts.subList(2, 3))
                } else {
                    parseNumber(coreParts.drop(1))
                }
            }
            else -> return null
        } ?: return null

        if (minute !in 0..59) return null

        val hour24 = when (meridiem) {
            "am" -> if (hour == 12) 0 else hour
            "pm" -> if (hour in 1..11) hour + 12 else hour
            else -> hour
        }

        if (hour24 !in 0..23) return null
        return hour24 to minute
    }

    private fun parseDurationSeconds(input: String): Int? {
        val normalized = input
            .trim()
            .lowercase(Locale.US)
            .replace("-", " ")
            .replace(Regex("\\s+"), " ")

        if (normalized.isEmpty()) return null

        val compactMatch = Regex("^(\\d+)\\s*(h|hr|hrs|hour|hours|m|min|mins|minute|minutes|s|sec|secs|second|seconds)$")
            .find(normalized)
        if (compactMatch != null) {
            val value = compactMatch.groupValues[1].toIntOrNull() ?: return null
            val unit = compactMatch.groupValues[2]
            return when {
                unit.startsWith("h") -> value * 3600
                unit.startsWith("m") -> value * 60
                else -> value
            }
        }

        val tokenRegex = Regex("(\\d+)\\s*(hours?|hrs?|minutes?|mins?|seconds?|secs?|h|m|s)")
        val matches = tokenRegex.findAll(normalized).toList()
        if (matches.isEmpty()) return null

        var totalSeconds = 0
        for (match in matches) {
            val value = match.groupValues[1].toIntOrNull() ?: return null
            val unit = match.groupValues[2]
            totalSeconds += when {
                unit.startsWith("h") -> value * 3600
                unit.startsWith("m") -> value * 60
                else -> value
            }
        }

        return if (totalSeconds > 0) totalSeconds else null
    }

    private fun formatDurationFromSeconds(totalSeconds: Int): String {
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        val parts = mutableListOf<String>()

        if (hours > 0) {
            parts.add("$hours hour${if (hours == 1) "" else "s"}")
        }
        if (minutes > 0) {
            parts.add("$minutes minute${if (minutes == 1) "" else "s"}")
        }
        if (seconds > 0 || parts.isEmpty()) {
            parts.add("$seconds second${if (seconds == 1) "" else "s"}")
        }

        return parts.joinToString(" ")
    }

    private fun startOfDay(calendar: Calendar): Calendar {
        return (calendar.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
    }

    private fun ensureCalendarReadPermissionMessage(): String? {
        val status = permissionHelper.checkAndRequestPermissions(
            permissions = listOf(Manifest.permission.READ_CALENDAR),
            explanation = "DigiEye needs calendar permission to read your events. The system will ask you now.",
            requestKey = CALENDAR_READ_REQUEST_KEY
        )
        return permissionHelper.buildStatusMessage(
            status = status,
            requestedMessage = "DigiEye needs calendar permission to do that. The system should ask you now.",
            deniedMessage = "I need calendar permission to do that. You can enable it in Settings."
        )
    }

    private fun ensureCalendarWritePermissionMessage(): String? {
        val status = permissionHelper.checkAndRequestPermissions(
            permissions = listOf(
                Manifest.permission.READ_CALENDAR,
                Manifest.permission.WRITE_CALENDAR
            ),
            explanation = "DigiEye needs calendar permission to create events and reminders. The system will ask you now.",
            requestKey = CALENDAR_WRITE_REQUEST_KEY
        )
        return permissionHelper.buildStatusMessage(
            status = status,
            requestedMessage = "DigiEye needs calendar permission to do that. The system should ask you now.",
            deniedMessage = "I need calendar permission to do that. You can enable it in Settings."
        )
    }
}
