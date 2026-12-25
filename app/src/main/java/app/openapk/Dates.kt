package app.openapk

import android.os.Build
import androidx.annotation.RequiresApi
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 日期工具：API 26+ 沿用 java.time，API 23–25 退回 SimpleDateFormat / Calendar，免引 desugaring 库。 */
object Dates {
    private const val ISO_DAY = "yyyy-MM-dd"
    private const val DAY_MS = 86_400_000L

    @RequiresApi(26)
    private fun ld(s: String): LocalDate = LocalDate.parse(s.take(10))

    private fun parse(s: String): Date? = runCatching {
        SimpleDateFormat(ISO_DAY, Locale.US).apply { isLenient = false }.parse(s.take(10))
    }.getOrNull()

    fun today(): String =
        if (Build.VERSION.SDK_INT >= 26) LocalDate.now().toString()
        else SimpleDateFormat(ISO_DAY, Locale.US).format(Date())

    /** 与 LocalDate.toEpochDay 同口径（UTC 零点起算的天数），用于「同一天」判断 */
    fun todayEpochDay(): Long =
        if (Build.VERSION.SDK_INT >= 26) LocalDate.now().toEpochDay()
        else epochDay(today())

    fun epochDay(s: String): Long {
        val p = s.take(10).split("-")
        if (p.size != 3) return 0L
        val y = p[0].toIntOrNull() ?: return 0L
        val m = p[1].toIntOrNull() ?: return 0L
        val d = p[2].toIntOrNull() ?: return 0L
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US)
        cal.clear()
        cal.set(y, m - 1, d)
        return Math.floorDiv(cal.timeInMillis, DAY_MS)
    }

    fun minusDays(s: String, days: Long): String =
        if (Build.VERSION.SDK_INT >= 26) ld(s).minusDays(days).toString()
        else {
            val dt = parse(s) ?: return ""
            val cal = Calendar.getInstance(Locale.US)
            cal.time = dt
            cal.add(Calendar.DAY_OF_YEAR, -days.toInt())
            SimpleDateFormat(ISO_DAY, Locale.US).format(cal.time)
        }

    fun daysBetween(from: String, to: String): Long? = runCatching {
        if (Build.VERSION.SDK_INT >= 26) ChronoUnit.DAYS.between(ld(from), ld(to))
        else epochDay(to.take(10)) - epochDay(from.take(10))
    }.getOrNull()

    fun format(pattern: String, d: String): String =
        if (Build.VERSION.SDK_INT >= 26) ld(d).format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
        else {
            val dt = parse(d) ?: return d.take(10)
            SimpleDateFormat(pattern, Locale.getDefault()).format(dt)
        }
}
