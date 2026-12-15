/*
 * FelicaNoSystemListReaderTest.kt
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
package au.id.micolous.metrodroid.test

import au.id.micolous.metrodroid.card.CardLostException
import au.id.micolous.metrodroid.card.felica.FelicaConsts
import au.id.micolous.metrodroid.card.felica.FelicaReader
import au.id.micolous.metrodroid.card.felica.FelicaTransceiver
import au.id.micolous.metrodroid.transit.suica.SERVICE_SUICA_HISTORY
import au.id.micolous.metrodroid.transit.suica.SERVICE_SUICA_ID
import au.id.micolous.metrodroid.transit.suica.SERVICE_SUICA_INOUT
import au.id.micolous.metrodroid.transit.suica.SYSTEMCODE_SUICA
import au.id.micolous.metrodroid.util.ImmutableByteArray
import kotlin.experimental.or
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A FeliCa Standard card that answers Polling and Read Without Encryption, but not Request
 * System Code, Search Service Code or Request Specification Version.
 *
 * Modelled on a 2026 ICOCA (IC type 0x4D) that Metrodroid read as having no systems.
 */
class VirtualFelicaNoSystemList(
    private val systemCode: Int,
    private val blocks: Map<Int, List<ImmutableByteArray>>,
    private val answersSearchServiceCode: Boolean = false) : FelicaTransceiver {
    override val uid = ImmutableByteArray.fromHex("010101123725a716")
    override val pmm = ImmutableByteArray.fromHex("014d44c28457c2ff")
    override val defaultSystemCode: Int get() = systemCode

    override fun transceive(data: ImmutableByteArray): ImmutableByteArray {
        assertEquals(data[0].toInt() and 0xff, data.size, "Wrong length byte")
        val command = data[1]
        if (command == FelicaConsts.COMMAND_POLLING) {
            val polled = data.byteArrayToInt(2, 2)
            if (polled != systemCode && polled != FelicaConsts.SYSTEMCODE_ANY)
                throw CardLostException("No response to polling")
            return ImmutableByteArray.of(18, FelicaConsts.COMMAND_POLLING or 1) + uid + pmm
        }

        assertEquals(uid, data.sliceOffLen(2, 8))
        val args = data.drop(10)
        return when (command) {
            FelicaConsts.COMMAND_READ_WO_ENCRYPTION -> {
                assertEquals(1, args[0].toInt())
                val service = args.byteArrayToIntReversed(1, 2)
                assertEquals(1, args[3].toInt())
                assertEquals(0x80.toByte(), args[4])
                val blockNo = args[5].toInt() and 0xff
                val block = blocks[service]?.getOrNull(blockNo)
                    ?: return ImmutableByteArray.ofB(13, FelicaConsts.COMMAND_READ_WO_ENCRYPTION or 1) +
                        uid + ImmutableByteArray.ofB(1, 0xa6, 0)
                ImmutableByteArray.ofB(29, FelicaConsts.COMMAND_READ_WO_ENCRYPTION or 1) +
                    uid + ImmutableByteArray.of(0, 0, 1) + block
            }
            FelicaConsts.COMMAND_SEARCH_SERVICECODE -> {
                if (!answersSearchServiceCode)
                    throw CardLostException("No response to search service code")
                val index = args.byteArrayToIntReversed(0, 2)
                val codes = blocks.keys.sorted()
                val code = codes.getOrNull(index - 1) ?: 0xffff
                ImmutableByteArray.ofB(12, FelicaConsts.COMMAND_SEARCH_SERVICECODE or 1) +
                    uid + ImmutableByteArray.ofB(code and 0xff, code shr 8)
            }
            // Request System Code, Request Specification Version and anything else: no reply.
            else -> throw CardLostException("No response to command $command")
        }
    }
}

class FelicaNoSystemListReaderTest {
    private val suicaBlocks = mapOf(
        SERVICE_SUICA_ID to listOf(ImmutableByteArray.fromHex("00000000000000000000000000000000")),
        SERVICE_SUICA_HISTORY to listOf(
            ImmutableByteArray.fromHex("1601000227b5e4b7e4b8b80300000000"),
            ImmutableByteArray.fromHex("1601000227b4e4b9e4b8c40300000000")))

    @Test
    fun testReadsSuicaWithoutSystemCodeList() {
        val card = FelicaReader.dumpTag(
            VirtualFelicaNoSystemList(SYSTEMCODE_SUICA, suicaBlocks), MockFeedbackInterface())

        val system = assertNotNull(card.getSystem(SYSTEMCODE_SUICA))
        assertEquals(setOf(SERVICE_SUICA_ID, SERVICE_SUICA_HISTORY), system.services.keys)
        assertEquals(2, system.getService(SERVICE_SUICA_HISTORY)?.blocksMap?.size)
        // Guessed services that returned nothing are not recorded.
        assertNull(system.getService(SERVICE_SUICA_INOUT))
        assertEquals(false, card.isPartialRead)
    }

    @Test
    fun testUsesServiceListWhenAvailable() {
        val card = FelicaReader.dumpTag(
            VirtualFelicaNoSystemList(SYSTEMCODE_SUICA, suicaBlocks, answersSearchServiceCode = true),
            MockFeedbackInterface())

        val system = assertNotNull(card.getSystem(SYSTEMCODE_SUICA))
        assertEquals(setOf(SERVICE_SUICA_ID, SERVICE_SUICA_HISTORY), system.services.keys)
    }

    @Test
    fun testUnknownSystemStillEmpty() {
        // A card that only answers Polling for a system code we don't know is unchanged: we can
        // find the system, but have no services to read.
        val card = FelicaReader.dumpTag(
            VirtualFelicaNoSystemList(0x1234, emptyMap()), MockFeedbackInterface())
        assertEquals(setOf(0x1234), card.systems.keys)
        assertEquals(0, card.getSystem(0x1234)?.services?.size)
    }
}
