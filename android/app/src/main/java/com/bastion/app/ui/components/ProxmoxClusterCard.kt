package com.bastion.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bastion.app.data.InventoryState
import com.bastion.app.data.ProxmoxGuest
import com.bastion.app.data.ProxmoxInventory
import com.bastion.app.ui.theme.BastionColors
import com.bastion.app.ui.theme.BastionShapes
import com.bastion.app.ui.theme.BastionType

private fun countLabel(number: Int, single: String) = "$number " + if (number == 1) single else "${single}s"

@Composable
internal fun ProxmoxClusterCard(
    name: String, hostName: String, inventory: ProxmoxInventory?, online: Boolean, connecting: Boolean,
    onReconnect: () -> Unit
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val summary = when {
        !online -> if (connecting) "Connecting to $hostName…" else "Workstation disconnected"
        inventory == null || inventory.state == InventoryState.LOADING -> "Loading inventory…"
        inventory.state == InventoryState.UNAVAILABLE -> "Inventory unavailable"
        else -> listOf(countLabel(inventory.nodes.size, "node"), countLabel(inventory.vmCount, "VM"),
            countLabel(inventory.containerCount, "container")).joinToString(" · ")
    }
    Surface(
        onClick = { open = true }, modifier = Modifier.fillMaxWidth(), shape = BastionShapes.RadiusSm,
        color = BastionColors.Obsidian100, border = BorderStroke(1.dp, BastionColors.Hairline)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("PROXMOX CLUSTER", style = BastionType.Overline)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(name, style = BastionType.Heading, modifier = Modifier.weight(1f))
                Text("View guests", style = BastionType.Label, color = BastionColors.Violet400)
            }
            Text(summary, style = BastionType.TermSm)
        }
    }
    if (open) {
        Dialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(
                modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(12.dp)
                    .heightIn(max = 720.dp).semantics { paneTitle = "$name cluster inventory" },
                shape = BastionShapes.RadiusSm, color = BastionColors.Void,
                border = BorderStroke(1.dp, BastionColors.Hairline)
            ) {
                Column {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(name, style = BastionType.Heading, modifier = Modifier.semantics { heading() })
                            Text("Proxmox · $hostName", style = BastionType.TermSm)
                        }
                        IconButton(onClick = { open = false }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Close cluster", tint = BastionColors.Bone)
                        }
                    }
                    HorizontalDivider(color = BastionColors.Hairline)
                    Text(summary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp), style = BastionType.Term)
                    when {
                        !online -> {
                            if (!connecting) TextButton(onClick = onReconnect, modifier = Modifier.padding(start = 8.dp)) {
                                Text("Reconnect to $hostName")
                            }
                        }
                        inventory == null || inventory.state == InventoryState.LOADING -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        inventory.state == InventoryState.UNAVAILABLE ->
                            Text(inventory.message ?: "The agent could not read the cluster inventory.",
                                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), style = BastionType.Body)
                        inventory.nodes.isEmpty() ->
                            Text("No nodes are visible to the agent.", Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                                style = BastionType.Body)
                        else -> NodeList(inventory)
                    }
                }
            }
        }
    }
}

@Composable
private fun NodeList(inventory: ProxmoxInventory) {
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
        inventory.nodes.forEach { node ->
            item(key = "node/${node.name}") {
                HorizontalDivider(color = BastionColors.Hairline)
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(node.name, modifier = Modifier.weight(1f).semantics { heading() }, style = BastionType.Heading)
                    ResourceStatus(node.status)
                }
                if (node.guests.isEmpty()) Text("No guests visible", Modifier.padding(bottom = 12.dp), style = BastionType.Body)
            }
            items(node.guests, key = { "guest/${node.name}/${it.vmid}" }) { guest -> GuestRow(guest) }
        }
    }
}

@Composable
private fun GuestRow(guest: ProxmoxGuest) {
    val kind = if (guest.kind == "lxc") "LXC" else "VM"
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 6.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            val identity = "$kind ${guest.vmid}" + if (guest.template) " · Template" else ""
            if (guest.name.isNotBlank()) Text(guest.name, style = BastionType.Body, color = BastionColors.Bone)
            Text(identity, style = BastionType.TermSm)
        }
        ResourceStatus(guest.status)
    }
}

@Composable
private fun ResourceStatus(status: String) {
    val color = when (status) {
        "online", "running" -> BastionColors.StatusOnline
        "offline", "paused" -> BastionColors.StatusWarn
        else -> BastionColors.Steel300
    }
    Text(status.ifBlank { "unknown" }, style = BastionType.TermSm, color = color)
}
