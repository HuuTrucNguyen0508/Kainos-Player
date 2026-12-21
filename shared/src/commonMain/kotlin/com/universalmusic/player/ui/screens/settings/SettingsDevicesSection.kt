package com.universalmusic.player.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.universalmusic.player.data.sync.HomeLanSyncRole
import com.universalmusic.player.data.sync.PendingCopyKey
import com.universalmusic.player.data.sync.SkippedCopy
import com.universalmusic.player.data.sync.key
import com.universalmusic.player.platform.platformLabel
import com.universalmusic.player.ui.PlatformBackHandler
import com.universalmusic.player.ui.reportsTextInputFocus
import com.universalmusic.player.ui.theme.LocalKainosPalette
import kotlinx.coroutines.flow.MutableStateFlow

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsDevicesSection(
    preferences: SettingsPreferencesPresenter,
    syncPresenter: SettingsSyncPresenter,
    /** False while the section sits off screen on the board: the pairing code stops refreshing until it is seen. */
    visible: Boolean = true,
) {
    DisposableEffect(syncPresenter) { onDispose { syncPresenter.dispose() } }
    val settings by preferences.state.collectAsState()
    val syncUi by syncPresenter.state.collectAsState()
    val syncStatus = syncUi.status
    val syncBusy = syncUi.busy
    val syncNotice = syncUi.notice
    var scanning by remember { mutableStateOf(false) }
    @Suppress("DEPRECATION") // LocalClipboard needs a platform ClipEntry; this is the common text path.
    val clipboard = LocalClipboardManager.current
    @Suppress("DEPRECATION")
    val pasteClipboard = { syncPresenter.pasted(clipboard.getText()?.text) }
    PlatformBackHandler(enabled = scanning) { scanning = false }
    val isDesktop = platformLabel() == "Linux"
    // A PC either runs the hub or, like a phone, pairs with another one (an always-on server).
    val throughAnotherHub = isDesktop && syncStatus.role == HomeLanSyncRole.CLIENT
    if (!isDesktop) Text("Devices and sync", style = MaterialTheme.typography.titleMedium)
    val comparingCode = syncUi.incoming != null || syncUi.pairing is PairingUiState.Confirming ||
        syncUi.pairing is PairingUiState.WaitingForPc
    val paired = if (throughAnotherHub) syncUi.trust.hub != null else syncUi.trust.peers.isNotEmpty()
    var manageDevices by remember { mutableStateOf(false) }
    val showSetup = !isDesktop || !paired || manageDevices || syncUi.trust.repairNeeded
    if (!comparingCode) {
        if (isDesktop) {
            DesktopToggle("Enable home sync", "Sync hearts, playlists and playlist pins. Audio copies need your approval.",
                syncStatus.enabled, syncPresenter::enable)
            if (paired || syncStatus.hubListening) {
                val hub = syncUi.trust.hub
                DesktopSettingRow(
                    if (throughAnotherHub) "Sync through another hub" else "This PC is the hub",
                    when {
                        throughAnotherHub -> hub?.displayName.orEmpty()
                        syncStatus.hubListening -> "Ready for pairing and sync"
                        else -> "Hub stopped"
                    },
                ) { SyncNow(syncUi, syncPresenter::syncNow) }
            }
            if (paired && !syncUi.trust.repairNeeded) {
                DesktopDisclosure(
                    "Pairing and devices",
                    if (throughAnotherHub) "Change or remove your hub, or reset this PC’s identity."
                    else "Manage paired devices, hub startup and this PC’s identity.",
                    manageDevices,
                ) { manageDevices = !manageDevices }
            }
        } else {
            Text(
                "Pair your phone with a PC on the same Wi-Fi. Compare the code on both screens, then confirm on each device. YouTube and local-file hearts sync both ways, and so do Spotify hearts when both devices use the same Spotify account. Playlist pins on Home follow, with their order; album and folder pins stay on each device. Audio transfers wait for your confirmation.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Enable home sync", style = MaterialTheme.typography.bodyLarge)
                Switch(
                    checked = syncStatus.enabled,
                    onCheckedChange = { enabled ->
                        syncPresenter.enable(enabled)
                    },
                )
            }
        }
        if (syncUi.trust.repairNeeded) {
            Text("Pair again to keep syncing", color = MaterialTheme.colorScheme.error)
        }
        if (isDesktop && showSetup) {
            SetupNote("Compare the code on both screens before confirming. Spotify hearts sync only between devices using the same account. Album and folder pins stay on this device.")
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                HubRoleOption(
                    title = "This PC is the hub",
                    detail = "Your phone pairs with this PC and syncs through it while it is on.",
                    selected = !throughAnotherHub,
                    enabled = !syncBusy,
                ) { syncPresenter.setRole(HomeLanSyncRole.HUB) }
                HubRoleOption(
                    title = "Sync through another hub",
                    detail = "Pair with a home server or another PC. This stops the hub on this PC.",
                    selected = throughAnotherHub,
                    enabled = !syncBusy,
                ) { syncPresenter.setRole(HomeLanSyncRole.CLIENT) }
            }
        }
    }
    syncUi.incoming?.let { incoming ->
        Text("${incoming.peerName} wants to pair", style = MaterialTheme.typography.titleMedium)
        incoming.code?.let { code ->
            Text(code.digits, style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
            Text("Confirm only if your phone shows the same code.")
        } ?: Text("Waiting for the phone's code.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !syncBusy && incoming.code != null && !incoming.pcConfirmed,
                onClick = { syncPresenter.confirmIncoming(incoming.attemptId) }) {
                Text(if (incoming.pcConfirmed) "Confirmed" else "Confirm")
            }
            OutlinedButton(enabled = !syncBusy,
                onClick = { syncPresenter.rejectIncoming(incoming.attemptId) }) { Text("Reject") }
        }
    }

    when (val pairing = syncUi.pairing) {
        PairingUiState.Idle -> Unit
        PairingUiState.Searching -> Text("Searching for PCs on your Wi-Fi…")
        is PairingUiState.Found -> {
            val device = if (isDesktop) "hub" else "PC"
            Text(
                if (pairing.scanned) "Is this your $device? Tap it to start pairing." else "Tap your $device to start pairing.",
                style = MaterialTheme.typography.bodyMedium,
            )
            pairing.hubs.forEach { hub ->
                OutlinedButton(onClick = { syncPresenter.pair(hub) }) {
                    Column {
                        Text(hub.name)
                        Text(hub.endpoint.authority, style = MaterialTheme.typography.bodySmall)
                        Text(hub.fp.chunked(16).joinToString(" "), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        is PairingUiState.Confirming -> {
            Text(pairing.hub.name, style = MaterialTheme.typography.titleMedium)
            Text(pairing.code.digits, style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
            Text(if (isDesktop) "Does this code match the one on your hub?" else "Does this code match the one on your PC?")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { syncPresenter.confirm() }) { Text("Confirm") }
                OutlinedButton(onClick = { syncPresenter.cancelPairing() }) { Text("Cancel") }
            }
        }
        is PairingUiState.WaitingForPc -> {
            Text(pairing.code.digits, style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
            Text("Confirm on ${pairing.hub.name} to finish pairing.")
            Text(
                "A hub without a window, such as a home server, shows the confirmation command in its log. Use that command on the hub with the code shown here.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = { syncPresenter.cancelPairing() }) { Text("Cancel") }
        }
        is PairingUiState.Paired -> Text("Paired with ${pairing.peer.displayName}", color = MaterialTheme.colorScheme.primary)
        is PairingUiState.Failed -> Text(pairing.reason, color = MaterialTheme.colorScheme.error)
    }
    if (syncUi.pairing is PairingUiState.Searching || syncUi.pairing is PairingUiState.Found) {
        OutlinedButton(onClick = { syncPresenter.cancelPairing() }) { Text("Cancel") }
    }
    val canStartPairing = (!isDesktop || throughAnotherHub) && (syncUi.pairing is PairingUiState.Idle ||
        syncUi.pairing is PairingUiState.Failed || syncUi.pairing is PairingUiState.Paired)
    if (canStartPairing && scanning) {
        Text("Point the camera at the code in Kainos on your PC, under Devices and sync.")
        PairingScanWindow(
            onScanned = { raw ->
                scanning = false
                syncPresenter.scanned(raw)
            },
            onUnavailable = { reason ->
                scanning = false
                syncPresenter.scanUnavailable(reason)
            },
        )
        OutlinedButton(onClick = { scanning = false }) { Text("Cancel") }
    } else if (canStartPairing && isDesktop && showSetup) {
        PastePairingLink(enabled = !syncBusy, onUse = syncPresenter::scanned, onPaste = pasteClipboard,
            onSearch = syncPresenter::search)
    } else if (canStartPairing && !isDesktop) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !syncBusy, onClick = { syncPresenter.search() }) { Text("Pair with a PC") }
            if (canScanPairingCode) {
                OutlinedButton(enabled = !syncBusy, onClick = { scanning = true }) { Text("Scan pairing code") }
            }
            // A hub without a window (an always-on server) prints its link; the phone cannot scan its own screen.
            // One tap reads the clipboard, so the keyboard never opens.
            OutlinedButton(enabled = !syncBusy, onClick = pasteClipboard) { Text("Paste pairing link") }
        }
    }
    if (showSetup && (!isDesktop || !comparingCode)) {
        (listOfNotNull(syncUi.trust.hub) + syncUi.trust.peers).forEach { peer ->
            Text(peer.displayName, style = MaterialTheme.typography.titleSmall)
            OutlinedButton(enabled = !syncBusy, onClick = { syncPresenter.removeDevice(peer.deviceId) }) {
                Text("Remove device")
            }
        }
        if (!isDesktop && syncStatus.hubListening) {
            Text("This PC is ready for pairing and sync", color = MaterialTheme.colorScheme.primary)
        }
        val pairingLink by remember(visible, syncPresenter) {
            if (visible) syncPresenter.pairingLink else MutableStateFlow(null)
        }.collectAsState()
        pairingLink?.takeUnless { comparingCode }?.let { link ->
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                PairingQrCode(link)
                Column(Modifier.widthIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Pair a phone with this code", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "On your phone, open Devices and sync in Kainos and tap Scan pairing code. You will still compare a 6-digit code on both screens before they pair.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    CopyPairingLink(link)
                }
            }
        }
        if (!isDesktop) SyncNow(syncUi, syncPresenter::syncNow)
        var confirmReset by remember { mutableStateOf(false) }
        val resetLabel = if (isDesktop) "Reset this PC's identity" else "Reset this phone's identity"
        OutlinedButton(enabled = !syncBusy, onClick = { confirmReset = true }) { Text(resetLabel) }
        if (confirmReset) {
            AlertDialog(
                onDismissRequest = { confirmReset = false },
                title = { Text(resetLabel) },
                text = { Text("This device will forget all paired devices. Pair again on both screens to keep syncing.") },
                confirmButton = { TextButton(onClick = {
                    confirmReset = false
                    syncPresenter.resetIdentity()
                }) { Text("Reset identity") } },
                dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
            )
        }
        if (isDesktop && !throughAnotherHub) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text("Start hub at login", modifier = Modifier.weight(1f))
                Switch(checked = settings.homeLanSyncHubAutostart, onCheckedChange = { preferences.setHubAutostart(it) })
            }
        }
    }
    var editVault by remember { mutableStateOf(false) }
    val folder = settings.homeLanSyncVaultFolder?.takeIf { it.isNotBlank() }
    if (isDesktop && !comparingCode) {
        DesktopDisclosure("Vault folder", folder ?: "Choose a folder for local music transfers.", editVault) {
            editVault = !editVault
        }
    }
    if (!isDesktop || (editVault && !comparingCode)) {
        if (!isDesktop) Text("Vault folder", style = MaterialTheme.typography.bodyLarge)
        if (!isDesktop) Text(
            settings.homeLanSyncVaultFolder?.ifBlank { null } ?: "Not set. Pick a writable music folder.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Vault: hearted tracks only", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Only sync local files that are app-hearted (by filename). YouTube hearts still sync as metadata.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = settings.homeLanSyncVaultHeartsOnly,
                onCheckedChange = { enabled ->
                    preferences.change { it.copy(homeLanSyncVaultHeartsOnly = enabled) }
                },
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { preferences.pickVaultFolder() }) {
                Text("Pick vault folder")
            }
            if (!settings.homeLanSyncVaultFolder.isNullOrBlank()) {
                OutlinedButton(onClick = { preferences.clearVaultFolder() }) {
                    Text("Clear vault")
                }
            }
        }
    }
    if (isDesktop && comparingCode) return
    syncStatus.vaultProgress?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        if (syncStatus.bytesTotal > 0) {
            Text(
                "${syncStatus.bytesTransferred / (1024 * 1024)} / ${syncStatus.bytesTotal / (1024 * 1024)} MiB",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    // Vault files and offline copies share one list; Transfer and Skip act on the ticked rows, or on all.
    val pendingRows = syncStatus.pendingTransfers.map { CopyRow(it.key, it.label, it.sizeBytes) } +
        syncStatus.pendingCachedAudio.map { CopyRow(it.key, it.label, it.offer.sizeBytes) }
    if (pendingRows.isNotEmpty()) {
        if (isDesktop) HorizontalDivider(color = LocalKainosPalette.current.hair)
        val pendingCount = pendingRows.size
        val pendingMiB = pendingRows.sumOf { it.sizeBytes } / (1024 * 1024)
        Text(
            "$pendingCount ${if (pendingCount == 1) "file" else "files"} to copy" +
                (if (pendingMiB > 0) " ($pendingMiB MiB)" else "") +
                (if (isDesktop) "" else ". Confirm to copy missing hearted files and offline copies."),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
        )
        SelectableCopies(
            rows = pendingRows,
            enabled = !syncBusy,
            shownAtFirst = 8,
            actions = listOf(
                CopyAction("Transfer", primary = true) { keys: Set<PendingCopyKey> -> syncPresenter.transferCopies(keys, confirm = true, plan = syncStatus.pendingPlan) },
                CopyAction("Skip") { keys: Set<PendingCopyKey> -> syncPresenter.transferCopies(keys, confirm = false, plan = syncStatus.pendingPlan) },
            ),
        )
    }
    if (syncStatus.skippedCopies.isNotEmpty()) {
        SkippedCopies(syncStatus.skippedCopies, enabled = !syncBusy, onUnskip = { syncPresenter.unskip(it, syncStatus.pendingPlan) })
    }
    if (syncStatus.pendingConflicts.isNotEmpty()) {
        Text(
            "Conflicts (${syncStatus.pendingConflicts.size}) same path, different content",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        SelectableCopies(
            rows = syncStatus.pendingConflicts.map { conflict ->
                CopyRow(conflict.relPath, "${conflict.relPath} (here ${formatCopySize(conflict.local.sizeBytes)}, " +
                    "other device ${formatCopySize(conflict.remote.sizeBytes)})", 0L)
            },
            enabled = !syncBusy,
            shownAtFirst = 5,
            actions = listOf(
                CopyAction("Keep local", allLabel = "Keep all local") { paths: Set<String> -> syncPresenter.resolve(paths, keepLocal = true, plan = syncStatus.pendingPlan) },
                CopyAction("Keep remote", allLabel = "Keep all remote") { paths: Set<String> -> syncPresenter.resolve(paths, keepLocal = false, plan = syncStatus.pendingPlan) },
            ),
        )
    }
    syncStatus.lastDetail?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    listOfNotNull(syncStatus.hubAutostartError, syncStatus.lastError).distinct().forEach {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    syncNotice?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

}

@Composable
private fun SyncNow(ui: SettingsSyncUiState, onSync: () -> Unit) {
    Button(
        enabled = !ui.busy && ui.status.enabled && (ui.trust.hub != null || ui.status.hubListening),
        onClick = onSync,
    ) { Text("Sync now") }
}

/** One of the two roles a PC can take in Home sync, as a radio row with a line of explanation. */
@Composable
private fun HubRoleOption(title: String, detail: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * A PC has no camera: it pairs with a hub by pasting the hub's `kainos-pair:` link (or finds one
 * on the Wi-Fi). The link only names the hub; both screens still compare the 6-digit code.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PastePairingLink(enabled: Boolean, onUse: (String) -> Unit, onPaste: () -> Unit, onSearch: () -> Unit) {
    var pasted by remember { mutableStateOf("") }
    Text("Pair with your hub", style = MaterialTheme.typography.titleSmall)
    Text(
        "Paste the hub's pairing link. A PC hub shows it under its pairing code; a hub without a window prints it with kainos-player --pair-link.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedTextField(
        value = pasted,
        onValueChange = { pasted = it },
        label = { Text("Pairing link (kainos-pair:…)") },
        singleLine = true,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().reportsTextInputFocus(),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(enabled = enabled && pasted.isNotBlank(), onClick = {
            onUse(pasted)
            pasted = ""
        }) { Text("Use link") }
        OutlinedButton(enabled = enabled, onClick = onPaste) { Text("Paste from clipboard") }
        OutlinedButton(enabled = enabled, onClick = onSearch) { Text("Find a hub on Wi-Fi") }
    }
}

/** The QR code's link as text, for a PC that pairs with this hub by pasting it. */
@Composable
private fun CopyPairingLink(link: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(link) { mutableStateOf(false) }
    TextButton(onClick = {
        clipboard.setText(AnnotatedString(link))
        copied = true
    }) { Text(if (copied) "Link copied" else "Copy pairing link for a PC") }
}

/** Skipped copies stay folded away; any of them can be offered again. */
@Composable
private fun SkippedCopies(
    copies: List<SkippedCopy>,
    enabled: Boolean,
    onUnskip: (List<SkippedCopy>) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Skipped (${copies.size})",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide" else "Show") }
    }
    if (!expanded) return
    Text(
        "Not offered again until the file changes.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    SelectableCopies(
        rows = copies.map { CopyRow(it, it.label, it.sizeBytes) },
        enabled = enabled,
        shownAtFirst = 20,
        actions = listOf(CopyAction("Un-skip") { picked: Set<SkippedCopy> -> onUnskip(picked.toList()) }),
    )
}

