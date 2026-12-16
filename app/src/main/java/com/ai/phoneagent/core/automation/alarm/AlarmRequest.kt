package com.ai.phoneagent.core.automation.alarm

import android.app.Activity
import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * An explicit, one-off alarm. Missing times stay unset until the person chooses one.
 * A supplied day is fixed when parsing, even if the confirmation crosses midnight.
 */
class AlarmRequest private constructor(
    val initialTime: LocalTime?,
    val date: LocalDate?,
    internal val verifyList: Boolean = false,
) {
    companion object {
        // Preserve an explicit clock launch or a requested background display. Bind only a
        // complete, one-off create request, never a stray time from a longer instruction.
        internal fun forEditor(goal: String, today: LocalDate = LocalDate.now()): AlarmRequest? {
            if (goal.length > 128) return null
            val text = Normalizer.normalize(goal, Normalizer.Form.NFKC).filterNot(Char::isWhitespace)
            val request = text.replaceFirst(openClock, "")
            // Bind the entire workflow, not an isolated time or the word "新建".
            // Extra actions, modifications, negations and repeating days fail closed.
            createAndVerify.matchEntire(request)?.let { match ->
                val whenText = match.groupValues[1]
                val parsed = parse("新建一个${whenText}的闹钟", today) ?: return null
                return AlarmRequest(parsed.initialTime ?: return null, parsed.date, verifyList = true)
            }
            return parse(request, today)?.takeIf { it.initialTime != null }
        }

        fun parse(instruction: String, today: LocalDate = LocalDate.now()): AlarmRequest? {
            if (instruction.length > 96) return null
            val text = Normalizer.normalize(instruction, Normalizer.Form.NFKC)
                .filterNot(Char::isWhitespace)
                .replace("今早", "今天早上").replace("明早", "明天早上")
                .replace("今晚", "今天晚上").replace("明晚", "明天晚上")
            val command = commandPattern.matchEntire(text) ?: return null
            // "明天早上定个七点的闹钟" and "定个闹钟，明天早上七点" express the same slots.
            val whenText = command.groupValues.drop(1).joinToString("")
            val (day, period, clock) = whenPattern.matchEntire(whenText)?.destructured ?: return null
            val date = when (day) {
                "今天" -> today
                "明天" -> today.plusDays(1)
                else -> null
            }
            val time = if (clock.isEmpty()) null else parseClock(clock, period) ?: return null
            return AlarmRequest(time, date)
        }
    }

    /** ACTION_SET_ALARM can represent the next occurrence only, unless it repeats on weekdays. */
    internal fun nextOccurrence(time: LocalTime, now: LocalDateTime): LocalDateTime? {
        if (time.second != 0 || time.nano != 0) return null
        val today = now.toLocalDate()
        val next = if (time.isAfter(now.toLocalTime())) today else today.plusDays(1)
        if (date != null && next != date) return null
        return next.atTime(time)
    }

    fun handoff(activity: Activity, time: LocalTime): AlarmHandoff =
        sendAlarm(this, time, LocalDateTime.now(), activity, activity::startActivity)
}

