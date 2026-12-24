package com.vkpdeveloper.ftw.assistant

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import com.vkpdeveloper.ftw.assistant.AssistantLoop.PhoneCall
import org.junit.Assert.assertFalse
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** A microphone that hears what the test says. */
internal class FakeEar(private val talking: () -> Boolean) : AssistantEar {
    private var events: AssistantEar.Events? = null
    var shortAnswer = false
    var finished = false
    var listens = 0
    val open get() = events != null

    fun events() = requireNotNull(events) { "the microphone is closed" }

    override fun listen(hints: AssistantTools.SpeechHints, shortAnswer: Boolean, events: AssistantEar.Events) {
        assertFalse("the microphone would hear the assistant itself", talking())
        this.events = events
        this.shortAnswer = shortAnswer
        finished = false
        listens++
    }

    override fun finish() {
        finished = true
    }

    override fun cancel() {
        events = null
    }

    fun hear(vararg words: String) = end().onHeard(words.toList())

    /** Something was said, but nobody can tell what. */
    fun silence() = end().onSilence()

    fun nobodySpeaks() {
        val current = events()
        events = null
        current.onSilence()
    }

    private fun end(): AssistantEar.Events {
        val current = events()
        current.onEnd()
        events = null
        return current
    }
}

/** A voice that talks until the test says it is done. */
internal class FakeVoice : AssistantVoice {
    private var onDone: ((Boolean) -> Unit)? = null
    val said = mutableListOf<String>()
    var saying: String? = null

    override fun speak(text: String, onDone: (spoken: Boolean) -> Unit) {
        said += text
        saying = text
        this.onDone = onDone
    }

    fun finish(spoken: Boolean = true) {
        val done = onDone
        stop()
        done?.invoke(spoken)
    }

    override fun stop() {
        onDone = null
        saying = null
    }
}

/** The bar on the screen of someone who is looking at it. */
internal class OpenBar : AssistantLoop.Bar {
    override var visible = true
    override var call = PhoneCall.NONE
    override var speakAnswers = true
    override var screenReader = false
    override val hints = AssistantTools.SpeechHints(emptyList(), emptyList())
    /** How much longer than usual this person needs. */
    var patience = 1
    var closed = 0
    /** Each time other apps' sound was paused or let go. */
    val sound = mutableListOf<Boolean>()

    override fun onSpeechEnd() = Unit

    override fun onAnswer() = Unit

    override fun close() {
        closed++
    }

    override fun allow(ms: Long) = ms * patience

    override fun holdSound(on: Boolean) {
        if ((sound.lastOrNull() ?: false) != on) sound += on
    }
}

/** Mom is in the contacts, and there is a phone app to call her with. */
internal fun phoneWithMom(context: Application) {
    Robolectric.setupContentProvider(MomsNumber::class.java, "com.android.contacts")
    shadowOf(context).grantPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)
    val dialer = ComponentName("com.android.dialer", "com.android.dialer.Dialer")
    shadowOf(context.packageManager).addActivityIfNotPresent(dialer)
    listOf(Intent.ACTION_CALL, Intent.ACTION_DIAL).forEach { action ->
        shadowOf(context.packageManager).addIntentFilterForActivity(
            dialer,
            IntentFilter(action).apply { addCategory(Intent.CATEGORY_DEFAULT); addDataScheme("tel") },
        )
    }
}

internal class MomsNumber : ContentProvider() {
    private val mom = mapOf(
        Phone.CONTACT_ID to 1L, Phone.DISPLAY_NAME to "Mom", Phone.NUMBER to "98765 43210", Phone.TYPE to Phone.TYPE_MOBILE,
    )

    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
        val columns = requireNotNull(projection)
        return MatrixCursor(columns).apply { addRow(columns.map { mom[it] }) }
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
}