internal class CopyRow<K>(val key: K, val label: String, val sizeBytes: Long)

/** A button under a [SelectableCopies] list; it acts on the ticked rows, or on every row when none is ticked. */
internal class CopyAction<K>(
    val verb: String,
    val allLabel: String = "$verb all",
    val primary: Boolean = false,
    val run: (Set<K>) -> Unit,
)

/**
 * A list of copies with a checkbox per row and a Select all box. The [actions] read "Transfer all"
 * until rows are ticked, then "Transfer (3)", so one tap handles any number of files.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <K> SelectableCopies(
    rows: List<CopyRow<K>>,
    enabled: Boolean,
    shownAtFirst: Int,
    actions: List<CopyAction<K>>,
) {
    var ticked by remember { mutableStateOf(emptySet<K>()) }
    var showAll by remember { mutableStateOf(false) }
    val keys = rows.mapTo(LinkedHashSet()) { it.key }
    // Rows leave the list as copies finish or other screens skip them; a gone row is no longer ticked.
    val selected = ticked intersect keys
    if (rows.size > 1) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp).toggleable(
                value = selected.size == keys.size,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = { ticked = if (selected.size == keys.size) emptySet() else keys },
            ),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TriStateCheckbox(
                state = when (selected.size) {
                    0 -> ToggleableState.Off
                    keys.size -> ToggleableState.On
                    else -> ToggleableState.Indeterminate
                },
                onClick = null,
                enabled = enabled,
            )
            Text(
                if (selected.isEmpty()) "Select all" else "${selected.size} of ${keys.size} selected",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        actions.forEach { action ->
            val label = when {
                selected.isNotEmpty() -> "${action.verb} (${selected.size})"
                rows.size == 1 -> action.verb
                else -> action.allLabel
            }
            val onClick = {
                action.run(selected.ifEmpty { keys })
                ticked = emptySet()
            }
            if (action.primary) Button(enabled = enabled, onClick = onClick) { Text(label) }
            else OutlinedButton(enabled = enabled, onClick = onClick) { Text(label) }
        }
    }
    val shown = if (showAll) rows else rows.take(shownAtFirst)
    shown.forEach { row ->
        val checked = row.key in selected
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp).toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = { on -> ticked = if (on) selected + row.key else selected - row.key },
            ),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
            Text(
                row.label + if (row.sizeBytes > 0) " (${formatCopySize(row.sizeBytes)})" else "",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
        }
    }
    if (rows.size > shownAtFirst) {
        TextButton(onClick = { showAll = !showAll }) {
            Text(if (showAll) "Show fewer" else "Show ${rows.size - shownAtFirst} more")
        }
    }
}

private fun formatCopySize(bytes: Long): String = when {
    bytes >= 1024L * 1024 -> "${(bytes * 10 / (1024 * 1024)) / 10.0} MiB"
    else -> "${bytes / 1024} KiB"
}
