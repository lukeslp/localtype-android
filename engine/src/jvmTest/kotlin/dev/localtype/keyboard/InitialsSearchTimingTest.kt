package dev.localtype.keyboard

import java.util.Locale
import kotlin.math.ceil
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class InitialsSearchTimingTest {
    /** Run with LOCALTYPE_TIME_INITIALS=1 ./gradlew --offline :engine:jvmTest --rerun --tests '*InitialsSearchTimingTest'. */
    @Test fun desktopTiming() {
        assumeTrue(System.getenv("LOCALTYPE_TIME_INITIALS") == "1")
        val search = InitialsSearch(chime2)
        val inputs = listOf("wdywtg", "ty", "wdy want tg", "a7:30", "omw")
        val widths = listOf(8, 16, 32)
        val samples = widths.associateWith { ArrayList<Double>() }
        // Two warm-up passes and eight measured passes per input and width. Rotate widths
        // between passes so later widths do not systematically get a warmer JVM.
        repeat(10) { pass ->
            for (index in widths.indices) {
                val width = widths[(index + pass) % widths.size]
                for (short in inputs) {
                    val start = System.nanoTime()
                    val result = search.expand(short, beam = width)
                    val elapsed = System.nanoTime() - start
                    assertTrue(result.isNotEmpty())
                    if (pass >= 2) samples.getValue(width).add(elapsed / 1e6)
                }
            }
        }
        for ((width, times) in samples) {
            times.sort()
            val median = (times[times.size / 2 - 1] + times[times.size / 2]) / 2
            val p95 = times[ceil(times.size * 0.95).toInt() - 1]
            println(String.format(Locale.ROOT, "Desktop JVM, beam %d, %d searches, median %.2f ms, p95 %.2f ms",
                width, times.size, median, p95))
        }
    }
}
