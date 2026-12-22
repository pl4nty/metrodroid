/*
 * FelicaJapanIcReaderTest.kt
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
import au.id.micolous.metrodroid.multi.R
import au.id.micolous.metrodroid.transit.suica.SERVICE_SUICA_HISTORY
import au.id.micolous.metrodroid.transit.suica.SERVICE_SUICA_ID
import au.id.micolous.metrodroid.transit.suica.SYSTEMCODE_SUICA
import au.id.micolous.metrodroid.transit.suica.SuicaUtil
import au.id.micolous.metrodroid.util.ImmutableByteArray
import kotlin.experimental.or
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A Japan IC card (system code 3) with some readable and some locked services, modelled on a
 * 2026 ICOCA (IC type 0x4D).
 *
 * @param answersRequestService Whether the card answers Request Service properly.
 */
class VirtualJapanIcCard(
    private val blocks: Map<Int, List<ImmutableByteArray>>,
    private val lockedServices: Set<Int>,
    private val answersRequestService: Boolean = true) : FelicaTransceiver {
    override val uid = ImmutableByteArray.fromHex("010101123725a716")
    override val pmm = ImmutableByteArray.fromHex("014d44c28457c2ff")
    override val defaultSystemCode: Int get() = SYSTEMCODE_SUICA
    val commands = mutableListOf<Byte>()

    private fun response(command: Byte, vararg data: Number) =
        ImmutableByteArray.ofB(10 + data.size, command or 1) + uid + ImmutableByteArray.ofB(*data)

    override fun transceive(data: ImmutableByteArray): ImmutableByteArray {
        assertEquals(data[0].toInt() and 0xff, data.size, "Wrong length byte")
        val command = data[1]
        commands.add(command)
        assertEquals(uid, data.sliceOffLen(2, 8))
        val args = data.drop(10)
        return when (command) {
            FelicaConsts.COMMAND_REQUEST_SYSTEMCODE ->
                response(command, 1, SYSTEMCODE_SUICA shr 8, SYSTEMCODE_SUICA and 0xff)
            FelicaConsts.COMMAND_REQUEST_SERVICE -> {
                if (!answersRequestService)
                    return response(command, 0)
                val count = args[0].toInt() and 0xff
                assertEquals(1 + count * 2, args.size)
                assertTrue(count <= 32)
                val versions = (0 until count).flatMap {
                    val code = args.byteArrayToIntReversed(1 + it * 2, 2)
                    if (code in blocks || code in lockedServices) listOf(0, 0) else listOf(0xff, 0xff)
                }
                response(command, count, *versions.toTypedArray())
            }
            FelicaConsts.COMMAND_SEARCH_SERVICECODE -> {
                val index = args.byteArrayToIntReversed(0, 2)
                val code = (blocks.keys + lockedServices).sorted().getOrNull(index - 1) ?: 0xffff
                response(command, code and 0xff, code shr 8)
            }
            FelicaConsts.COMMAND_READ_WO_ENCRYPTION -> {
                assertEquals(1, args[0].toInt())
                val service = args.byteArrayToIntReversed(1, 2)
                val count = args[3].toInt()
                assertEquals(4 + count * 2, args.size)
                val read = (0 until count).map {
                    assertEquals(0x80.toByte(), args[4 + it * 2])
                    blocks[service]?.getOrNull(args[5 + it * 2].toInt() and 0xff)
                }
                if (read.any { it == null })
                    return response(command, 1, 0xa8)
                response(command, 0, 0, count) + read.map { it!! }.reduce { a, b -> a + b }
            }
            // Request Specification Version and anything else: no reply.
            else -> throw CardLostException("No response to command $command")
        }
    }
}

class FelicaJapanIcReaderTest {
    private fun block(i: Int) = ImmutableByteArray.ofB(*Array(16) { i })

    private val history = (0 until 20).map(::block)
    private val blocks = mapOf(
        SERVICE_SUICA_ID to listOf(block(0x55)),
        SERVICE_SUICA_HISTORY to history)
    private val icocaLocked = setOf(0x48, 0x1a48, 0x1a88, 0x9608)

    @Test
    fun testReadsWithRequestServiceAndBatches() {
        val card = VirtualJapanIcCard(blocks, icocaLocked)
        val dump = FelicaReader.dumpTag(card, MockFeedbackInterface())

        val system = assertNotNull(dump.getSystem(SYSTEMCODE_SUICA))
        assertEquals(blocks.keys + icocaLocked, system.services.keys)
        assertEquals(true, system.getService(0x1a48)?.skipped)
        assertEquals(history, (0 until 20).map { system.getService(SERVICE_SUICA_HISTORY)?.getBlock(it)?.data })
        assertEquals(20, system.getService(SERVICE_SUICA_HISTORY)?.blocksMap?.size)
        assertEquals(1, system.getService(SERVICE_SUICA_ID)?.blocksMap?.size)
        assertEquals(false, dump.isPartialRead)
        assertEquals(R.string.card_name_icoca, SuicaUtil.getCardName(system.services.keys))

        // No Search Service Code, and few commands in total.
        assertTrue(FelicaConsts.COMMAND_SEARCH_SERVICECODE !in card.commands)
        assertTrue(card.commands.size < 20, "Sent ${card.commands.size} commands")
    }

    @Test
    fun testFallsBackToSearchServiceCode() {
        val card = VirtualJapanIcCard(blocks, icocaLocked, answersRequestService = false)
        val dump = FelicaReader.dumpTag(card, MockFeedbackInterface())

        val system = assertNotNull(dump.getSystem(SYSTEMCODE_SUICA))
        assertEquals(blocks.keys + icocaLocked, system.services.keys)
        assertEquals(20, system.getService(SERVICE_SUICA_HISTORY)?.blocksMap?.size)
        assertTrue(FelicaConsts.COMMAND_SEARCH_SERVICECODE in card.commands)
    }
}
