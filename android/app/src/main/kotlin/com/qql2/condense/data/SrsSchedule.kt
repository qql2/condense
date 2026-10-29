package com.qql2.condense.data

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/**
 * 四档评分（Anki 同款）+ 调度核心。逐行对照 Rust `writeback.rs` 的 D9 表。
 *
 * **这是一次会改变磁盘数据的纯函数**——所以参数表必须与 PC 端逐字一致：
 * 同一张卡在手机上评「记得」和在电脑上评「记得」，排出来的 due 必须是同一天。
 * 差一天用户看不出来，但「手机说的和电脑说的不一样」一旦发生，两边就都没法信了。
 *
 * | 评分 | ease | interval | due |
 * |---|---|---|---|
 * | 忘了 | −0.20（下限 1.3） | 重置 0 | 明天（Anki 的 lapse：间隔重置，快速再测） |
 * | 有点难 | −0.15（下限 1.3） | max(1, ×1.2) | 今天 + interval |
 * | 记得 | 不变 | max(1, ×ease)（首评 1） | 今天 + interval |
 * | 太简单 | +0.15（上限 3.0） | max(1, ×ease×1.3)（首评 4） | 今天 + interval |
 */
enum class Rating(val wire: String, val label: String) {
    FORGOT("forgot", "忘了"),
    HARD("hard", "有点难"),
    GOOD("good", "记得"),
    EASY("easy", "太简单");

    companion object {
        fun parse(s: String): Rating? = entries.firstOrNull { it.wire == s }
    }
}

/** 上海时区。PC 端 `now_shanghai()` 是硬编码 +8h，这里固定同一个时区——
 *  用户把手机时区改了，排期也不能跟着漂（due 是「上海日期」口径）。 */
private val SHANGHAI = ZoneId.of("Asia/Shanghai")

/** 今天（上海日期，YYYY-MM-DD）。 */
fun todayShanghai(): String = LocalDate.now(SHANGHAI).toString()

/** 完整时间戳（上海，YYYY-MM-DDTHH:MM）——与 Rust `now_shanghai` 同格式。
 *  写进脚注的 `at` 和 built 的 `at`，格式差一个字符就是无意义的 diff。 */
fun nowShanghai(): String =
    LocalDateTime.now(SHANGHAI).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"))

/** 上海时间 + hours 小时（埋卡 snooze 用），格式与 Rust 一致：YYYY-MM-DDTHH:MM。 */
fun shanghaiInHours(hours: Long): String =
    LocalDateTime.now(SHANGHAI).plusHours(hours).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"))

/**
 * YYYY-MM-DD 加 N 天。解析失败**原样返回**——宁可 due 不动，
 * 也不要把节点文件写坏（与 Rust 同一条纪律）。
 *
 * 不抄 Rust 的 Hinnant 算法：`java.time.LocalDate` 是同一套公历规则，
 * 跨月/跨年/闰年都由它保证；抄算法反而多一份要对照的实现。
 */
fun datePlusDays(date: String, days: Long): String {
    val d = runCatching { LocalDate.parse(date) }.getOrNull() ?: return date
    return d.plusDays(days).toString()
}

/** 调度核心（纯函数，D9 表的直接翻译）。today 只用于算 due。 */
fun scheduleSrs(srs: Srs, rating: Rating, today: String): Srs {
    var ease = srs.ease
    val interval: Double = when (rating) {
        Rating.FORGOT -> {
            ease = maxOf(ease - 0.20, 1.3)
            0.0
        }

        Rating.HARD -> {
            ease = maxOf(ease - 0.15, 1.3)
            if (srs.interval < 1.0) 1.0 else (srs.interval * 1.2).roundToInt().toDouble()
        }

        Rating.GOOD -> {
            if (srs.interval < 1.0) 1.0 else (srs.interval * srs.ease).roundToInt().toDouble()
        }

        Rating.EASY -> {
            ease = minOf(ease + 0.15, 3.0)
            if (srs.interval < 1.0) 4.0 else (srs.interval * srs.ease * 1.3).roundToInt().toDouble()
        }
    }
    // 「忘了」interval 归零但明天就来；其余三档 due = 今天 + interval（首评 1/4 天落在表里）
    val days = if (rating == Rating.FORGOT) 1L else interval.coerceAtLeast(1.0).toLong()
    return Srs(
        due = datePlusDays(today, days),
        // 真评分清掉埋卡——调度事件覆盖队列行为
        snooze = null,
        interval = interval,
        ease = ease,
        reps = srs.reps + 1.0,
    )
}
