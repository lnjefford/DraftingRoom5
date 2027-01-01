package dev.draftingroom5

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.draftingroom5.genealogy.GenealogyAiKeyStore
import dev.draftingroom5.genealogy.GenealogyDriveCredentialStore
import kotlinx.coroutines.launch

/**
 * Lightweight change notifier so workspaces (Photos, Genealogy, etc.) immediately refresh
 * connection badges whenever shared credentials are updated in the left-drawer App Settings popup.
 */
internal object SharedAppSettingsBus {
    var revision by mutableIntStateOf(0)
        private set

    fun notifyChanged() {
        revision++
    }
}

internal fun sharedSettingsSummary(hasGemini: Boolean, hasDrive: Boolean): String = when {
    hasGemini && hasDrive -> "Gemini AI & Google Drive connected"
    hasGemini -> "Gemini AI connected · Drive not set"
    hasDrive -> "Google Drive connected · Gemini not set"
    else -> "Set up Gemini AI & Google Drive"
}

/**
 * App-wide shared credentials popup opened from the left workspace drawer.
 * Stores Gemini API key and native Google Drive Sign-In once for all workspaces.
 */
@Composable
internal fun SharedAppSettingsDialog(
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val aiKeyStore = remember { GenealogyAiKeyStore(context) }
    val driveStore = remember { GenealogyDriveCredentialStore(context) }

    var hasGemini by remember { mutableStateOf(aiKeyStore.hasKey()) }
    var driveConfig by remember { mutableStateOf(driveStore.load()) }
    val hasDrive = driveConfig?.hasAuth == true
    val driveEmail = driveConfig?.accountEmail.orEmpty()

    var geminiInput by remember { mutableStateOf("") }
    var driveBusy by remember { mutableStateOf(false) }
    var showAdvancedJson by remember { mutableStateOf(false) }
    var showPasteDrive by remember { mutableStateOf(false) }
    var driveJsonInput by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf<String?>(null) }
    var feedbackIsError by remember { mutableStateOf(false) }

    fun finishNativeSignIn(accessToken: String, initialEmail: String) {
        scope.launch {
            driveBusy = true
            runCatching {
                GoogleDriveNativeAuth.completeSignInAndSave(context, accessToken, initialEmail)
            }.onSuccess { saved ->
                driveConfig = saved
                feedbackIsError = false
                feedback = if (saved.accountEmail.isNotBlank()) {
                    "Signed in to Google Drive as ${saved.accountEmail}."
                } else {
                    "Signed in to Google Drive."
                }
            }.onFailure { err ->
                feedbackIsError = true
                feedback = err.message ?: "Could not save Google Drive sign-in."
            }
            driveBusy = false
        }
    }

    val googleAuthLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            driveBusy = false
            feedbackIsError = true
            feedback = "Google sign-in was canceled."
            return@rememberLauncherForActivityResult
        }
        GoogleDriveNativeAuth.extractResultFromIntent(context, result.data)
            .onSuccess { (token, email) -> finishNativeSignIn(token, email) }
            .onFailure { err ->
                driveBusy = false
                feedbackIsError = true
                feedback = err.message ?: "Google Drive access was not granted."
            }
    }

    fun launchGoogleSignIn(switchAccount: Boolean = false) {
        if (driveBusy) return
        driveBusy = true
        feedback = null
        feedbackIsError = false
        scope.launch {
            if (switchAccount) {
                GoogleDriveNativeAuth.signOut(context)
                driveConfig = null
            }
            GoogleDriveNativeAuth.startSignIn(
                context = context,
                onNeedConsent = { request -> googleAuthLauncher.launch(request) },
                onAccessToken = { token, email -> finishNativeSignIn(token, email) },
                onError = { message ->
                    driveBusy = false
                    feedbackIsError = true
                    feedback = message
                },
            )
        }
    }

    val driveFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val raw = runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()
        if (raw.isNullOrBlank()) {
            feedbackIsError = true
            feedback = "Could not read selected file."
            return@rememberLauncherForActivityResult
        }
        val imported = driveStore.importFromJson(raw)
        driveConfig = driveStore.load()
        SharedAppSettingsBus.notifyChanged()
        feedbackIsError = imported == null
        feedback = if (imported != null) {
            "Google Drive connected for Genealogy & Photos."
        } else {
            "Invalid Google Drive JSON."
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("App Settings", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    "Shared across Genealogy and Photos. Stored encrypted on this device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                feedback?.let { msg ->
                    Text(
                        msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (feedbackIsError) MaterialTheme.colorScheme.error else AppMint,
                        fontWeight = FontWeight.Medium,
                    )
                }

                // Section 1: Gemini AI Key
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Gemini AI Key", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (hasGemini) "Connected" else "Not set",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (hasGemini) AppMint else AppGold,
                        )
                    }
                    Text(
                        "Powers AI search, photo tagging, album stories, and genealogy research.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = geminiInput,
                        onValueChange = { geminiInput = it },
                        label = { Text(if (hasGemini) "Replace API key" else "Paste Gemini API key") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = geminiInput.trim().length >= 8,
                            onClick = {
                                val ok = aiKeyStore.save(geminiInput.trim())
                                hasGemini = aiKeyStore.hasKey()
                                feedbackIsError = !ok
                                if (ok) {
                                    geminiInput = ""
                                    SharedAppSettingsBus.notifyChanged()
                                    feedback = "Gemini API key saved."
                                } else {
                                    feedback = "Enter a valid Gemini API key."
                                }
                            },
                        ) { Text(if (hasGemini) "Update Key" else "Save Key") }
                        if (hasGemini) {
                            TextButton(
                                onClick = {
                                    aiKeyStore.clear()
                                    hasGemini = false
                                    SharedAppSettingsBus.notifyChanged()
                                    feedbackIsError = false
                                    feedback = "Gemini API key removed."
                                },
                            ) { Text("Remove") }
                        }
                    }
                }

                HorizontalDivider()

                // Section 2: Google Drive Sign-In
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Google Drive", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (hasDrive) "Connected" else "Not connected",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (hasDrive) AppMint else AppGold,
                        )
                    }
                    Text(
                        if (hasDrive && driveEmail.isNotBlank()) {
                            "Signed in as $driveEmail for your Family Archive and genealogy sync."
                        } else {
                            "Sign in with your Google account so DraftingRoom5 can access your Family Archive and genealogy folders."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!hasDrive) {
                        Button(
                            enabled = !driveBusy,
                            onClick = { launchGoogleSignIn(switchAccount = false) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (driveBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                            } else {
                                Icon(Icons.Default.AccountCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(if (driveBusy) "Signing in…" else "Sign in with Google")
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                enabled = !driveBusy,
                                onClick = { launchGoogleSignIn(switchAccount = true) },
                            ) {
                                Text(if (driveBusy) "Switching…" else "Switch Account")
                            }
                            TextButton(
                                enabled = !driveBusy,
                                onClick = {
                                    scope.launch {
                                        driveBusy = true
                                        GoogleDriveNativeAuth.signOut(context)
                                        driveConfig = null
                                        driveBusy = false
                                        feedbackIsError = false
                                        feedback = "Signed out of Google Drive."
                                    }
                                },
                            ) { Text("Sign Out") }
                        }
                    }

                    TextButton(
                        onClick = { showAdvancedJson = !showAdvancedJson },
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp),
                    ) {
                        Text(
                            if (showAdvancedJson) "Hide manual JSON config" else "Advanced: import JSON config",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    if (showAdvancedJson) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { driveFilePicker.launch(arrayOf("application/json", "*/*")) }) {
                                Text("Import File")
                            }
                            OutlinedButton(onClick = { showPasteDrive = !showPasteDrive }) {
                                Text(if (showPasteDrive) "Hide Paste" else "Paste JSON")
                            }
                        }
                        if (showPasteDrive) {
                            OutlinedTextField(
                                value = driveJsonInput,
                                onValueChange = { driveJsonInput = it },
                                label = { Text("dr5-drive-config.json contents") },
                                minLines = 3,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                enabled = driveJsonInput.isNotBlank(),
                                onClick = {
                                    val imported = driveStore.importFromJson(driveJsonInput)
                                    driveConfig = driveStore.load()
                                    SharedAppSettingsBus.notifyChanged()
                                    feedbackIsError = imported == null
                                    if (imported != null) {
                                        driveJsonInput = ""
                                        showPasteDrive = false
                                        showAdvancedJson = false
                                        feedback = "Google Drive connected."
                                    } else {
                                        feedback = "Invalid Google Drive JSON."
                                    }
                                },
                            ) { Text("Save Drive Config") }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        },
    )
}
