/*
 * TagRediscovery.kt
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package au.id.micolous.metrodroid.card

import android.nfc.Tag
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Passes tags that reader mode finds again during a read to the transceiver.
 *
 * Android gives up on a card after a single failed command. Some newer FeliCa cards (seen on a
 * 2026 ICOCA, IC type 0x4D) fail about one command in six on some phones, but are found again
 * a moment later. While a read is running, [au.id.micolous.metrodroid.activity.ReadingTagActivity]
 * hands every tag it finds to this queue, so the read can reconnect and carry on.
 */
object TagRediscovery {
    @Volatile
    var enabled = false
        set(value) {
            field = value
            queue.clear()
        }

    /** Restarts NFC discovery, which makes Android look for the card again straight away. */
    @Volatile
    var restartDiscovery: (() -> Unit)? = null

    private val queue = LinkedBlockingQueue<Tag>()

    fun offer(tag: Tag) {
        if (enabled) queue.offer(tag)
    }

    /**
     * Waits for a tag with the given ID to be found again.
     *
     * @return The new tag, or null if it wasn't found in time.
     */
    fun await(id: ByteArray): Tag? {
        if (!enabled) return null
        for (attempt in 0..MAX_RESTARTS) {
            if (attempt > 0) restartDiscovery?.invoke()
            val deadline = System.currentTimeMillis() + (if (attempt == 0) WAIT_MS else RESTART_WAIT_MS)
            while (true) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                val t = queue.poll(left, TimeUnit.MILLISECONDS) ?: break
                if (t.id.contentEquals(id)) return t
            }
        }
        return null
    }

    // Android usually finds the card again within about 160 ms.
    private const val WAIT_MS = 400L
    private const val RESTART_WAIT_MS = 800L
    private const val MAX_RESTARTS = 3
}
