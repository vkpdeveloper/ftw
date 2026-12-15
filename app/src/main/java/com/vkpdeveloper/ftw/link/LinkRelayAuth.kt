package com.vkpdeveloper.ftw.link

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.core.content.edit
import com.vkpdeveloper.ftw.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Signing in to the relay with Google (docs/companion-protocol-relay.md):
 * PKCE through the browser, back on [REDIRECT] to [RelayAuthActivity], then
 * the relay's own token. Signed in means the relay is on.
 *
 * App state, not config: the token only means something to the relay, so it
 * lives in its own prefs file that no backup copies (see the backup rules),
 * like the pairings in [LinkPeers]. It is never logged.
 */
object LinkRelayAuth {
    const val REDIRECT = "calmos://relay-auth"
    private const val FILE = "link_relay"
    private const val TOKEN = "token"
    private const val EXPIRES_AT = "expiresAt"
    private const val ACCOUNT = "account"
    private const val EMAIL = "email"
    private const val PENDING_STATE = "pendingState"
    private const val PENDING_VERIFIER = "pendingVerifier"

    /** Refreshes a token with less than this left. */
    private const val REFRESH_BEFORE_MS = 10 * 86_400_000L
    private const val CHECK_EVERY_MS = 86_400_000L

    data class Account(val id: String, val email: String)

    private val mutable = MutableStateFlow<Account?>(null)
    @Volatile private var loaded = false
    @Volatile private var checkedAt = 0L
    private val random = SecureRandom()

    /** Who is signed in, for Settings > Computers. */
    fun account(context: Context): StateFlow<Account?> {
        ensureLoaded(context)
        return mutable
    }

    /** The account id the phone says in `hello`, while signed in. */
    fun accountId(context: Context): String? {
        ensureLoaded(context)
        return mutable.value?.id
    }

    fun token(context: Context): String? = file(context).getString(TOKEN, null)

    /** The page that starts signing in. Keeps the verifier and state for [finish]. */
    fun start(context: Context): Uri {
        val verifier = base64url(ByteArray(32).also(random::nextBytes))
        val state = base64url(ByteArray(16).also(random::nextBytes))
        file(context).edit(commit = true) {
            putString(PENDING_STATE, state)
            putString(PENDING_VERIFIER, verifier)
        }
        return Uri.parse("${BuildConfig.RELAY_URL}/v1/auth/start").buildUpon()
            .appendQueryParameter("redirect_uri", REDIRECT)
            .appendQueryParameter("code_challenge", challenge(verifier))
            .appendQueryParameter("state", state)
            .build()
    }

    /**
     * The browser came back to [REDIRECT] with [uri]. Trades its code for a
     * token when its state is the one [start] made. Blocking; off the main thread.
     */
    fun finish(context: Context, uri: Uri): Boolean {
        val prefs = file(context)
        val expected = prefs.getString(PENDING_STATE, null)
        val verifier = prefs.getString(PENDING_VERIFIER, null)
        val state = uri.getQueryParameter("state")
        if (expected == null || verifier == null || state != expected) return false
        prefs.edit(commit = true) {
            remove(PENDING_STATE)
            remove(PENDING_VERIFIER)
        }
        val code = uri.getQueryParameter("code") ?: return false
        val body = JSONObject().put("code", code).put("verifier", verifier).toString()
        val reply = post("/v1/auth/token", body, bearer = null) ?: return false
        val token = reply.optString("token")
        val expiresAt = reply.optLong("expiresAt")
        val account = reply.optJSONObject("account")
        val id = account?.optString("id").orEmpty()
        if (token.isEmpty() || expiresAt <= 0 || id.isEmpty()) return false
        save(context, token, expiresAt, Account(id, account?.optString("email").orEmpty()))
        return true
    }

    /**
     * At most once a day: a token with less than 10 days left is swapped for a
     * fresh one; one the relay refuses means signed out. Blocking.
     */
    fun refreshIfDue(context: Context) {
        val now = System.currentTimeMillis()
        if (now - checkedAt < CHECK_EVERY_MS) return
        checkedAt = now
        val prefs = file(context)
        val token = prefs.getString(TOKEN, null) ?: return
        if (prefs.getLong(EXPIRES_AT, 0) - now > REFRESH_BEFORE_MS) return
        val (status, body) = runCatching { exchange("/v1/auth/refresh", "{}", token) }.getOrElse {
            // No network: try again on the next check.
            checkedAt = 0L
            return
        }
        applyRefresh(context, token, status, body)
    }

    /**
     * The relay's answer to refreshing [refreshed]. Applied only while
     * [refreshed] is still the saved token: a sign-out or a new sign-in made
     * while the answer was on its way stays as it is.
     */
    internal fun applyRefresh(context: Context, refreshed: String, status: Int, body: JSONObject?) {
        if (status == 401) {
            forget(context, onlyToken = refreshed)
            return
        }
        val fresh = body?.optString("token").orEmpty()
        val expiresAt = body?.optLong("expiresAt") ?: 0L
        if (fresh.isEmpty() || expiresAt <= 0) return
        synchronized(this) {
            val prefs = file(context)
            if (prefs.getString(TOKEN, null) != refreshed) return
            prefs.edit(commit = true) {
                putString(TOKEN, fresh)
                putLong(EXPIRES_AT, expiresAt)
            }
        }
    }

    /** Forgets the token; the relay keeps nothing to undo. */
    fun signOut(context: Context) = forget(context, onlyToken = null)

    /** Signs out, or with [onlyToken] only while that is still the saved token. */
    private fun forget(context: Context, onlyToken: String?) {
        synchronized(this) {
            val prefs = file(context)
            if (onlyToken != null && prefs.getString(TOKEN, null) != onlyToken) return
            prefs.edit(commit = true) {
                remove(TOKEN)
                remove(EXPIRES_AT)
                remove(ACCOUNT)
                remove(EMAIL)
            }
            mutable.value = null
        }
        LinkRelay.sync(context)
        Link.featuresChanged()
    }

    /** PKCE S256 (RFC 7636): base64url(SHA-256(ASCII verifier)), no padding. */
    internal fun challenge(verifier: String): String =
        base64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    private fun base64url(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    private fun save(context: Context, token: String, expiresAt: Long, account: Account) {
        synchronized(this) {
            file(context).edit(commit = true) {
                putString(TOKEN, token)
                putLong(EXPIRES_AT, expiresAt)
                putString(ACCOUNT, account.id)
                putString(EMAIL, account.email)
            }
            mutable.value = account
        }
        checkedAt = System.currentTimeMillis()
    }

    private fun post(path: String, json: String, bearer: String?): JSONObject? =
        runCatching { exchange(path, json, bearer) }.getOrNull()?.second

    /** The HTTP status and, on success, the JSON reply. */
    private fun exchange(path: String, json: String, bearer: String?): Pair<Int, JSONObject?> {
        val request = Request.Builder()
            .url("${BuildConfig.RELAY_URL}$path")
            .post(json.toRequestBody("application/json".toMediaType()))
            .apply { if (bearer != null) header("Authorization", "Bearer $bearer") }
            .build()
        LinkRelay.http.newCall(request).execute().use { response ->
            val body = if (response.isSuccessful) runCatching { JSONObject(response.body?.string().orEmpty()) }.getOrNull() else null
            return response.code to body
        }
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val prefs = file(context)
            val id = prefs.getString(ACCOUNT, null)
            mutable.value = if (prefs.getString(TOKEN, null) != null && id != null) Account(id, prefs.getString(EMAIL, null).orEmpty()) else null
            loaded = true
        }
    }

    private fun file(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
