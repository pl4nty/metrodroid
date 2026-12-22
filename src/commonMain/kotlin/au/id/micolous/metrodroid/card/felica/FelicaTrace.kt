package au.id.micolous.metrodroid.card.felica

/**
 * Test-build only: keeps a timed trace of FeliCa commands so that it can be saved with the card
 * dump, for debugging cards on phones without adb.
 */
object FelicaTrace {
    private val lines = mutableListOf<String>()
    private var start = kotlin.time.TimeSource.Monotonic.markNow()

    fun now(): Long = start.elapsedNow().inWholeMilliseconds

    fun clear() {
        lines.clear()
        start = kotlin.time.TimeSource.Monotonic.markNow()
    }

    fun add(line: String) {
        if (lines.size < 2000) lines.add("t=${now()} $line")
    }

    fun snapshot(): List<String> = lines.toList()
}
