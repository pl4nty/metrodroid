/*
 * MyWayPlusTest.kt
 *
 * Copyright 2026 Tom Plant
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

import au.id.micolous.metrodroid.card.desfire.DesfireCardReader
import au.id.micolous.metrodroid.card.desfire.DesfireProtocol
import au.id.micolous.metrodroid.card.desfire.files.InvalidDesfireFile
import au.id.micolous.metrodroid.card.desfire.files.UnauthorizedDesfireFile
import au.id.micolous.metrodroid.transit.serialonly.MyWayPlusTransitData
import au.id.micolous.metrodroid.util.ImmutableByteArray
import kotlin.test.*

class MyWayPlusTest : BaseInstrumentedTest() {
    private fun exchange(request: String, response: String) =
            Pair(ImmutableByteArray.fromHex(request), ImmutableByteArray.fromHex(response))

    // Synthetic card, with the command sequence and file layout of a real MyWay+ card.
    private fun mockCard() = MockDesfireCard(
            ImmutableByteArray.fromHex("08aabbcc"),
            listOf(
                    exchange("9060000000", "0408013000130591af"),
                    exchange("90af000000", "0408010002130591af"),
                    exchange("90af000000", "08aabbcc000000010203040500219100"),
                    exchange("00a4000002df0100", "9000"),
                    exchange("906f000000", "0f1f030001049100"),
                    exchange("90f50000010f00", "0503ffff02009100"),
                    exchange("90f50000011f00", "0003ffff2000009100"),
                    exchange("90ad0000071f00000000000000", "919d"),
                    exchange("90f50000010300", "0203ffff00000000ffffff7f00000000039100"),
                    exchange("906c0000010300", "919d"),
                    exchange("90f50000010000", "0003efff0001009100"),
                    exchange("90ad0000070000000000000000",
                            "04112233445566" + "00".repeat(249) + "9100"),
                    exchange("90f50000010100", "0403ffff1000000500000000009100"),
                    exchange("90ab0000070100000000000000", "919d"),
                    exchange("90f50000010400", "0003ffff0001009100"),
                    exchange("90ad0000070400000000000000", "919d")
            ))

    @Test
    fun testReadLightCard() {
        val tag = mockCard()
        val card = DesfireCardReader.dumpTag(tag, MockFeedbackInterface.get())
        tag.assertFinished()

        assertNotNull(card)
        assertEquals(setOf(DesfireProtocol.LIGHT_DF_ID), card.applications.keys)
        val app = card.getApplication(DesfireProtocol.LIGHT_DF_ID)!!
        assertEquals(setOf(0x00, 0x01, 0x03, 0x04, 0x0f, 0x1f), app.interpretedFiles.keys)
        assertIs<InvalidDesfireFile>(app.getFile(0x0f))
        assertIs<UnauthorizedDesfireFile>(app.getFile(0x01))
        assertEquals(256, app.getFile(0x00)?.data?.size)

        val identity = card.parseTransitIdentity()
        assertEquals(MyWayPlusTransitData.NAME, identity?.name)
        assertEquals("04112233445566", identity?.serialNumber)

        val data = card.parseTransitData()
        assertIs<MyWayPlusTransitData>(data)
        assertEquals("04112233445566", data.serialNumber)
        assertTrue(data.balances.isNullOrEmpty())
        assertTrue(data.trips.isNullOrEmpty())
    }
}
