/*
 * MyWayPlusTransitData.kt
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

package au.id.micolous.metrodroid.transit.serialonly

import au.id.micolous.metrodroid.card.CardType
import au.id.micolous.metrodroid.card.desfire.DesfireApplication
import au.id.micolous.metrodroid.card.desfire.DesfireCard
import au.id.micolous.metrodroid.card.desfire.DesfireCardTransitFactory
import au.id.micolous.metrodroid.card.desfire.DesfireManufacturingData
import au.id.micolous.metrodroid.card.desfire.DesfireProtocol
import au.id.micolous.metrodroid.card.desfire.files.StandardDesfireFile
import au.id.micolous.metrodroid.card.desfire.settings.DesfireFileSettingsImpl
import au.id.micolous.metrodroid.multi.Parcelize
import au.id.micolous.metrodroid.multi.R
import au.id.micolous.metrodroid.transit.CardInfo
import au.id.micolous.metrodroid.transit.TransitIdentity
import au.id.micolous.metrodroid.transit.TransitRegion
import au.id.micolous.metrodroid.util.ImmutableByteArray

/**
 * MyWay+ (Canberra, ACT, Australia), on MIFARE DESFire Light.
 *
 * MyWay+ is account-based: the balance and trips are held by the operator. The only readable file
 * holds a fixed card identifier, as the UID is randomised.
 */
@Parcelize
data class MyWayPlusTransitData(private val mSerial: String?) : SerialOnlyTransitData() {

    override val reason: Reason
        get() = Reason.NOT_STORED

    override val serialNumber get() = mSerial

    override val cardName get() = NAME

    companion object {
        const val NAME = "MyWay+"
        private const val SERIAL_FILE = 0x00
        private const val SERIAL_LENGTH = 7

        private val CARD_INFO = CardInfo(
                name = NAME,
                locationId = R.string.location_act_australia,
                cardType = CardType.MifareDesfire,
                region = TransitRegion.AUSTRALIA,
                resourceExtraNote = R.string.card_note_card_number_only)

        private val SERIAL_ACCESS_RIGHTS = ImmutableByteArray.fromHex("efff")
        private val NO_ACCESS = ImmutableByteArray.fromHex("ffff")

        private fun getAccessRights(app: DesfireApplication, fileId: Int) =
                (app.getFile(fileId)?.fileSettings as? DesfireFileSettingsImpl)?.accessRights

        private fun getSerial(card: DesfireCard) =
                card.getApplication(DesfireProtocol.LIGHT_DF_ID)?.getFile(SERIAL_FILE)
                        ?.data?.sliceOffLen(0, SERIAL_LENGTH)?.toHexString()?.uppercase()

        val FACTORY: DesfireCardTransitFactory = object : DesfireCardTransitFactory {
            override fun earlyCheck(appIds: IntArray) = false

            override fun check(card: DesfireCard): Boolean {
                if (!DesfireManufacturingData(card.manufacturingData).isLight)
                    return false
                val app = card.getApplication(DesfireProtocol.LIGHT_DF_ID) ?: return false
                return app.getFile(SERIAL_FILE) is StandardDesfireFile
                        && getAccessRights(app, SERIAL_FILE) == SERIAL_ACCESS_RIGHTS
                        && getAccessRights(app, 0x01) == NO_ACCESS
                        && getAccessRights(app, 0x03) == NO_ACCESS
            }

            override fun parseTransitData(card: DesfireCard) =
                    MyWayPlusTransitData(mSerial = getSerial(card))

            override fun parseTransitIdentity(card: DesfireCard) =
                    TransitIdentity(NAME, getSerial(card))

            override val allCards get() = listOf(CARD_INFO)
        }
    }
}
