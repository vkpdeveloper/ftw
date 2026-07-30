package com.vkpdeveloper.ftw.backup.auth

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await
import java.io.IOException

/**
 * Drive authorization via Google Identity Services.
 *
 * Google no longer accepts custom-scheme redirects for Android OAuth clients
 * ("Custom URI schemes are no longer supported on Android and Chrome apps"), so
 * the browser + PKCE flow this originally used is not an option. `AuthorizationClient`
 * is the supported path, and it is a better fit anyway: Play Services holds the
 * long-lived credential, so no refresh token — and no client secret — ever lands
 * on the device or in the APK.
 *
 * After the first grant, [accessToken] returns a token with no UI at all, which
 * is what lets the daily worker run unattended.
 */
class DriveAuthorizer(context: Context) {

    private val appContext = context.applicationContext

    /**
     * Result of an authorization attempt. [NeedsConsent] carries the intent the
     * caller must launch — only an Activity can show it, which is why the worker
     * treats it as "not signed in" rather than trying to resolve it.
     */
    sealed interface Outcome {
        data class Authorized(val accessToken: String) : Outcome
        data class NeedsConsent(val pendingIntent: PendingIntent) : Outcome
    }

    /**
     * Ask for a Drive token. Returns [Outcome.Authorized] silently when the user
     * has already granted the scope.
     */
    suspend fun authorize(): Outcome {
        val result = try {
            Identity.getAuthorizationClient(appContext)
                .authorize(request())
                .await()
        } catch (error: ApiException) {
            // Surfaces as a bare status code ("16: ") otherwise, and the worker
            // would retry a permanent condition three times over.
            throw DriveAuthException(
                when (error.statusCode) {
                    CommonStatusCodes.SIGN_IN_REQUIRED,
                    CommonStatusCodes.INVALID_ACCOUNT,
                    -> "That Google account is no longer available on this device. Connect again."
                    CommonStatusCodes.NETWORK_ERROR ->
                        "Couldn't reach Google. Check your connection and try again."
                    // The build's package name + signing SHA-1 don't match an
                    // Android OAuth client in the Cloud project. Play Services
                    // identifies the app by that pair — there is no client-ID
                    // string to pass — so this is always a registration problem,
                    // and it is the most likely first-run failure on a new build.
                    CommonStatusCodes.DEVELOPER_ERROR ->
                        "This build isn't registered for Drive access. Check the OAuth client's " +
                            "package name and signing SHA-1 in the Google Cloud console."
                    else -> "Google couldn't authorize Drive access (${error.statusCode})."
                },
            )
        }
        return outcomeOf(result)
    }

    /**
     * Read the result of a consent screen the caller launched. Throws when the
     * user dismissed it or Play Services rejected the request.
     */
    fun resultFromIntent(data: Intent?): Outcome {
        val result = Identity.getAuthorizationClient(appContext)
            .getAuthorizationResultFromIntent(data)
        return outcomeOf(result)
    }

    /**
     * A token for an already-granted account, or null when consent is still
     * needed. Used by the worker and by every Drive call — Play Services caches
     * and re-mints, so this is cheap to call repeatedly.
     */
    suspend fun accessToken(): String? = (authorize() as? Outcome.Authorized)?.accessToken

    /**
     * Drop a token Drive rejected, so the next [accessToken] mints a fresh one
     * rather than handing back the same dead string from the cache.
     */
    suspend fun invalidate(token: String) {
        runCatching {
            Identity.getAuthorizationClient(appContext)
                .clearToken(ClearTokenRequest.builder().setToken(token).build())
                .await()
        }.onFailure {
            // Swallowed on purpose — a failed cache eviction shouldn't sink the
            // request. But it does mean the retry will reuse the same dead
            // token and 401 again, so log it or that is invisible.
            Log.w(TAG, "Could not clear a rejected Drive token", it)
        }
    }

    private fun outcomeOf(result: AuthorizationResult): Outcome {
        if (result.hasResolution()) {
            val pendingIntent = result.pendingIntent
                ?: throw DriveAuthException("Google asked for consent but provided no way to show it")
            return Outcome.NeedsConsent(pendingIntent)
        }
        val token = result.accessToken
            ?: throw DriveAuthException("Google returned no access token for Drive")
        return Outcome.Authorized(token)
    }

    private fun request(): AuthorizationRequest = AuthorizationRequest.builder()
        // appDataFolder only: a hidden, per-app folder. Non-sensitive, so no
        // Google app review, and nothing else in the user's Drive is reachable.
        .setRequestedScopes(listOf(Scope(SCOPE_DRIVE_APPDATA)))
        .build()

    companion object {
        const val SCOPE_DRIVE_APPDATA = "https://www.googleapis.com/auth/drive.appdata"
        private const val TAG = "DriveAuthorizer"
    }
}

/** Authorization failed in a way the user needs to hear about. */
open class DriveAuthException(message: String) : IOException(message)
