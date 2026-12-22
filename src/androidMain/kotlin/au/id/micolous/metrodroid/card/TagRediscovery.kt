package au.id.micolous.metrodroid.card

import android.nfc.Tag
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Test build: hands tags that reader mode discovers again during a read to the transceiver, so it
 * can reconnect after Android drops a card on a single RF error.
 */
object TagRediscovery {
    @Volatile
    var enabled = false
    private val queue = LinkedBlockingQueue<Tag>()

    fun clear() = queue.clear()

    fun offer(tag: Tag) {
        if (enabled) queue.offer(tag)
    }

    fun await(timeoutMs: Long): Tag? = if (enabled) queue.poll(timeoutMs, TimeUnit.MILLISECONDS) else null

    /** Restarts NFC discovery (set by the activity that owns reader mode). */
    @Volatile
    var restarter: (() -> Unit)? = null
}
