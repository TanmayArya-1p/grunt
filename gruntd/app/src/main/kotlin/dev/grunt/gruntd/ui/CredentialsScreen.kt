package dev.grunt.gruntd.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.grunt.gruntd.StoredCredential
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The passkeys stored on this phone.
 *
 * A credential is per (relying party, user), so the same site appears once per
 * account. The list is the whole inventory: there is no hidden state, and
 * deleting one deletes the signing key with it.
 */
@Composable
fun CredentialsScreen(
    credentials: List<StoredCredential>,
    loading: Boolean,
    onDelete: (StoredCredential) -> Unit,
) {
    val t = LocalGruntTokens.current
    var pendingDelete by remember { mutableStateOf<StoredCredential?>(null) }

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(t.s4),
    ) {
        SectionHeader(
            "Credentials",
            trailing = { Text("${credentials.size}", color = t.muted, fontSize = 15.sp) },
        )
        VSpace(3)

        when {
            loading -> Caption("Loading…")
            credentials.isEmpty() -> {
                Notice("No passkeys yet.", color = t.muted)
            }
            else -> credentials.forEach { credential ->
                CredentialCard(credential) { pendingDelete = credential }
                VSpace(2)
            }
        }
    }

    pendingDelete?.let { credential ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete this passkey?", color = t.ink) },
            text = {
                Column {
                    Text(credential.rpId, color = t.accent, fontSize = 17.sp)
                    VSpace(2)
                    Text(
                        "The key is destroyed and cannot be recovered. You will " +
                            "need to register again on the site.",
                        color = t.inkSoft,
                        fontSize = 16.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(credential)
                    pendingDelete = null
                }) { Text("Delete", color = t.danger) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel", color = t.muted) }
            },
            containerColor = t.surface,
        )
    }
}

@Composable
private fun CredentialCard(credential: StoredCredential, onDelete: () -> Unit) {
    val t = LocalGruntTokens.current
    Panel {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(credential.rpId, color = t.ink, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                    Text(
                        shortId(credential.credentialId),
                        color = t.inkSoft,
                        fontSize = 14.sp,
                    )
                }
                Pill("Passkey", t.accent)
            }
            VSpace(3)
            Rule()
            VSpace(3)
            LabeledRow("Key alias", credential.keyAlias)
            LabeledRow("Sign count", credential.signCount.toString())
            if (credential.createdAt > 0) {
                LabeledRow("Created", formatDate(credential.createdAt))
            }
            if (credential.userHandle.isNotEmpty()) {
                LabeledRow("User", hex(credential.userHandle))
            }
            VSpace(3)
            Row {
                SecondaryButton("Delete", color = t.danger, onClick = onDelete)
            }
        }
    }
}

/** First four bytes of the credential id: enough to tell two apart. */
private fun shortId(id: ByteArray): String =
    id.take(4).joinToString("") { "%02x".format(it) } + "…"

private fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

private fun formatDate(millis: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
