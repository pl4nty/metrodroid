/*
 * AndroidCardTransceiver.kt
 *
 * Copyright 2018-2019 Michael Farrell <micolous+git@gmail.com>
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
import android.nfc.TagLostException
import android.nfc.tech.*
import au.id.micolous.metrodroid.card.felica.FelicaTransceiver
import au.id.micolous.metrodroid.util.ImmutableByteArray
import au.id.micolous.metrodroid.util.getErrorMessage
import au.id.micolous.metrodroid.util.toImmutable
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

fun <T>wrapAndroidExceptions(f: () -> T): T {
    try {
        return f()
    } catch (e: TagLostException) {
        throw CardLostException(getErrorMessage(e), e)
    } catch (e: SecurityException) {
        // "Tag ... is out of date": the card was found again since we connected.
        throw CardLostException(getErrorMessage(e), e)
    } catch (e: IOException) {
        throw CardTransceiveException(getErrorMessage(e), e)
    }
}

abstract class AndroidCardTransceiver<T: TagTechnology>
    (protected var tag: Tag, private val opener: (Tag) -> T?): CardTransceiver, Closeable {
    final override var uid: ImmutableByteArray? = null
        private set

    protected var protocol: T? = null

    fun connect() {
        close()

        try {
            val prot = opener(tag) ?: throw CardProtocolUnsupportedException("FeliCa")

            prot.connect()
            this.protocol = prot
            this.uid = tag.id.toImmutable()
            postConnect()
        } catch (e: Exception) {
            close()
        }
    }

    override fun reconnect() {
        connect()
    }

    override fun close() {
        val prot = this.protocol
        this.protocol = null
        try {
            if (prot?.isConnected == true) {
                prot.close()
            }
        } catch (e: Exception) {
            // IOException, or SecurityException if the tag is out of date.
        }
    }

    open fun postConnect() {}
}


/**
 * Wrapper for Android's [Tag] class, to implement the [CardTransceiver] interface.
 */
class AndroidFelicaTransceiver(tag: Tag) : FelicaTransceiver,
    AndroidCardTransceiver<NfcF>(tag, NfcF::get) {
    override var defaultSystemCode: Int? = null
        private set
    override var pmm: ImmutableByteArray? = null
        private set

    override fun postConnect() {
        this.defaultSystemCode = protocol?.systemCode?.toImmutable()?.byteArrayToInt()
        this.pmm = protocol?.manufacturer?.toImmutable()
    }

    override fun transceive(data: ImmutableByteArray): ImmutableByteArray {
        var tries = 0
        while (true) {
            try {
                val prot = protocol ?: throw CardLostException("Not connected")
                return wrapAndroidExceptions { prot.transceive(data.dataCopy) }.toImmutable()
            } catch (e: CardLostException) {
                // Some FeliCa cards (a 2026 ICOCA) drop commands on some phones, and Android then
                // gives up on the card. Reader mode usually finds it again within 200 ms.
                if (++tries > MAX_TRIES) throw e
                tag = TagRediscovery.await(tag.id) ?: throw e
                connect()
            }
        }
    }

    companion object {
        private const val MAX_TRIES = 8
    }
}

/** Tags that reader mode finds again during a read, so [AndroidFelicaTransceiver] can carry on. */
object TagRediscovery {
    private val queue = LinkedBlockingQueue<Tag>()

    /** Restarts reader mode, so Android looks for the card again straight away. */
    @Volatile
    var restart: (() -> Unit)? = null

    fun offer(tag: Tag) = queue.offer(tag)

    fun clear() = queue.clear()

    /** Waits for the card with [id] to be found again, restarting discovery if it takes a while. */
    fun await(id: ByteArray): Tag? {
        repeat(4) { attempt ->
            if (attempt > 0) restart?.invoke() ?: return null
            val deadline = System.currentTimeMillis() + 500
            while (true) {
                val tag = queue.poll(deadline - System.currentTimeMillis(), TimeUnit.MILLISECONDS) ?: break
                if (tag.id.contentEquals(id)) return tag
            }
        }
        return null
    }
}

/**
 * Wrapper for Android's [Tag] class, to implement the [CardTransceiver] interface.
 */
class AndroidNfcVTransceiver(tag: Tag) : AndroidCardTransceiver<NfcV>(tag, NfcV::get) {
    override fun transceive(data: ImmutableByteArray): ImmutableByteArray =
            wrapAndroidExceptions { protocol!!.transceive(data.dataCopy) }.toImmutable()
}

class AndroidIsoTransceiver(tag: Tag) : AndroidCardTransceiver<IsoDep>(tag, IsoDep::get) {
    override fun transceive(data: ImmutableByteArray): ImmutableByteArray =
            wrapAndroidExceptions { protocol!!.transceive(data.dataCopy)
        }.toImmutable()
}


class AndroidNfcATransceiver(tag: Tag) : AndroidCardTransceiver<NfcA>(tag, NfcA::get) {
    override fun transceive(data: ImmutableByteArray): ImmutableByteArray = wrapAndroidExceptions {
            protocol!!.transceive(data.dataCopy)
        }.toImmutable()
}
