package com.bastion.app.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

enum class InventoryState { LOADING, READY, UNAVAILABLE }

data class ProxmoxGuest(val vmid: Int, val name: String, val kind: String, val status: String, val template: Boolean)

data class ProxmoxNode(val name: String, val status: String, val guests: List<ProxmoxGuest>)

data class ProxmoxInventory(
    val name: String,
    val state: InventoryState,
    val nodes: List<ProxmoxNode> = emptyList(),
    val message: String? = null
) {
    val vmCount = nodes.sumOf { node -> node.guests.count { it.kind == "qemu" } }
    val containerCount = nodes.sumOf { node -> node.guests.count { it.kind == "lxc" } }

    companion object {
        fun fromJson(o: JSONObject): ProxmoxInventory {
            val name = (o.opt("name") as? String)?.takeIf { it.isNotBlank() } ?: "Proxmox"
            return when (o.optString("status")) {
                "loading" -> ProxmoxInventory(name, InventoryState.LOADING)
                "ready" -> try {
                    val nodes = o.getJSONArray("nodes").mapObjects { node ->
                        val guests = node.getJSONArray("guests").mapObjects { guest ->
                            val id = guest.getInt("vmid")
                            val kind = guest.getString("kind")
                            if (id <= 0 || kind !in setOf("qemu", "lxc")) throw JSONException("Invalid guest")
                            ProxmoxGuest(id, guest.getString("name"), kind, guest.getString("status"), guest.optBoolean("template"))
                        }
                        ProxmoxNode(node.getString("name"), node.getString("status"), guests.sortedBy { it.vmid })
                    }
                    ProxmoxInventory(name, InventoryState.READY, nodes.sortedBy { it.name })
                } catch (_: JSONException) {
                    ProxmoxInventory(name, InventoryState.UNAVAILABLE, message = "Incomplete inventory from the agent.")
                }
                else -> ProxmoxInventory(name, InventoryState.UNAVAILABLE,
                    message = (o.opt("message") as? String)?.takeIf { it.isNotBlank() })
            }
        }

        private inline fun <T> JSONArray.mapObjects(transform: (JSONObject) -> T): List<T> =
            List(length()) { transform(getJSONObject(it)) }
    }
}
