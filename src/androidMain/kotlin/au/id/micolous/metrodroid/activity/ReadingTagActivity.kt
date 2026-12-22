/*
 * ReadingTagActivity.kt
 *
 * Copyright 2011 Eric Butler <eric@codebutler.com>
 * Copyright 2018 Michael Farrell <micolous+git@gmail.com>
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

package au.id.micolous.metrodroid.activity

import android.content.Context
import android.content.Intent
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Build
import android.os.Bundle
import androidx.annotation.RequiresApi
import androidx.preference.PreferenceManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView

import au.id.micolous.metrodroid.card.TagReaderFeedbackInterface
import au.id.micolous.metrodroid.card.TagRediscovery
import au.id.micolous.metrodroid.multi.Localizer
import au.id.micolous.metrodroid.transit.CardInfo
import au.id.micolous.metrodroid.util.DrawableUtils
import au.id.micolous.metrodroid.util.ImmutableByteArray
import au.id.micolous.metrodroid.util.Preferences
import au.id.micolous.metrodroid.util.Utils

import java.util.GregorianCalendar

import au.id.micolous.farebot.R

class ReadingTagActivity : MetrodroidActivity(), TagReaderFeedbackInterface {
    private var mIndeterminite = true
    private var mMaximum = 0

    override fun updateStatusText(msg: String) {
        //Log.d(TAG, "Status: " + msg);
        runOnUiThread {
            val t = findViewById<TextView>(R.id.status_text)
            t.text = msg
            t.invalidate()
        }
    }

    override fun updateProgressBar(progress: Int, max: Int) {
        //Log.d(TAG, String.format(Locale.ENGLISH, "Progress: %d / %d", progress, max));
        runOnUiThread {
            val b = findViewById<ProgressBar>(R.id.progress)
            if (progress == 0 && max == 0) {
                b.isIndeterminate = true
                mIndeterminite = true
            } else {
                if (mIndeterminite) {
                    b.isIndeterminate = false
                    mIndeterminite = false
                }

                // Improves animation quality on N+
                if (mMaximum != max) {
                    b.max = max
                    mMaximum = max
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    b.setProgress(progress, true)
                } else {
                    b.progress = progress
                }
            }
            b.invalidate()
        }
    }

    override fun showCardType(cardInfo: CardInfo?) {
        runOnUiThread {
            val i = findViewById<ImageView>(R.id.card_image)

            if (cardInfo != null) {
                if (cardInfo.hasBitmap) {
                    i.setImageDrawable(DrawableUtils.getCardInfoDrawable(this, cardInfo))
                }
                i.contentDescription = cardInfo.name
            } else {
                i.setImageResource(R.drawable.logo)
                i.contentDescription = Localizer.localizeString(R.string.unknown_card)
            }
            i.invalidate()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                val t = findViewById<TextView>(R.id.status_text)
                val man = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager?
                if (man != null && man.isEnabled) {
                    val e = AccessibilityEvent.obtain()
                    e.eventType = AccessibilityEvent.TYPE_ANNOUNCEMENT
                    e.text.add(t.text)
                    man.sendAccessibilityEvent(e)
                }
            }
        }
    }

    public override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_reading_tag)

        resolveIntent(intent)
    }

    public override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        resolveIntent(intent)
    }

    private var started = false

    override fun onResume() {
        super.onResume()
        // A tag from the intent is already being read: reader mode would drop it.
        if (started || Build.VERSION.SDK_INT < Build.VERSION_CODES.KITKAT) return
        TagRediscovery.restartDiscovery = {
            runOnUiThread {
                if (!isFinishing) {
                    NfcAdapter.getDefaultAdapter(this)?.disableReaderMode(this)
                    enableReaderMode()
                }
            }
        }
        TagRediscovery.enabled = true
        enableReaderMode()
    }

    override fun onPause() {
        super.onPause()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.KITKAT) return
        TagRediscovery.enabled = false
        TagRediscovery.restartDiscovery = null
        NfcAdapter.getDefaultAdapter(this)?.disableReaderMode(this)
    }

    /**
     * Reads the tag in reader mode, which skips Android's NDEF check. Some newer FeliCa cards (a
     * 2026 ICOCA, IC type 0x4D) stop answering after the NDEF check. Reader mode also keeps
     * finding the card during the read, so the read can carry on if Android drops it.
     * Platform sounds are off here, so each rediscovery doesn't beep or vibrate; MainActivity
     * (or the launcher intent) already played one for the first tap.
     */
    @RequiresApi(Build.VERSION_CODES.KITKAT)
    private fun enableReaderMode() {
        val extras = Bundle()
        extras.putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 1000)
        NfcAdapter.getDefaultAdapter(this)?.enableReaderMode(this, { tag ->
            if (started)
                TagRediscovery.offer(tag)
            else
                runOnUiThread { readTag(tag, tag.id) }
        }, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
                NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V or
                NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK or
                NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS, extras)
    }

    private fun resolveIntent(intent: Intent) {
        // MainActivity starts us without a tag; it then arrives through reader mode.
        val tag = intent.getParcelableExtra<Tag>(NfcAdapter.EXTRA_TAG) ?: return
        readTag(tag, intent.getByteArrayExtra(NfcAdapter.EXTRA_ID) ?: tag.id)
    }

    private fun readTag(tag: Tag, tagId: ByteArray) {
        if (started) return
        try {

            val prefs = PreferenceManager.getDefaultSharedPreferences(this)
            val lastReadId = prefs.getString(Preferences.PREF_LAST_READ_ID, "")
            val lastReadAt = prefs.getLong(Preferences.PREF_LAST_READ_AT, 0)

            // Prevent reading the same card again right away.
            // This was especially a problem with FeliCa cards.

            if (ImmutableByteArray.getHexString(tagId) == lastReadId && GregorianCalendar.getInstance().timeInMillis - lastReadAt < 5000) {
                finish()
                return
            }

            started = true
            ReadingTagTask.doRead(this, tag)
        } catch (ex: Exception) {
            Utils.showErrorAndFinish(this, ex)
        }
    }
}