// Match the entire instruction. Negation, deletion, edits, recurrence, reminders, extra steps
// and questions are deliberately outside this local command's grammar.
private const val number = "(?:[0-9]{1,2}|[零〇一二两三四五六七八九十]{1,3})"
private const val clockPart = "(?:[0-9]{1,2}:[0-9]{2}|$number[点时](?:整|钟|半|一刻|三刻|${number}分?)?)"
private const val periodPart = "(?:凌晨|早上|早晨|上午|中午|下午|傍晚|晚上)"
private const val timePhrase = "(?:今天|明天)?$periodPart?$clockPart?"
private val whenPattern = Regex("(今天|明天)?($periodPart)?($clockPart)?")
private val openClock = Regex(
    "^请?(?:帮我|给我)?(?:打开|进入)(?:(?:手机|系统)(?:自带)?的?)?(?:时钟|闹钟)(?:应用|App|APP)?(?:后)?[,]?(?:然后|并且|并|再)?",
)
private val createAndVerify = Regex(
    "(?:进入闹钟(?:页面|列表|页)?,?)?(?:新建|添加|创建)(?:一个|个)?闹钟,?" +
        "(?:时间)?(?:设置为|设为|为|定在|设置在)?((?:今天|明天)?$periodPart?$clockPart),?" +
        "(?:重复(?:方式)?(?:设置为|设为|为)?(?:仅一次|只响一次|仅响一次|不重复)(?:\\(不重复\\))?,?)?" +
        "保存(?:后|并|,)?(?:返回|回到)闹钟列表,?(?:再|并|并且)?(?:确认|核实)(?:该|这个)?闹钟已(?:创建|添加|保存)(?:成功)?[。!]*",
)
private const val clockApp = "(?:(?:用|使用|在)(?:系统|手机(?:自带的?)?)?时钟(?:应用)?(?:里|中)?)?"
private val commandPattern = Regex(
    "请?(?:帮我|给我|我想|帮忙|麻烦)?$clockApp(?:在)?($timePhrase)" +
        "(?:设置|设定|预定|新建|创建|添加|定|订|设|加)(?:一下)?(?:一个|个)?(?:在)?($timePhrase)" +
        "的?闹[钟铃][,:]?(?:定在|设为|设在|时间[是为]?[:]?|设置在)?($timePhrase)吧?[。!]*",
)

private val numericInput = Regex("([0-9]{1,2}):?([0-9]{2})")

/** Accept the numeric keypad's 730/0730 as well as a pasted 07:30. Never truncate invalid input. */
internal fun parseAlarmInput(input: String): LocalTime? {
    val (hour, minute) = numericInput.matchEntire(input.trim().replace('：', ':'))?.destructured ?: return null
    if (hour.toInt() > 23 || minute.toInt() > 59) return null
    return LocalTime.of(hour.toInt(), minute.toInt())
}

private fun parseClock(clock: String, period: String): LocalTime? {
    val parts = clock.split(':', '点', '时', limit = 2)
    val hour = parseNumber(parts.first()) ?: return null
    val minute = when (val suffix = parts.last()) {
        "", "整", "钟" -> 0
        "一刻" -> 15
        "半" -> 30
        "三刻" -> 45
        else -> parseNumber(suffix.removeSuffix("分")) ?: return null
    }
    val adjustedHour = when (period) {
        "" -> hour
        "凌晨", "早上", "早晨", "上午" -> hour.takeIf { it < 12 }
        "中午" -> when (hour) {
            11, 12, 13, 14 -> hour
            1, 2 -> hour + 12
            else -> null
        }
        "下午", "傍晚", "晚上" -> when (hour) {
            in 1..11 -> hour + 12
            in 13..23 -> hour
            else -> null
        }
        else -> null
    } ?: return null
    if (adjustedHour !in 0..23 || minute !in 0..59) return null
    return LocalTime.of(adjustedHour, minute)
}

private fun parseNumber(value: String): Int? {
    value.toIntOrNull()?.let { return it }
    val digits = value.replace('两', '二').replace('〇', '零')
    fun digit(c: Char) = "零一二三四五六七八九".indexOf(c).takeIf { it >= 0 }
    return when {
        digits == "十" -> 10
        digits.length == 1 -> digit(digits[0])
        digits.length == 2 && digits[0] == '零' -> digit(digits[1])
        digits.length == 2 && digits[0] == '十' -> digit(digits[1])?.plus(10)
        digits.length in 2..3 && digits[1] == '十' -> {
            val tens = digit(digits[0])?.takeIf { it > 0 } ?: return null
            val ones = if (digits.length == 2) 0 else digit(digits[2]) ?: return null
            tens * 10 + ones
        }
        else -> null
    }
}
