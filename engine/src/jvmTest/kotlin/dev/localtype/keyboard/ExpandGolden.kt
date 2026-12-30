package dev.localtype.keyboard

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import java.io.File
import java.security.MessageDigest

/**
 * Writes `web/chime/test/expand-keyboard-golden.json`, which holds the JavaScript copy of this search
 * (`web/chime/expand/expand.js`) to the Kotlin one: `./gradlew --offline :engine:writeExpandGolden` from the
 * repository root, after any change to [InitialsSearch] or the names list. The inputs are the file's own: each case's
 * `short` and `context` are read from it and its results written again, so a new input is one more
 * `{"short": "...", "context": ""}` in `cases` before the run.
 */
object ExpandGolden {
    private const val N = 10
    private val gson = GsonBuilder().disableHtmlEscaping().create()

    @JvmStatic
    fun main(args: Array<String>) {
        val (goldenPath, modelPath, namesPath) = args
        val golden = File(goldenPath)
        val inputs = JsonParser.parseString(golden.readText()).asJsonObject.getAsJsonArray("cases")
            .map { it.asJsonObject["short"].asString to it.asJsonObject["context"].asString }
        require(inputs.distinct().size == inputs.size) { "an input is listed twice" }
        val model = File(modelPath).readBytes()
        val names = File(namesPath).readBytes()
        val search = InitialsSearch(CifgModel.load(model), InitialsSearch.namesOf(names.decodeToString().lineSequence()))
        val variants = linkedMapOf(
            "keyboard" to InitialsSearch.Options.KEYBOARD,
            "app" to InitialsSearch.Options.KEYBOARD.copy(dropEchoes = false, capitalizeFirst = false),
        )
        val out = StringBuilder()
        fun field(name: String, value: String) = out.append(" ").append(gson.toJson(name)).append(": ").append(gson.toJson(value)).append(",\n")
        out.append("{\n")
        field("generator", "LocalType's Kotlin InitialsSearch (engine/src/jvmMain), float32 on the JVM")
        field("method", "`./gradlew --offline :engine:writeExpandGolden` (engine/src/jvmTest/kotlin/dev/localtype/keyboard/ExpandGolden.kt) " +
            "reads each case's short and context from this file, calls InitialsSearch(CifgModel.load(cifg_int8.bin), the names " +
            "in expand_names_en.txt).expand(short, context, $N, options) for each variant and writes what it returned.")
        field("cifg_int8.bin", sha256(model))
        field(InitialsSearch.NAMES_ASSET, sha256(names))
        out.append(" \"n\": $N,\n")
        out.append(" \"variants\": {")
        out.append("\"keyboard\":").append(gson.toJson("InitialsSearch.Options.KEYBOARD: beam 32, alpha 0.5, fixes, asTyped, nameSlots, " +
            "dropEchoes, capitalizeFirst, and from 0.5.70 blockNames, spelledNames, plainSingles, now preserveWords")).append(",")
        out.append("\"app\":").append(gson.toJson("KEYBOARD.copy(dropEchoes = false, capitalizeFirst = false): what ExpandWorker searches, " +
            "before ExpandRequest.choose, for a run that does not start a sentence")).append("},\n")
        field("inputs", "The 63 distinct inputs of engine/src/jvmTest/resources/initials-search-chime2.json, then the KEYBOARD inputs of " +
            "InitialsSearchTest.kt, a few more short forms and contexts, its odd inputs, and from 0.5.70 inputs for names typed as " +
            "lowercase initials, spelled-out names and one-letter tokens. Also check literals and mixed initials.")
        field("fields", "display and inserted only when they differ from text and display; slots only when nonzero; expanded only when false; spelled only when true")
        out.append(" \"cases\": [\n")
        var results = 0
        for ((index, input) in inputs.withIndex()) {
            val (short, context) = input
            out.append("  {\"short\": ").append(gson.toJson(short)).append(", \"context\": ").append(gson.toJson(context)).append(",\n")
            for ((v, entry) in variants.entries.withIndex()) {
                val found = requireNotNull(search.expand(short, context, N, entry.value))
                results += found.size
                out.append("   ").append(gson.toJson(entry.key)).append(": [")
                if (found.isNotEmpty()) out.append("\n")
                for ((i, r) in found.withIndex()) {
                    out.append("    {\"text\":").append(gson.toJson(r.text))
                    if (r.display != r.text) out.append(",\"display\":").append(gson.toJson(r.display))
                    if (r.inserted != r.display) out.append(",\"inserted\":").append(gson.toJson(r.inserted))
                    out.append(",\"score\":").append(r.score)
                    if (r.slots != 0) out.append(",\"slots\":").append(r.slots)
                    if (!r.expanded) out.append(",\"expanded\":false")
                    if (r.spelled) out.append(",\"spelled\":true")
                    out.append(if (i < found.size - 1) "},\n" else "}\n   ")
                }
                out.append(if (v < variants.size - 1) "],\n" else "]\n  }")
            }
            out.append(if (index < inputs.size - 1) ",\n" else "\n")
        }
        out.append(" ]\n}\n")
        // What was written must read back as JSON with every input.
        require(JsonParser.parseString(out.toString()).asJsonObject.getAsJsonArray("cases").size() == inputs.size)
        golden.writeText(out.toString())
        println("${inputs.size} inputs, ${variants.size} variants, $results ranked results -> $goldenPath")
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
