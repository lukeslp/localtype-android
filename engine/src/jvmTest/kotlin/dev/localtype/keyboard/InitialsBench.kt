package dev.localtype.keyboard

import java.io.File

/** Search worker shared by HotSpot and standalone ART. The host starts the fresh VMs and aggregates rows. */
object InitialsBench {
    @JvmStatic
    fun main(args: Array<String>) {
        val (modelPath, inputsPath, width, mode) = args
        val beam = width.toInt()
        // A fifth argument "keyboard" times what the Expand tool runs (InitialsSearch.Options.KEYBOARD) at this width.
        // A sixth is the bundled names list (expand_names_en.txt), read with the index as ExpandWorker reads it.
        val keyboard = args.getOrNull(4) == "keyboard"
        val namesPath = args.getOrNull(5)
        val options = if (keyboard) InitialsSearch.Options.KEYBOARD.copy(beam = beam) else InitialsSearch.Options(beam = beam)
        val inputs = File(inputsPath).readLines()
        require(inputs.size == 30 && inputs.distinct().size == inputs.size && inputs.none { it.isBlank() })
        val coldIndex = mode.takeUnless { it == "warm" }?.toInt()

        val startLoad = System.nanoTime()
        val names = namesPath?.let { File(it).useLines { lines -> InitialsSearch.namesOf(lines) } }.orEmpty()
        val search = InitialsSearch(CifgModel.load(File(modelPath).readBytes()), names)
        fun measure(index: Int, cold: Boolean = false) {
            val start = System.nanoTime()
            val results = requireNotNull(search.expand(inputs[index], "", 5, options))
            val end = System.nanoTime()
            check(results.isNotEmpty()) { "no expansions for ${inputs[index]}" }
            // Fingerprint every ranked string and score outside the timer for before/after comparisons.
            var hash = 1L
            for (result in results) {
                hash = 31 * hash + result.text.hashCode()
                hash = 31 * hash + result.score.toBits()
            }
            println("sample $index ${end - start} $hash ${if (cold) end - startLoad else 0L}")
        }
        if (coldIndex != null) {
            measure(coldIndex, cold = true)
        } else {
            for (short in inputs) search.expand(short, "", 5, options)
            for (i in inputs.indices) measure(i)
        }
        if (File("/proc/self/status").isFile) {
            val hwm = File("/proc/self/status").useLines { lines -> lines.first { it.startsWith("VmHWM:") } }
            val kib = hwm.substringAfter(':').trim().substringBefore(' ').toLong()
            println("peak_kib $kib")
        }
    }
}
