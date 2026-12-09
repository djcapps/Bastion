package com.bastion.app.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProxmoxInventoryTest {
    private fun snapshot(cluster: String) = HostSnapshotData.fromJson(JSONObject("""{"proxmox":$cluster}"""))

    @Test fun clusterRowsAreSortedByNodeAndNumericIdAndKeepTypeAndStatus() {
        val cluster = snapshot("""{
            "name":"Test cluster","status":"ready","nodes":[
              {"name":"node-b","status":"offline","guests":[]},
              {"name":"node-a","status":"online","guests":[
                {"vmid":210,"kind":"lxc","name":"dns","status":"stopped","template":true},
                {"vmid":103,"kind":"qemu","name":"compute","status":"running","template":false}
              ]}
            ]}""").proxmox!!
        assertEquals("Test cluster", cluster.name)
        assertEquals(InventoryState.READY, cluster.state)
        assertEquals(listOf("node-a", "node-b"), cluster.nodes.map { it.name })
        assertEquals(listOf(103, 210), cluster.nodes.first().guests.map { it.vmid })
        assertEquals("offline", cluster.nodes.last().status)
        val guest = cluster.nodes.first().guests.last()
        assertEquals("stopped", guest.status)
        assertTrue(guest.template)
        assertEquals(1, cluster.vmCount)
        assertEquals(1, cluster.containerCount)
    }

    @Test fun emptyLoadingAndFailedSnapshotsRemainDistinct() {
        assertEquals(InventoryState.READY, snapshot("""{"name":"Lab","status":"ready","nodes":[]}""").proxmox!!.state)
        assertEquals(InventoryState.LOADING, snapshot("""{"name":"Lab","status":"loading"}""").proxmox!!.state)
        val failed = snapshot("""{"name":"Lab","status":"unavailable","message":"API unavailable"}""").proxmox!!
        assertEquals(InventoryState.UNAVAILABLE, failed.state)
        assertEquals("API unavailable", failed.message)
        assertTrue(failed.nodes.isEmpty())
        assertEquals(InventoryState.UNAVAILABLE, snapshot("""{"name":"Lab","status":"ready"}""").proxmox!!.state)
    }

    @Test fun configuredNameSurvivesRestartAndIsClearedByAnUnconfiguredAgent() {
        val host = SavedHost(id = "test", name = "host", certSha256 = "ab".repeat(32), reportedOs = ReportedOs("fedora", "Fedora"))
        assertNull(SavedHost.fromJson(host.toJson()).clusterName)
        val configured = snapshot("""{"name":"Cluster A","status":"unavailable"}""").updateSavedDetails(host)
        val stored = SavedHost.fromJson(configured.toJson())
        assertEquals("Cluster A", stored.clusterName)
        val ordinary = HostSnapshotData.fromJson(JSONObject())
        assertNull(ordinary.proxmox)
        assertNull(ordinary.updateSavedDetails(stored).clusterName)
        assertEquals(host.reportedOs, ordinary.updateSavedDetails(stored).reportedOs)
    }
}
