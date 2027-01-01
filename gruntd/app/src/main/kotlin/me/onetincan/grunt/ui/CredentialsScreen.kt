package me.onetincan.grunt.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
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
import me.onetincan.grunt.CredentialsState
import me.onetincan.grunt.StoredCredential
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
    state: CredentialsState,
    onDelete: (StoredCredential) -> Unit,
) {
    val t = LocalGruntTokens.current
    var pendingDelete by remember { mutableStateOf<StoredCredential?>(null) }
    // Which row has its full credential id on show. One at a time: the id is a
    // thing you read, not a thing you compare side by side.
    var expandedId by remember { mutableStateOf<String?>(null) }

    // LazyColumn rather than a Column with verticalScroll. The old version
    // composed every credential eagerly, which is fine at five and wasteful at
    // five hundred. A passkey store only grows.
    LazyColumn(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = t.s4),
        contentPadding = PaddingValues(top = t.s4, bottom = t.s4),
    ) {
        item {
            SectionHeader(
                "Passkeys",
                trailing = { Text("${credentials.size}", color = t.muted, fontSize = 15.sp) },
            )
            VSpace(2)
        }

        when (state) {
            is CredentialsState.Loading -> item {
                // A shape, not the word "Loading…". Mono makes a bare word look
                // like a stuck terminal, and skeleton rows stop the layout
                // jumping when the real content arrives.
                repeat(3) {
                    SkeletonRow()
                    VSpace(2)
                }
            }

            // The store is there but cannot be decrypted. Every passkey on this
            // phone is gone, and saying "no passkeys yet" would be a lie: it
            // would read as a fresh install, and the user would find out only
            // when a site refuses them.
            is CredentialsState.Unreadable -> item {
                VSpace(2)
                Notice(state.reason, color = t.danger)
                VSpace(3)
                Text(
                    "The passkeys stored here cannot be recovered. Register " +
                        "again on each site that needs one, using its " +
                        "\"add a security key\" or \"add a passkey\" option.",
                    color = t.inkSoft,
                    fontSize = 15.sp,
                    lineHeight = 21.sp,
                )
            }

            is CredentialsState.Failed -> item {
                VSpace(2)
                Notice(
                    "Your passkeys could not be read.",
                    color = t.danger,
                )
                VSpace(3)
                Text(
                    state.reason,
                    color = t.muted,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                )
                VSpace(3)
                Text(
                    "This is a read failure, not necessarily a loss. Restart " +
                        "the app to try again.",
                    color = t.inkSoft,
                    fontSize = 15.sp,
                    lineHeight = 21.sp,
                )
            }

            is CredentialsState.Loaded -> {
                if (state.credentials.isEmpty()) {
                    item {
                        VSpace(3)
                        Text(
                            "No passkeys yet.",
                            color = t.ink,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        VSpace(2)
                        Text(
                            "Register one from a site on a laptop that can " +
                                "reach this phone. The site will ask the phone " +
                                "to create it.",
                            color = t.inkSoft,
                            fontSize = 15.sp,
                            lineHeight = 21.sp,
                        )
                    }
                } else {
                    items(state.credentials, key = { hex(it.credentialId) }) { credential ->
                        val id = hex(credential.credentialId)
                        CredentialRow(
                            credential = credential,
                            expanded = expandedId == id,
                            onToggleExpand = {
                                expandedId = if (expandedId == id) null else id
                            },
                            onDelete = { pendingDelete = credential },
                        )
                    }
                }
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

/**
 * One credential, as a table row.
 *
 * This was a `Panel` card costing about 140dp to convey three facts, so 3.5
 * credentials fitted on screen and a user with thirty scrolled eight screens of
 * mostly-empty cards. Three specific things were wrong with it:
 *
 *  - The `Passkey` pill was a constant. Every row here is a passkey; that is
 *    what the screen is. It held the top-right corner, which is the
 *    highest-attention spot on the row, to say nothing.
 *  - `Created` was the largest body text, as a `LabeledRow` value at 16sp bold.
 *    A creation timestamp is forensic metadata, and it outranked the credential's
 *    own identity.
 *  - The id was four bytes in the smallest, dimmest text on the card, directly
 *    beneath a 17sp rpId. When two credentials are both `webauthn.test`, which
 *    the KDoc says is the normal case, that truncated hex is the only thing
 *    telling them apart, and it was the least legible element.
 *
 * So: rpId and the id are the identity line, the timestamp is demoted to a
 * right-aligned aside, `signCount` takes the pill's place because it
 * distinguishes a live credential from one registered and abandoned, and the
 * whole row is tappable for the full id.
 */
@Composable
private fun CredentialRow(
    credential: StoredCredential,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onDelete: () -> Unit,
) {
    val t = LocalGruntTokens.current

    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggleExpand)
            .padding(vertical = t.s3),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(
                    credential.rpId,
                    color = t.ink,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                )
                VSpace(1)
                // The full id when tapped. Truncated by default because 32
                // bytes of hex is unreadable, but it is the identifier you paste
                // into a bug report or a site's settings, so it is reachable.
                Text(
                    if (expanded) hex(credential.credentialId) else shortId(credential.credentialId),
                    color = if (expanded) t.accent else t.inkSoft,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                )
            }
            Spacer(Modifier.width(t.s3))
            Column(horizontalAlignment = Alignment.End) {
                if (credential.createdAt > 0) {
                    Text(
                        formatDate(credential.createdAt),
                        color = t.muted,
                        fontSize = 13.sp,
                    )
                }
                VSpace(1)
                Text(
                    if (credential.signCount > 0) {
                        "${credential.signCount} signature${if (credential.signCount == 1L) "" else "s"}"
                    } else {
                        "unused"
                    },
                    color = t.muted,
                    fontSize = 13.sp,
                )
            }
        }

        if (expanded) {
            VSpace(2)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Text(
                    "Delete",
                    color = t.muted,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onDelete)
                        .padding(horizontal = t.s3, vertical = t.s2),
                )
            }
        }
        Rule()
    }
}

/** First four bytes of the credential id: enough to tell two apart. */
private fun shortId(id: ByteArray): String =
    id.take(4).joinToString("") { "%02x".format(it) } + "…"

/**
 * A placeholder row for the loading state.
 *
 * Two bars at the row's real heights, so the list does not jump when the
 * credentials arrive. Drawn in the line colour rather than the surface colour:
 * on a near-black canvas a surface-coloured block is invisible, and the row
 * would look like empty space rather than something loading.
 */
@Composable
private fun SkeletonRow() {
    val t = LocalGruntTokens.current
    Column(Modifier.fillMaxWidth().padding(vertical = t.s3)) {
        Box(
            Modifier
                .fillMaxWidth(0.45f)
                .height(14.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(t.line),
        )
        VSpace(1)
        Box(
            Modifier
                .fillMaxWidth(0.30f)
                .height(11.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(t.line),
        )
        VSpace(1)
        Rule()
    }
}

private fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

private fun formatDate(millis: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
