package dev.draftingroom5

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.draftingroom5.genealogy.GenealogyAiKeyStore
import dev.draftingroom5.genealogy.GenealogyDriveCredentialStore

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
 * Stores Gemini API key and Google Drive OAuth credentials once for all workspaces.
 */
@Composable
internal fun SharedAppSettingsDialog(
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val aiKeyStore = remember { GenealogyAiKeyStore(context) }
    val driveStore = remember { GenealogyDriveCredentialStore(context) }

    var hasGemini by remember { mutableStateOf(aiKeyStore.hasKey()) }
    var hasDrive by remember { mutableStateOf(driveStore.hasConfig()) }
    var geminiInput by remember { mutableStateOf("") }
    var showPasteDrive by remember { mutableStateOf(false) }
    var driveJsonInput by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf<String?>(null) }

    val driveFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val raw = runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()
        if (raw.isNullOrBlank()) {
            feedback = "Could not read selected file."
            return@rememberLauncherForActivityResult
        }
        val imported = driveStore.importFromJson(raw)
        hasDrive = driveStore.hasConfig()
        SharedAppSettingsBus.notifyChanged()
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
                        color = AppMint,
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
                                    feedback = "Gemini API key removed."
                                },
                            ) { Text("Remove") }
                        }
                    }
                }

                HorizontalDivider()

                // Section 2: Google Drive Connection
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
                        "Connects DraftingRoom5 to your Google Drive folders for photo archiving and genealogy sync.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { driveFilePicker.launch(arrayOf("application/json", "*/*")) }) {
                            Text(if (hasDrive) "Replace File" else "Import Config")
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
                                hasDrive = driveStore.hasConfig()
                                SharedAppSettingsBus.notifyChanged()
                                if (imported != null) {
                                    driveJsonInput = ""
                                    showPasteDrive = false
                                    feedback = "Google Drive connected."
                                } else {
                                    feedback = "Invalid Google Drive JSON."
                                }
                            },
                        ) { Text("Save Drive Config") }
                    }
                    if (hasDrive) {
                        TextButton(
                            onClick = {
                                driveStore.clear()
                                hasDrive = false
                                SharedAppSettingsBus.notifyChanged()
                                feedback = "Google Drive disconnected."
                            },
                            modifier = Modifier.padding(top = 2.dp),
                        ) { Text("Disconnect Google Drive") }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        },
    )
}
