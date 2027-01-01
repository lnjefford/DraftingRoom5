package dev.draftingroom5

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.result.IntentSenderRequest
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import dev.draftingroom5.genealogy.DriveMailboxConfig
import dev.draftingroom5.genealogy.GenealogyDriveCredentialStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Native Google Sign-In / OAuth authorization for Google Drive using Google Play Services
 * [Identity.getAuthorizationClient]. Obtains and silently refreshes Drive access tokens
 * without requiring manual JSON files or embedded client secrets.
 */
internal object GoogleDriveNativeAuth {

    const val DRIVE_SCOPE_URI = "https://www.googleapis.com/auth/drive"
    private const val TOKEN_TTL_MS = 45L * 60L * 1000L
    private const val TOKEN_REFRESH_MARGIN_MS = 2L * 60L * 1000L

    private val refreshLock = Any()

    private fun buildRequest(): AuthorizationRequest =
        AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_SCOPE_URI)))
            .build()

    /**
     * Begins interactive Google Drive authorization. Either immediately returns a ready access
     * token (if already granted on this device) or emits an [IntentSenderRequest] for the
     * system account chooser / permission consent screen.
     */
    fun startSignIn(
        context: Context,
        onNeedConsent: (IntentSenderRequest) -> Unit,
        onAccessToken: (accessToken: String, initialEmail: String) -> Unit,
        onError: (String) -> Unit,
    ) {
        val activity = context.findActivity()
        val client = if (activity != null) {
            Identity.getAuthorizationClient(activity)
        } else {
            Identity.getAuthorizationClient(context.applicationContext)
        }
        client.authorize(buildRequest())
            .addOnSuccessListener { result ->
                val pending = result.pendingIntent
                if (result.hasResolution() && pending != null) {
                    onNeedConsent(IntentSenderRequest.Builder(pending.intentSender).build())
                } else {
                    val token = result.accessToken?.trim().orEmpty()
                    if (token.isNotBlank()) {
                        val email = runCatching { result.toGoogleSignInAccount()?.email.orEmpty() }.getOrDefault("")
                        onAccessToken(token, email)
                    } else {
                        onError("Google did not return a Drive access token. Please try again.")
                    }
                }
            }
            .addOnFailureListener { err ->
                onError(formatAuthError(err))
            }
    }

    /**
     * Completes interactive Google Drive authorization after the system consent Activity returns.
     */
    fun extractResultFromIntent(
        context: Context,
        data: Intent?,
    ): Result<Pair<String, String>> = runCatching {
        if (data == null) error("Google sign-in was canceled.")
        val result = Identity.getAuthorizationClient(context.applicationContext)
            .getAuthorizationResultFromIntent(data)
        val token = result.accessToken?.trim().orEmpty()
        if (token.isBlank()) error("Google Drive access was not granted.")
        val email = runCatching { result.toGoogleSignInAccount()?.email.orEmpty() }.getOrDefault("")
        token to email
    }

    /**
     * Persists a newly authorized native Google Drive session, enriching it with the signed-in
     * Google account email via Drive's `about?fields=user` endpoint so the UI can show which
     * account is connected.
     */
    suspend fun completeSignInAndSave(
        context: Context,
        accessToken: String,
        initialEmail: String = "",
    ): DriveMailboxConfig {
        val cfg = withContext(Dispatchers.IO) {
            val store = GenealogyDriveCredentialStore(context.applicationContext)
            val existing = store.load()
            val email = initialEmail.ifBlank { fetchDriveAccountEmail(accessToken) }
            val next = DriveMailboxConfig(
                authMode = DriveMailboxConfig.AUTH_MODE_NATIVE,
                accountEmail = email.ifBlank { existing?.accountEmail.orEmpty() },
                accessToken = accessToken,
                accessTokenExpiresAtMillis = System.currentTimeMillis() + TOKEN_TTL_MS,
                folderId = existing?.folderId.orEmpty(),
                folderName = existing?.folderName.orEmpty(),
            )
            store.save(next)
            next
        }
        SharedAppSettingsBus.notifyChanged()
        return cfg
    }

    /**
     * Returns a valid Drive access token for a natively signed-in user from a background thread,
     * silently refreshing via Google Play Services when the cached token approaches expiry.
     */
    fun getFreshAccessTokenBlocking(
        context: Context,
        store: GenealogyDriveCredentialStore,
        forceRefresh: Boolean = false,
    ): String = synchronized(refreshLock) {
        val appContext = context.applicationContext
        val cfg = store.load()
            ?: error("Google Drive is not connected. Open App Settings from the menu and tap Sign in with Google.")
        val now = System.currentTimeMillis()
        if (!forceRefresh && cfg.accessToken.isNotBlank() && cfg.accessTokenExpiresAtMillis > now + TOKEN_REFRESH_MARGIN_MS) {
            return@synchronized cfg.accessToken
        }
        val result = try {
            Tasks.await(
                Identity.getAuthorizationClient(appContext).authorize(buildRequest()),
                20L,
                TimeUnit.SECONDS,
            )
        } catch (err: Exception) {
            error("Could not refresh Google Drive sign-in: ${formatAuthError(err)}")
        }
        if (result.hasResolution() || result.accessToken.isNullOrBlank()) {
            error("Google Drive sign-in needs attention. Open App Settings from the menu and tap Sign in with Google.")
        }
        val freshToken = result.accessToken!!.trim()
        val resolvedEmail = cfg.accountEmail.ifBlank {
            runCatching { result.toGoogleSignInAccount()?.email.orEmpty() }.getOrDefault("")
        }
        store.save(
            cfg.copy(
                authMode = DriveMailboxConfig.AUTH_MODE_NATIVE,
                accountEmail = resolvedEmail,
                accessToken = freshToken,
                accessTokenExpiresAtMillis = System.currentTimeMillis() + TOKEN_TTL_MS,
            ),
        )
        freshToken
    }

    /**
     * Signs out of Google Drive, revoking the active OAuth token best-effort so the next
     * Sign in with Google tap lets the user choose a different Google account cleanly.
     */
    suspend fun signOut(context: Context) {
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            val store = GenealogyDriveCredentialStore(appContext)
            val existing = store.load()
            val tokenToRevoke = existing?.accessToken?.trim().orEmpty()
            if (tokenToRevoke.isNotBlank()) {
                runCatching { revokeOAuthToken(tokenToRevoke) }
            }
            store.clear()
        }
        SharedAppSettingsBus.notifyChanged()
    }

    private fun fetchDriveAccountEmail(accessToken: String): String = runCatching {
        val conn = (URL("https://www.googleapis.com/drive/v3/about?fields=user(emailAddress,displayName)")
            .openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 10_000
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $accessToken")
        }
        try {
            if (conn.responseCode !in 200..299) return@runCatching ""
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val user = JSONObject(text).optJSONObject("user") ?: return@runCatching ""
            user.optString("emailAddress").trim()
        } finally {
            conn.disconnect()
        }
    }.getOrDefault("")

    private fun revokeOAuthToken(token: String) {
        val encoded = URLEncoder.encode(token, "UTF-8")
        val conn = (URL("https://oauth2.googleapis.com/revoke?token=$encoded")
            .openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 8_000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        try {
            conn.outputStream.use { it.write(ByteArray(0)) }
            conn.responseCode
        } finally {
            conn.disconnect()
        }
    }

    private fun formatAuthError(err: Throwable): String {
        val api = err as? ApiException ?: err.cause as? ApiException
        return when (api?.statusCode) {
            12501 -> "Google sign-in was canceled."
            7 -> "Network error while signing in to Google. Check your connection and try again."
            10 -> "Google Sign-In configuration error (SHA-1/client mismatch). Make sure you're running the release APK."
            else -> err.localizedMessage?.takeIf { it.isNotBlank() } ?: "Google sign-in failed. Please try again."
        }
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
