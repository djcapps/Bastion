package com.bastion.app.rdp

import com.bastion.app.data.HostSnapshotData
import com.bastion.app.data.SavedHost
import com.bastion.app.data.acceptsPairing
import com.bastion.app.data.withExistingProfile
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DesktopTest {
    private val host = SavedHost("uuid","Workstation","192.0.2.4","100.64.1.2",certSha256="a".repeat(64))
    private val target = DesktopProfile.default(host).copy(user="operator",pin="B".repeat(64),sealedPassword="sealed")

    @Test fun oldLoginKeepsItsKeyAndDoesNotEnableExperimentalVideo() {
        val old = JSONObject(target.encode("machine")).apply { remove("video"); remove("compactPointer") }
        val restored = DesktopProfile.decode("machine",old.toString())
        assertEquals(target,restored)
        val changed = restored.copy(video=true,compactPointer=false,resolution=Resolution.HD).bind(target)
        assertEquals("sealed",changed.afterLogin("",target).sealedPassword)
        assertArrayEquals(restored.associatedData("machine"),changed.associatedData("machine"))
        assertEquals(changed,DesktopProfile.decode("machine",changed.encode("machine")))
    }

    @Test fun onlyExplicitSuccessfulReplacementChangesAnExistingNlaSecret() {
        assertEquals(target,target.afterLogin("",target))
        assertEquals("new",target.afterLogin("new",target).sealedPassword)
        val once = target.copy(user="different").bind(target)
        assertEquals("",once.sealedPassword)
        assertEquals(target,once.afterLogin("",target))
        assertEquals("different",once.afterLogin("new",target).user)
        assertEquals(target,target.copy(nla=false).bind(target).afterLogin("",target))
        assertEquals("",once.copy(nla=false).afterLogin("new",once).sealedPassword)
        assertEquals("sealed",target.sealedPassword)
    }

    @Test fun pairingValidatesTargetAndKeepsSameMachineIdentity() {
        val fresh = host.copy(id="new-id",name="Another name")
        assertTrue(fresh.acceptsPairing("test-code"))
        assertEquals(host.id,fresh.withExistingProfile(listOf(host)).id)
        assertFalse(fresh.acceptsPairing(""))
        assertFalse(fresh.copy(certSha256="bad").acceptsPairing("test-code"))
        assertFalse(fresh.copy(port=0).acceptsPairing("test-code"))
        assertFalse(fresh.copy(lanIp="https://host/path").acceptsPairing("test-code"))
        assertFalse(fresh.copy(name="fake\nnext").acceptsPairing("test-code"))
        assertFalse(fresh.copy(lanIp=null,tailscaleIp=null).acceptsPairing("test-code"))
    }

    @Test fun sameNameMachinesStayDistinctAcrossAddressChangesAndAliases() {
        val other = host.copy(id = "other", certSha256 = "f".repeat(64))
        val peers = listOf(host, other)
        assertNotEquals(host.displayLabel(peers), other.displayLabel(peers))
        val similar = other.copy(certSha256 = host.certSha256.dropLast(1) + "b")
        val similarPeers = listOf(host, similar)
        assertNotEquals(host.displayLabel(similarPeers), similar.displayLabel(similarPeers))
        assertEquals(other.displayLabel(peers), other.copy(lastAddress = "192.0.2.7").displayLabel(peers))
        val named = other.copy(alias = "Lab")
        assertEquals("Lab", named.displayLabel(listOf(host, named)))
        assertEquals(host.name, host.displayLabel(listOf(host, named)))
    }

    @Test fun diagnosticsUseObservedCodecRatherThanVideoPreference() {
        val sample = Measurements(1,2,3,true,-1)
        assertEquals("",sample.decoder)
        assertEquals("software",sample.copy(codec=9).decoder)
        assertEquals("MediaCodec",sample.copy(codec=11).decoder)
        assertEquals("H.264 AVC444",sample.copy(codec=15).pipeline)
    }

    @Test fun legacyPairUsesExistingEndpointWithoutCredentials() {
        val old = SavedHost.fromJson(host.toJson())
        assertNull(old.rdpPort)
        assertEquals(DesktopProfile("100.64.1.2",3389),DesktopProfile.default(old))
        assertFalse(old.toJson().has("rdp_port"))
        assertNull(SavedHost.fromJson(old.toJson().put("rdp_port",65536)).rdpPort)
    }

    @Test fun snapshotAndQrPortSurviveOldAgent() {
        val updated = HostSnapshotData.fromJson(JSONObject().put("rdp_port",43389)).updateSavedDetails(host)
        val restored = SavedHost.fromJson(updated.toJson())
        assertEquals(43389,DesktopProfile.default(restored).port)
        assertEquals(43389,HostSnapshotData.fromJson(JSONObject()).updateSavedDetails(restored).rdpPort)
        assertEquals(host.id,restored.id)
    }

    @Test fun onlyAuthenticatedListenerCanFollowNewRoutes() {
        val moved = host.copy(lastAddress="192.0.2.17", rdpPort=3389, rdpFingerprint=target.pin)
        val profile = target.copy(lastRoute="192.0.2.4", followHost=true)
        assertEquals(listOf("192.0.2.4","192.0.2.17","100.64.1.2"), profile.routes(moved))
        assertEquals(listOf("192.0.2.17","100.64.1.2"), profile.routes(moved.copy(lanIp=null)))
        assertEquals(listOf(profile.address), profile.routes(moved.copy(rdpPort=3390)))
        assertEquals(listOf(profile.address), profile.routes(moved.copy(rdpFingerprint=null)))
        assertEquals(listOf(profile.address), profile.routes(moved.copy(rdpFingerprint="C".repeat(64))))
        val manual = profile.copy(address="other").bind(profile)
        assertFalse(manual.followHost)
        assertEquals("", manual.lastRoute)
        assertEquals(listOf("other"), manual.routes(moved))
        assertEquals(profile, DesktopProfile.decode("machine", profile.encode("machine")))
        assertArrayEquals(target.associatedData("machine"),profile.associatedData("machine"))
    }

    @Test fun windowsAccountFormsPreserveTheOriginalLogin() {
        val qualified = target.copy(user="OFFICE\\operator")
        assertEquals("OFFICE", qualified.realm)
        assertEquals("operator", qualified.account)
        assertEquals("OFFICE\\operator", DesktopProfile.decode("machine", qualified.encode("machine")).user)
        val upn = target.copy(user="operator@example.org")
        assertEquals("", upn.realm)
        assertEquals(upn.user, upn.account)
        assertEquals("office", target.copy(domain="office").realm)
        assertFalse(target.copy(user="OFFICE\\").valid)
    }

    @Test fun trustBoundToMachineAndEndpoint() {
        assertEquals(target,DesktopProfile.decode("machine",target.encode("machine")))
        assertTrue(runCatching { DesktopProfile.decode("wrong",target.encode("machine")) }.isFailure)
        listOf(target.copy(address="other"),target.copy(port=3390)).forEach {
            val edited = it.bind(target)
            assertEquals("",edited.pin)
            assertEquals("",edited.sealedPassword)
        }
        assertFalse(target.associatedData("a").contentEquals(target.associatedData("b")))
        assertFalse(target.associatedData("a").contentEquals(target.copy(pin="bad").associatedData("a")))
    }

    @Test fun loginChangesInvalidateSavedPasswordButDisplayChangesDoNot() {
        listOf(target.copy(nla=false),target.copy(domain="other"),target.copy(user="guest")).forEach {
            val edited = it.bind(target)
            assertEquals(target.pin,edited.pin)
            assertTrue(edited.sealedPassword.isEmpty())
        }
        assertEquals(target.sealedPassword,target.copy(resolution=Resolution.HD).bind(target).sealedPassword)
        assertFalse(target.encode("uuid").contains("\"password\""))
    }

    @Test fun invalidSettingsCannotConnect() {
        listOf(target.copy(port=-1),target.copy(port=65536),target.copy(address="a:80/path"),
            target.copy(user=""),target.copy(address="host x"),target.copy(domain="a\u0000b")).forEach {
            assertFalse(it.valid)
        }
        assertTrue(target.copy(address="2001:db8::1").valid)
        assertTrue(target.copy(user="",nla=false).valid)
    }

    @Test fun inputOnlyAfterClickAndOnlyOnce() {
        val messages = mutableListOf<List<Int>>()
        val input = RemoteInput { a,b,c,d -> messages.add(listOf(a,b,c,d)) }
        input.move(50 to 80)
        input.key(29,true)
        input.text("must not type")
        assertEquals(listOf(listOf(0,50,80,0)),messages)
        input.focus()
        input.key(29,true)
        input.button(51 to 81,0x1000,true)
        input.button(51 to 81,0x1000,true)
        input.blur()
        input.blur()
        input.key(29,false)
        input.text("late IME")
        assertEquals(listOf(0,3,1,5),messages.map { it.first() })
        assertFalse(input.focused)
    }

    @Test fun mouseExitEndsDragAndDoesNotRepeatPress() {
        val ops = mutableListOf<Int>()
        val route = RemoteInput { op,_,_,_ -> ops.add(op) }
        route.focus()
        route.button(4 to 9,0x2000,true)
        route.move(null)
        route.move(8 to 11)
        route.button(8 to 11,0x2000,false)
        assertEquals(listOf(1,5,0),ops)
    }

    @Test fun delayedUpOrRepeatAfterReconnectionIsDropped() {
        val ops = mutableListOf<Int>()
        val input = RemoteInput { op,_,_,_ -> ops.add(op) }
        input.focus()
        input.key(29,true)
        input.blur()
        input.focus()
        input.key(29,true,repeat=true)
        input.key(29,false)
        assertEquals(listOf(3,5),ops)
    }

    @Test fun modifierUpCanCarryANewerChordTimestamp() {
        val keys = mutableListOf<Int>()
        val route = RemoteInput { op,scan,down,_ -> if (op == 3) keys.add(if (down == 1) scan else -scan) }
        route.focus()
        route.key(29, true, downTime = 10)
        route.key(46, true, downTime = 20)
        route.key(46, false, downTime = 20)
        route.key(29, false, downTime = 20)
        route.chord(29, 47)
        assertEquals(listOf(29,46,-46,-29,29,47,-47,-29), keys)
    }

    @Test fun shortcutAndWheelMatchProtocolOrder() {
        val sent = mutableListOf<List<Int>>()
        val route = RemoteInput { a,b,c,d -> sent.add(listOf(a,b,c,d)) }
        route.focus()
        route.chord(29,56,0x153)
        assertEquals(listOf(29,56,0x153,0x153,56,29),sent.map { it[1] })
        assertEquals(listOf(1,1,1,0,0,0),sent.map { it[2] })
        route.scroll(5 to 7,-120)
        assertEquals(listOf(2,5,7,0x388),sent.last())
    }

    @Test fun aspectCorrectCoordinatesExcludeBothKindsOfLetterbox() {
        val narrow = Viewport(800,800,1920,1080)
        assertNull(narrow.point(400f,174f))
        assertNull(narrow.point(400f,625f))
        assertEquals(960 to 540,narrow.point(400f,400f))
        val wide = Viewport(1600,450,1920,1080)
        assertNull(wide.point(399f,200f))
        assertEquals(0 to 0,wide.point(400f,0f))
        assertNull(wide.point(1200f,0f))
    }

    @Test fun zoomAnchorsFocusAndPanIsClamped() {
        val view = Viewport(1200,800,1800,1200)
        val zoom = view.transform(300f,400f,2f,0f,0f)
        assertEquals(view.point(300f,400f),zoom.point(300f,400f))
        assertEquals(0 to 0,zoom.transform(0f,0f,1f,9999f,9999f).point(0f,0f))
        assertNull(zoom.point(-1f,4f))
        assertEquals(1f,zoom.transform(0f,0f,.1f,0f,0f).zoom,0f)
    }

    @Test fun maximizeMinimizeRestoreDoesNotLoseFloatGeometry() {
        val original = Bounds(25f,50f,450f,300f)
        val max = DesktopWindow(original,DesktopMode.MAX)
        assertEquals(DesktopMode.MAX,max.minimize().minimize().restore().mode)
        assertEquals(original,max.minimize().restore().restore().visible(760f,790f))
        assertEquals(Bounds(0f,0f,240f,130f),max.restore().visible(240f,130f))
        assertEquals(original,max.restore().visible(760f,790f))
    }

    @Test fun edgesAndCornersStayInBounds() {
        val box = Bounds(50f,70f,340f,260f)
        for (side in listOf("","l","r","t","b","tl","tr","bl","br"))
            for (dx in listOf(500f,-500f)) for (dy in listOf(500f,-500f)) {
                val next = box.drag(dx,dy,side,620f,600f)
                assertTrue(next.x >= 0 && next.y >= 0 && next.w >= 286 && next.h >= 190)
                assertTrue(next.x+next.w <= 620 && next.y+next.h <= 600)
            }
    }

    @Test fun automaticResolutionIsEvenAndBounded() {
        for (metered in listOf(true,false)) for (d in listOf(300 to 600,1600 to 1700,7680 to 4320)) {
            val (w,h) = Resolution.FIT.dimensions(d.first,d.second,metered)
            assertEquals(0,w%2+h%2)
            assertTrue(w*h <= if (metered) 1920*1080 else 3840*2160)
        }
        assertEquals(3840 to 2160,Resolution.UHD.dimensions(0,0,false))
    }

    @Test fun neverRetryAuthenticationOrTrustOrAFirstFailure() {
        RdpStatus.entries.filterNot { it==RdpStatus.INTERRUPTED || it==RdpStatus.UNAVAILABLE }.forEach {
            assertNull(retryDelay(it,true,0,true))
        }
        assertNull(retryDelay(RdpStatus.UNAVAILABLE,true,0,false))
        assertNull(retryDelay(RdpStatus.INTERRUPTED,false,0,true))
        assertEquals(listOf(1000L,2000L,4000L,null),(0..3).map {
            retryDelay(RdpStatus.INTERRUPTED,true,it,true)
        })
    }

    @Test fun authenticatedIntroductionOnlyAppliesToThatHostAndListener() {
        val host = com.bastion.app.data.SavedHost("known","desk","192.0.2.1",
            certSha256="1".repeat(64),rdpPort=3390,rdpFingerprint="E".repeat(64))
        val fresh = DesktopProfile.default(host)
        val introduced = fresh.forConnection(fresh,host,"")
        assertEquals(host.rdpFingerprint,introduced.pin)
        assertTrue(introduced.followHost)
        assertEquals("", fresh.copy(address="other").forConnection(fresh,host,"").pin)
        assertEquals("", fresh.copy(port=3389).forConnection(fresh,host,"").pin)
        assertEquals("", fresh.forConnection(fresh,host,"A".repeat(64)).pin)
        val another = fresh.copy(pin="D".repeat(64), sealedPassword="old")
        assertEquals(another.pin, fresh.forConnection(another,host,another.pin).pin)
        val moved = host.copy(lastAddress="192.0.2.2")
        assertEquals(moved.lastAddress, introduced.route(moved))
        assertEquals(fresh.address, introduced.route(moved.copy(rdpFingerprint="B".repeat(64))))
        assertEquals(fresh.address, another.route(moved))
        val saved = introduced.copy(trackpad=true)
        assertEquals(saved, DesktopProfile.decode("identity", saved.encode("identity")))
    }

    @Test fun manualRecoveryRefusesAgentPinsAndStaleCredentialsUntilVerified() {
        val stale = host.copy(rdpPort=3389, rdpFingerprint=target.pin)
        val reset = DesktopProfile.default(stale)
        val report = stale.copy(lastAddress="192.0.2.8", rdpFingerprint="C".repeat(64))
        val form = target.copy(followHost=true, lastRoute=report.lastAddress.orEmpty())
        val check = form.forConnection(reset,stale,"",manualCheck=true)
        assertTrue(check.pin.isEmpty() && check.sealedPassword.isEmpty())
        assertFalse(check.followHost)
        assertEquals(listOf(reset.address), check.routes(report))
        assertEquals(check,check.forConnection(reset,report,"",manualCheck=true))
        val verified = reset.copy(pin="D".repeat(64))
        assertEquals(verified,reset.forConnection(verified,report,verified.pin))
        assertEquals(verified,reset.forConnection(verified,report,verified.pin,manualCheck=true))
    }
}
