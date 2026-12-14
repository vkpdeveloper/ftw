package com.vkpdeveloper.ftw.link

import android.content.Context

/**
 * Passwords and SSH keys (keys to a computer's saved secrets, and the phone's
 * SSH key) was taken out. A phone that had it may still hold the secrets'
 * keys, the SSH key in the Keystore and the per-computer switch; these go on
 * start. Unlocking and sudo keep [ApproveKeys.UNLOCK] and [ApproveKeys.APPROVE].
 */
internal object RetiredSecrets {
    /** The per-computer switch's key in LinkPermissions. */
    const val ACCESS = "secrets"
    /** Where the keys to a computer's secrets were kept. */
    const val FILE = "link_secrets"
    /** The Keystore alias of the phone's SSH key. */
    const val SSH_ALIAS = "calmos_ssh"

    fun cleanUp(context: Context) {
        val app = context.applicationContext
        app.deleteSharedPreferences(FILE)
        if (ApproveKeys.exists(SSH_ALIAS)) ApproveKeys.delete(SSH_ALIAS)
        LinkPermissions.ensureLoaded(app)
    }
}
