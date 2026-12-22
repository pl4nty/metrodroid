/*
 * FelicaReader.kt
 *
 * Copyright 2011 Eric Butler <eric@codebutler.com>
 * Copyright 2016-2019 Michael Farrell <micolous+git@gmail.com>
 * Copyright 2019 Google
 *
 * Octopus reading code based on FelicaCard.java from nfcard project
 * Copyright 2013 Sinpo Wei <sinpowei@gmail.com>
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General private License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General private License for more details.
 *
 * You should have received a copy of the GNU General private License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package au.id.micolous.metrodroid.card.felica

import au.id.micolous.metrodroid.card.CardLostException
import au.id.micolous.metrodroid.card.CardTransceiveException
import au.id.micolous.metrodroid.card.TagReaderFeedbackInterface
import au.id.micolous.metrodroid.multi.Localizer
import au.id.micolous.metrodroid.multi.Log
import au.id.micolous.metrodroid.multi.R
import au.id.micolous.metrodroid.transit.CardInfo
import au.id.micolous.metrodroid.transit.octopus.OctopusTransitData
import au.id.micolous.metrodroid.transit.suica.SERVICE_SUICA_ADMISSION
import au.id.micolous.metrodroid.transit.suica.SERVICE_SUICA_HISTORY
import au.id.micolous.metrodroid.transit.suica.SERVICE_SUICA_ID
import au.id.micolous.metrodroid.transit.suica.SERVICE_SUICA_INOUT
import au.id.micolous.metrodroid.transit.suica.SYSTEMCODE_SUICA
import au.id.micolous.metrodroid.transit.suica.SuicaUtil
import au.id.micolous.metrodroid.util.ImmutableByteArray
import au.id.micolous.metrodroid.util.hexString


object FelicaReader {
    private const val TAG = "FelicaReader"

    /**
     * Octopus (so probably also 1st generation SZT cards) have a special knocking sequence to
     * allow unprotected reads, and does not respond to the normal system code listing.
     *
     * These a bit like FeliCa Lite -- they have one system and one service.
     */
    /** Blocks to read per Read Without Encryption command. */
    private const val BATCH = 8

    private val DEEP_SYSTEM_CODES = intArrayOf(
            OctopusTransitData.SYSTEMCODE_OCTOPUS,
            OctopusTransitData.SYSTEMCODE_SZT)

    /**
     * Well-known system codes to Poll for when a card does not answer Request System Code.
     *
     * Some newer FeliCa Standard cards (seen on a 2026 ICOCA, IC type 0x4D) give no system code
     * list, but they still answer Polling for their system codes. The card's default system code
     * (from the first Polling done by the OS) is tried first.
     */
    private val WELL_KNOWN_SYSTEM_CODES = intArrayOf(
            SYSTEMCODE_SUICA,
            FelicaConsts.SYSTEMCODE_COMMON)

    /**
     * Service codes to check for with Request Service when a card does not answer Search Service
     * Code. Includes locked services, which are needed to tell Japan IC cards apart.
     */
    private val KNOWN_SERVICE_CODES = mapOf(
            SYSTEMCODE_SUICA to SuicaUtil.ALL_KNOWN_SERVICES)

    /**
     * Service codes to try reading when a card does not answer Search Service Code.
     *
     * These are all readable without encryption.
     */
    private val WELL_KNOWN_SERVICE_CODES = mapOf(
            SYSTEMCODE_SUICA to intArrayOf(
                    SERVICE_SUICA_ID,
                    SERVICE_SUICA_HISTORY,
                    SERVICE_SUICA_INOUT,
                    SERVICE_SUICA_ADMISSION))

    /**
     * Felica has well-known system IDs.  If those system IDs are sufficient to detect
     * a particular type of card (or at least have a really good guess at it), then we should send
     * back a CardInfo.
     *
     * If we have no idea, then send back "null".
     *
     * Each of these checks should be really cheap to run, because this blocks further card
     * reads.
     * @param systemCodes The system codes that exist on the card.
     * @return A CardInfo about the card, or null if we have no idea.
     */
    private fun parseEarlyCardInfo(systemCodes: List<Int>): CardInfo? {
        for (f in FelicaRegistry.allFactories) {
            if (f.earlyCheck(systemCodes))
                return f.getCardInfo(systemCodes)
        }
        return null
    }

    // https://github.com/tmurakam/felicalib/blob/master/src/dump/dump.c
    // https://github.com/tmurakam/felica2money/blob/master/src/card/Suica.cs
    /**
     * Dumps a FeliCa (JIS X 6319-4) tag.
     *
     * Reference: https://github.com/metrodroid/metrodroid/wiki/FeliCa
     *
     * @param tag [FelicaTransceiver] to communicate with the card on
     * @param feedbackInterface [TagReaderFeedbackInterface] to communicate with the UI on
     * @param onlyFirst If `true`, only read the first system code on the card. If not set
     * (`false`), read all system codes. Setting this to `true` will result in an incomplete
     * read, but is needed to work around a bug in iOS.
     */
    fun dumpTag(tag: FelicaTransceiver,
                        feedbackInterface: TagReaderFeedbackInterface,
                        onlyFirst: Boolean = false):
            FelicaCard {
        var magic = false
        var liteMagic = false
        // Set when system codes were found by Polling for well-known codes, rather than by
        // Request System Code.
        var pollMagic = false
        var partialRead = false

        val fp = FelicaProtocol(tag, tag.uid!!)
        FelicaTrace.add("== dumpTag idm=${tag.uid?.toHexString()} default=${fp.defaultSystemCode.hexString}")

        Log.d(TAG, "Default system code: ${fp.defaultSystemCode.hexString}")
        val pmm = fp.pmm

        val systems = mutableMapOf<Int, FelicaSystem>()
        var actionsDone = 0
        var totalActions = 1
        feedbackInterface.updateProgressBar(actionsDone, totalActions)
        var specificationVersion: ImmutableByteArray? = null

        try {
            var codes = try {
                fp.getSystemCodeList().toList()
            } catch (e: CardLostException) {
                Log.d(TAG, "getSystemCodeList: Swallowing CardLostException", e)
                FelicaTrace.add("== getSystemCodeList failed: ${e.message}")
                null
            } catch (e: CardTransceiveException) {
                Log.d(TAG, "getSystemCodeList: Swallowing CardTransceiveException", e)
                null
            }

            // Check if we failed to get a System Code
            if (codes == null || codes.isEmpty()) {
                // Lite has no system code list
                if (fp.pollFelicaLite()) {
                    Log.d(TAG, "Detected Felica Lite card")
                    codes = listOf(FelicaConsts.SYSTEMCODE_FELICA_LITE)
                    liteMagic = true
                } else {
                    // Don't do these on lite as it may respond to any code.
                    // Octopus and SZT need their own magic, so leave them to DEEP_SYSTEM_CODES.
                    val wellKnownCodes = (listOf(fp.defaultSystemCode) +
                            WELL_KNOWN_SYSTEM_CODES.toList())
                            .filter {
                                it != 0 && it != FelicaConsts.SYSTEMCODE_ANY &&
                                        it !in DEEP_SYSTEM_CODES
                            }
                            .distinct().toIntArray()
                    Log.d(TAG, "Polling for well-known system codes: " +
                            wellKnownCodes.joinToString(transform = Int::hexString))
                    codes = fp.pollForSystemCodes(wellKnownCodes, maxTries = 1).toList()

                    if (codes.isNotEmpty()) {
                        Log.d(TAG, "Found system codes by Polling: " +
                                codes.joinToString(transform = Int::hexString))
                        pollMagic = true
                    } else {
                        Log.d(TAG, "Polling for DEEP_SYSTEM_CODES...")
                        codes = fp.pollForSystemCodes(DEEP_SYSTEM_CODES).toMutableList()

                        if (codes.isNotEmpty()) {
                            Log.d(TAG, "Got a DEEP_SYSTEM_CODE!")
                            magic = true
                        } else {
                            Log.w(TAG, "Card does not respond to getSystemCodeList, and no " +
                                    "DEEP_SYSTEM_CODE found! Reading will fail.")
                        }
                    }
                }
            }

            actionsDone += 1
            totalActions += codes.size
            feedbackInterface.updateProgressBar(actionsDone, totalActions)

            val i = parseEarlyCardInfo(codes.map { it })
            if (i != null) {
                Log.d(TAG, "Early Card Info: ${i.name}")
                feedbackInterface.updateStatusText(Localizer.localizeString(R.string.card_reading_type, i.name))
                feedbackInterface.showCardType(i)
            }

            // Some cards don't support this, we just swallow the exception and move on.
            specificationVersion = fp.requestSpecificationVersion(0)

            for ((systemNumber, systemCode) in codes.withIndex()) {
                Log.d(TAG, "System code #$systemNumber: ${systemCode.hexString}")

                // We can get System Code 0 from DEEP_SYSTEM_CODES -- drop this.
                if (systemCode == 0) continue

                if (onlyFirst && systemNumber > 0) {
                    // We aren't going to read secondary system codes. Instead, insert a dummy
                    // service with no service codes.
                    Log.i(TAG, "Not reading system code ${systemCode.hexString}: " +
                        "onlyFirst = true and systemNumber ($systemNumber) > 0")

                    systems[systemCode] = FelicaSystem(skipped = true)
                    continue
                }

                val services = mutableMapOf<Int, FelicaService>()

                var serviceCodes = when {
                    magic && systemCode == OctopusTransitData.SYSTEMCODE_OCTOPUS -> {
                        Log.d(TAG, "Stuffing in Octopus magic service code")
                        intArrayOf(OctopusTransitData.SERVICE_OCTOPUS)
                    }
                    magic && systemCode == OctopusTransitData.SYSTEMCODE_SZT -> {
                        Log.d(TAG, "Stuffing in SZT magic service code")
                        intArrayOf(OctopusTransitData.SERVICE_SZT)
                    }
                    liteMagic && systemCode == FelicaConsts.SYSTEMCODE_FELICA_LITE -> {
                        Log.d(TAG, "Stuffing in Felica Lite magic service code")
                        intArrayOf(FelicaConsts.SERVICE_FELICA_LITE_READONLY)
                    }
                    else -> null
                }

                // Services that we guessed, rather than the card listing them. These are only kept
                // if the card returns some data for them.
                var guessedServices = false
                // Set if the card didn't answer Search Service Code.
                var serviceListFailed = false

                if (serviceCodes == null) {
                    if (pollMagic) {
                        // Select the system, in case the card needs this before other commands.
                        try {
                            fp.pollForSystemCode(systemCode, maxTries = 1)
                        } catch (e: CardLostException) {
                            Log.d(TAG, "- No response to Polling for ${systemCode.hexString}", e)
                        }
                    }

                    Log.d(TAG, "- Requesting service codes for ${systemCode.hexString}...")
                    serviceCodes = try {
                        fp.getServiceCodeList(systemNumber)
                    } catch (e: CardLostException) {
                        // Some newer cards answer Request System Code, but not Search Service
                        // Code. Carry on with the fallbacks below; if the card really has left
                        // the field, the next command will fail too.
                        Log.d(TAG, "- getServiceCodeList: Swallowing CardLostException", e)
                        serviceListFailed = true
                        intArrayOf()
                    } catch (e: CardTransceiveException) {
                        Log.d(TAG, "- getServiceCodeList: Swallowing CardTransceiveException", e)
                        serviceListFailed = true
                        intArrayOf()
                    }

                    val knownServices = KNOWN_SERVICE_CODES[systemCode]
                    if (serviceCodes.isEmpty() && knownServices != null) {
                        Log.d(TAG, "- No service codes listed, checking known service codes " +
                                "for ${systemCode.hexString} with Request Service")
                        serviceCodes = try {
                            fp.requestService(systemNumber, knownServices)
                        } catch (e: CardLostException) {
                            Log.d(TAG, "- requestService: Swallowing CardLostException", e)
                            null
                        } catch (e: CardTransceiveException) {
                            Log.d(TAG, "- requestService: Swallowing CardTransceiveException", e)
                            null
                        }
                        Log.d(TAG, "- Request Service found: " +
                                serviceCodes?.joinToString(transform = Int::hexString))
                    }

                    val wellKnownServices = WELL_KNOWN_SERVICE_CODES[systemCode]
                    if ((serviceCodes == null || serviceCodes.isEmpty()) &&
                            wellKnownServices != null) {
                        Log.d(TAG, "- Trying well-known service codes for ${systemCode.hexString}")
                        serviceCodes = wellKnownServices
                        guessedServices = true
                    }

                    if (serviceCodes == null) serviceCodes = intArrayOf()
                } else {
                    // Using magic!
                    Log.d(TAG, "- Polling for system code ${systemCode.hexString}...")
                    fp.pollForSystemCode(systemCode)
                }

                val excludedCodes = serviceCodes.filter { it and 0x01 == 0 }
                if (excludedCodes.isNotEmpty()) {
                    Log.d(TAG, "- Excluding ${excludedCodes.size} codes in system " +
                            "${systemCode.hexString} which require authentication: " +
                            excludedCodes.joinToString(limit = 50, transform = Int::hexString))

                    for (serviceCode in excludedCodes) {
                        services[serviceCode] = FelicaService.skipped()
                    }

                    serviceCodes = serviceCodes.filter { it and 0x01 == 1 }.toIntArray()
                }

                actionsDone += 1
                totalActions += serviceCodes.size
                feedbackInterface.updateProgressBar(actionsDone, totalActions)

                for (serviceCode in serviceCodes) {
                    Log.d(TAG, "- Fetching service code ${serviceCode.hexString}")
                    val blocks = mutableMapOf<Int, FelicaBlock>()

                    try {
                        if (liteMagic) {
                            var addr = 0
                            var result = fp.readWithoutEncryption(systemNumber, serviceCode, addr)
                            while (result != null) {
                                blocks[addr] = FelicaBlock(result)
                                addr++
                                if (addr >= 0x20)
                                    break
                                result = fp.readWithoutEncryption(systemNumber, serviceCode, addr)
                            }
                        } else {
                            // Read up to BATCH blocks per command: fewer commands are much more
                            // reliable on cards that sometimes drop a command. If a batch fails
                            // (usually because it runs past the last block), read it one block
                            // at a time to find the end.
                            var addr = 0
                            var done = false
                            while (!done && addr < 0x100) {
                                val batch = IntArray(BATCH) { addr + it }
                                val res = try {
                                    fp.readWithoutEncryption(systemNumber, serviceCode, batch)
                                } catch (e: CardTransceiveException) {
                                    null
                                }
                                if (res != null && res.size == batch.size) {
                                    for ((k, v) in res) blocks[k] = FelicaBlock(v)
                                } else {
                                    for (a in batch) {
                                        val r = fp.readWithoutEncryption(systemNumber, serviceCode, a)
                                        if (r == null) {
                                            done = true
                                            break
                                        }
                                        blocks[a] = FelicaBlock(r)
                                    }
                                }
                                addr += BATCH
                            }
                        }
                    } catch (tl: CardLostException) {
                        partialRead = true
                    }

                    val extraAddrs =
                        if (systemCode == FelicaConsts.SYSTEMCODE_FELICA_LITE)
                            (0x80..0x88) + listOf(0x90, 0x92, 0xa0)
                        else
                            emptyList()

                    try {
                        // TODO: Request more than 1 block
                        for (addr in extraAddrs) {
                            blocks[addr] = FelicaBlock(fp.readWithoutEncryption(systemNumber, serviceCode, addr) ?: continue)
                        }
                    } catch (tl: CardLostException) {
                        partialRead = true
                    }

                    actionsDone += 1
                    feedbackInterface.updateProgressBar(actionsDone, totalActions)

                    Log.d(TAG, "- Service code ${serviceCode.hexString} has ${blocks.size} blocks")

                    if (!guessedServices || blocks.isNotEmpty())
                        services[serviceCode] = FelicaService(blocksMap=blocks)

                    if (partialRead)
                        break
                }

                if (serviceListFailed && services.isEmpty()) {
                    // Nothing found any other way: treat this like losing the tag, as before.
                    Log.w(TAG, "- Couldn't list or find any services in ${systemCode.hexString}")
                    partialRead = true
                    break
                }

                systems[systemCode] = FelicaSystem(services)
                if (partialRead)
                    break
            }
        } catch (e: CardLostException) {
            Log.w(TAG, "Tag was lost! Returning a partial read.")
            FelicaTrace.add("== outer CardLostException: ${e.message}")
            partialRead = true
        }

        if (systems.isEmpty()) {
            Log.w(TAG, "Could not detect any systems on the card!")
        }

        FelicaTrace.add("== codes path: magic=$magic liteMagic=$liteMagic pollMagic=$pollMagic " +
                "partialRead=$partialRead systems=${systems.keys.joinToString(transform = Int::hexString)}")
        return FelicaCard(pmm, systems, specificationVersion, isPartialRead = partialRead,
                trace = FelicaTrace.snapshot())
    }
}
