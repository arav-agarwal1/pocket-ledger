package dev.pocketledger.app.platform.pickers

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.speech.RecognizerIntent
import androidx.activity.result.contract.ActivityResultContract

/*
 * `docs/SPEC.md` §17's `platform/pickers/`, and invariant 6: **zero Android runtime permissions in
 * v1**. The manifest declares `INTERNET` and `ACCESS_NETWORK_STATE` and nothing else.
 *
 * Both contracts here reach data the app has no permission to read, and both are legitimate for the
 * same reason: the *system* owns the picker, the merchant chooses inside it, and what comes back is
 * only what he chose. §11.1: *"We only see the one contact you pick"* — which is `strings.xml`'s
 * `customer_pick_no_permission`, said to the merchant in as many words.
 */

/**
 * One phone number from the system contacts UI, with no `READ_CONTACTS`.
 *
 * `ACTION_PICK` against `CommonDataKinds.Phone.CONTENT_URI` returns a URI for the single row the
 * merchant tapped, and the system grants read access to *that row* with the result. Querying it
 * needs no permission. `PickContact` — the contract androidx ships — returns a *contact* URI
 * instead, whose phone numbers live in a child table the app then cannot read without the
 * permission, which is how a zero-permission picker quietly becomes a permission prompt.
 *
 * Returns the number as the contacts provider has it, unnormalised. `toE164` is what turns it into
 * a number the API will take, and it is the caller's job — a picked number can be a landline, an
 * old ten-digit entry, or already in E.164, and this contract has no opinion about which.
 */
class PickPhoneNumber : ActivityResultContract<Unit, PickedContact?>() {
    override fun createIntent(
        context: Context,
        input: Unit,
    ): Intent = Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)

    override fun parseResult(
        resultCode: Int,
        intent: Intent?,
    ): PickedContact? {
        if (resultCode != Activity.RESULT_OK) return null
        return intent?.data
    }

    companion object {
        /**
         * Reads the picked row. Separate from [parseResult] because it touches the content
         * resolver, which is I/O and does not belong on the result callback's thread.
         */
        fun read(
            context: Context,
            uri: Uri,
        ): ContactDetails? {
            val projection =
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                )
            return context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                ContactDetails(
                    number = cursor.getString(0).orEmpty(),
                    name = cursor.getString(1).orEmpty(),
                )
            }
        }
    }
}

/** What the picker hands back before the row is read: a URI, and access to exactly that row. */
typealias PickedContact = Uri

data class ContactDetails(
    val number: String,
    val name: String,
)

/**
 * D10's voice note, with `cd_voice_input` naming the button.
 *
 * `ACTION_RECOGNIZE_SPEECH` runs in the recogniser's own UI and returns text. No `RECORD_AUDIO`:
 * the app never opens the microphone, the recogniser does, and it is the recogniser that asks for
 * anything it needs. On a handset with no recogniser installed [isAvailable] prevents the button
 * from being offered at all.
 *
 * No language extra is set. The recogniser follows the handset, which is right here and is not a
 * violation of invariant 9: that rule is about the app's *own* text, and a merchant speaking Hindi
 * into a Hindi phone should not have to have picked Hindi in this app first.
 */
class SpeakNote : ActivityResultContract<Unit, String?>() {
    override fun createIntent(
        context: Context,
        input: Unit,
    ): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        }

    override fun parseResult(
        resultCode: Int,
        intent: Intent?,
    ): String? {
        if (resultCode != Activity.RESULT_OK) return null
        return intent
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()
            ?.takeIf { it.isNotBlank() }
    }

    companion object {
        fun isAvailable(context: Context): Boolean =
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .resolveActivity(context.packageManager) != null
    }
}
