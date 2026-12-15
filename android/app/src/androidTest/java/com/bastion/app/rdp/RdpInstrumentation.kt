package com.bastion.app.rdp

import android.app.Activity
import android.app.Instrumentation
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Bundle
import com.bastion.app.data.SavedHost
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** No network by default. Optional loopback-only listener with an independently supplied pin. */
class RdpInstrumentation : Instrumentation() {
    private var pin: String? = null
    private var nla = false
    private var exercise = false
    private var video = false
    private var window = false
    private var fallback = false
    private var recentUnlock = false
    private var certificateOnly = false
    private val report = Bundle()

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        pin = arguments?.getString("pin")
        nla = arguments?.getString("nla") == "1"
        exercise = arguments?.getString("exercise") == "1"
        video = arguments?.getString("video") == "1"
        window = arguments?.getString("window") == "1"
        fallback = arguments?.getString("fallback") == "1"
        recentUnlock = arguments?.getString("recentUnlock") == "1"
        certificateOnly = arguments?.getString("certificateOnly") == "1"
        start()
    }

    override fun onStart() {
        try {
            repeat(32) {
                val id = create()
                RdpNative.stop(id)
                RdpNative.destroy(id)
                check(RdpNative.metrics(id) == null)
            }
            report.putString("cleanup", "32 handles closed")
            checkSessionAndStorage()
            checkNegotiation()
            runOnMainSync { InputFixture.run(targetContext) }
            report.putString("input","Android motion, key and IME events passed")
            if (certificateOnly) requireNotNull(pin)
            pin?.let { expected ->
                require(expected.matches(Regex("[A-F0-9]{64}")))
                verify("", expected, RdpStatus.CERTIFICATE)
                if (certificateOnly) {
                    report.putString("listener", "Certificate matched without signing in")
                    return@let
                }
                verify("0".repeat(64), expected, RdpStatus.CHANGED)
                if (nla) {
                    // One-use synthetic test account on the isolated loopback fixture only.
                    val ephemeral = java.net.Socket("127.0.0.1",33987).use { socket ->
                        socket.soTimeout = 3000
                        ByteArray(32).also { java.io.DataInputStream(socket.getInputStream()).readFully(it) }
                    }
                    try {
                        // The fixture owns exactly one disposable account and rejects an empty password.
                        if (recentUnlock) verifySavedLogin(expected,ephemeral)
                        else verify(expected, expected, RdpStatus.DENIED)
                        verify(expected, expected, RdpStatus.LIVE, ephemeral)
                    }
                    finally { ephemeral.fill(0) }
                } else {
                    verify(expected, expected, RdpStatus.LIVE)
                    if (window) report.putString("window", DesktopWindowFixture.run(this,expected,fallback))
                }
            }
            finish(Activity.RESULT_OK, report)
        } catch (e: Throwable) {
            report.putString("failure", e.stackTraceToString())
            finish(Activity.RESULT_CANCELED, report)
        }
    }

    private fun create() = RdpNative.create(targetContext.noBackupFilesDir.path).also { check(it != 0L) }

    // First X.224 packet is necessarily outside TLS. Record only the assertion.
    private fun checkNegotiation() {
        val local = java.net.InetAddress.getByName("127.0.0.1")
        java.net.ServerSocket(0,1,local).use { listener ->
            listener.soTimeout = 4000
            val id = create()
            val task = FutureTask {
                RdpNative.run(id,local.hostAddress!!,listener.localPort,"PrivateUser","PrivateRealm",
                    byteArrayOf(),"A".repeat(64),true,1280,800,false)
            }
            try {
                Thread(task).start()
                listener.accept().use { client ->
                    client.soTimeout = 3000
                    val wire = java.io.DataInputStream(client.getInputStream())
                    check(wire.readUnsignedShort() == 0x0300)
                    val payload = ByteArray(wire.readUnsignedShort() - 4).also(wire::readFully)
                    check(!payload.toString(Charsets.US_ASCII).contains("Private"))
                }
            } finally {
                RdpNative.stop(id)
                task.get(10, TimeUnit.SECONDS)
                RdpNative.destroy(id)
            }
        }
        report.putString("privacy","X.224 omitted username and domain")
    }

    // Requires the real, disposable NLA fixture plus an unlocked emulator.
    private fun verifySavedLogin(pin: String, password: ByteArray) {
        val app = targetContext.applicationContext as android.app.Application
        val host = SavedHost(java.util.UUID.randomUUID().toString(),"NLA fixture","127.0.0.1",
            certSha256="c".repeat(64),rdpPort=33986)
        val vault = DesktopVault(app)
        val target = DesktopProfile.default(host).copy(user="test",pin=pin)
        vault.write(host,target)
        lateinit var owner: DesktopSessions
        lateinit var session: DesktopSession
        fun awaitState(checkState: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
            while (System.nanoTime() < deadline) {
                var done = false
                runOnMainSync { done = checkState() }
                if (done) return
                Thread.sleep(30)
            }
            error("Timed out in ${session.status}, error ${session.error}")
        }
        fun open() {
            runOnMainSync { owner.open(host); session = owner.current!! }
            awaitState { !session.busy && session.status == RdpStatus.SETUP }
        }
        fun close() {
            runOnMainSync { session.disconnect() }
            awaitState { !session.busy }
            runOnMainSync { owner.dismiss(session) }
        }
        runOnMainSync { owner = DesktopSessions(app) }
        try {
            open()
            runOnMainSync { session.start(target,password.copyOf(),remember=true,saved=false) }
            awaitState { session.status == RdpStatus.LIVE && session.profile.sealedPassword.isNotEmpty() }
            close()
            val accepted = vault.read(host)
            check(accepted.sealedPassword.isNotEmpty())
            open()
            // Replacing a known good login with a rejected password must be non-destructive.
            runOnMainSync { session.start(session.profile,byteArrayOf(65),remember=true,saved=false) }
            awaitState { !session.busy }
            check(session.status == RdpStatus.DENIED && session.retryCount == 0)
            check(accepted == vault.read(host))
            close()
            open()
            runOnMainSync {
                session.prepareUnlock(session.profile,byteArrayOf(),true)
                session.completeUnlock(false)
                check(!session.busy && session.status == RdpStatus.SETUP)
                session.prepareUnlock(session.profile,byteArrayOf(),true)
                session.completeUnlock(true)
            }
            awaitState { session.status == RdpStatus.LIVE }
            close()
            open()
            runOnMainSync { session.forgetPassword() }
            awaitState { !session.busy }
            check(vault.read(host) == target)
            check(runCatching { vault.decrypt(host,accepted) }.isFailure)
            report.putString("returnLogin","NLA save, rejection rollback, cancel, reopen, reuse and forget passed")
        } finally {
            runOnMainSync { owner.current?.let(owner::dismiss) }
            vault.remove(host)
        }
    }

    private fun checkSessionAndStorage() {
        val app = targetContext.applicationContext as android.app.Application
        val host = SavedHost(java.util.UUID.randomUUID().toString(),"Fixture","127.0.0.1",certSha256="a".repeat(64))
        val profile = DesktopProfile.default(host).copy(user="fixture",pin="A".repeat(64))
        val vault = DesktopVault(app)
        vault.write(host,profile)
        try {
            check(vault.read(host) == profile)
            check(runCatching { vault.read(host.copy(certSha256="b".repeat(64))) }.isFailure)
            val encrypted = app.getSharedPreferences("desktop_v1",0).getString(host.id,null)!!
            check(!encrypted.contains(profile.pin) && !encrypted.contains(profile.address))
            val lock = app.getSystemService(android.app.KeyguardManager::class.java)
            if (!lock.isDeviceSecure) {
                check(runCatching { vault.encrypt(host,profile,byteArrayOf(1)) }.isFailure)
                report.putString("credential","lockless device refused password persistence")
            } else if (recentUnlock) {
                val sample = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
                val protected = profile.copy(sealedPassword=vault.encrypt(host,profile,sample))
                vault.write(host,protected)
                val opened = vault.decrypt(host,vault.read(host))
                check(sample.contentEquals(opened))
                sample.fill(0)
                opened.fill(0)
                check(runCatching { vault.decrypt(host,protected.copy(port=3390)) }.isFailure)
                report.putString("credential","authenticated Keystore round trip, endpoint change rejected")
            }
            runOnMainSync {
                val manager = DesktopSessions(app)
                manager.open(host)
                val session = manager.current!!
                val pending = byteArrayOf(1,2,3)
                session.prepareUnlock(profile,pending,false)
                session.completeUnlock(false)
                check(pending.all { it == 0.toByte() })
                check(!session.input.focused)
                manager.open(host)
                session.minimize()
                val moved = host.copy(lastAddress = "127.0.0.2", alias = "Moved")
                manager.refresh(listOf(moved.copy(certSha256 = "b".repeat(64))))
                check(session.host == host)
                manager.refresh(listOf(moved))
                check(session.host == moved)
                manager.open(moved)
                check(manager.items.size == 1 && manager.current === session)
                manager.background()
                check(!manager.foreground && !session.input.focused)
                manager.resume()
                manager.dismiss(session)
                check(manager.items.isEmpty() && manager.current == null)
            }
        } finally { vault.remove(host) }
        check(vault.read(host) == DesktopProfile.default(host))
        report.putString("profile","encrypted, deduplicated and removed")
    }

    private fun hasDesktopFrame(reader: ImageReader): Boolean {
        val image = reader.acquireLatestImage() ?: return false
        return image.use {
            check(image.width == 1280 && image.height == 800)
            val plane = image.planes.first()
            val pixels = plane.buffer
            val first = pixels.getInt(0)
            (0 until image.height step 4).any { y ->
                (0 until image.width step 4).any { x ->
                    pixels.getInt(y*plane.rowStride + x*plane.pixelStride) != first
                }
            }
        }
    }

    // A replacement Android surface can start with dimensions unrelated to the
    // server bitmap. Demand a fresh frame on each one without opening a new session.
    private fun replaceSurfaces(id: Long, task: FutureTask<Int>) {
        repeat(12) { index ->
            RdpNative.surface(id, null)
            val (w,h) = if (index % 2 == 0) 830 to 1840 else 1540 to 1680
            ImageReader.newInstance(w,h,PixelFormat.RGBX_8888,3).use { replacement ->
                val surface = replacement.surface
                try {
                    val before = RdpNative.metrics(id)!![3]
                    RdpNative.surface(id, surface)
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                    while (!hasDesktopFrame(replacement)) {
                        check(!task.isDone && System.nanoTime() < deadline) { "No frame on surface $index" }
                        Thread.sleep(10)
                    }
                    val metrics = RdpNative.metrics(id)!!
                    check(metrics[0].toInt() == RdpStatus.LIVE.ordinal && metrics[3] > before)
                } finally {
                    RdpNative.surface(id, null)
                    surface.release()
                }
            }
        }
        report.putString("surfaces","12 replacements received 1280x800 frames on one connection")
    }

    private fun verify(trust: String, expected: String, state: RdpStatus, password: ByteArray = byteArrayOf()) {
        val id = create()
        val reader = ImageReader.newInstance(1280,800,PixelFormat.RGBX_8888,3)
        val surface = reader.surface
        val task = FutureTask {
            val user = if (certificateOnly) "" else "test"
            RdpNative.run(id, "127.0.0.1", if (nla) 33986 else 33985, user, "", password, trust, nla, 1280, 800, false, video)
        }
        try {
            if (state == RdpStatus.LIVE) RdpNative.surface(id, surface)
            Thread(task).start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
            var varied = false
            while (!task.isDone && System.nanoTime() < deadline && !varied) {
                Thread.sleep(20)
                varied = hasDesktopFrame(reader)
            }
            val metrics = RdpNative.metrics(id)!!
            report.putString(state.name, metrics.joinToString())
            check(metrics[0].toInt() == state.ordinal && RdpNative.fingerprint(id) == expected)
            if (state == RdpStatus.LIVE) {
                check(metrics[3] > 0 && varied)
                report.putString("pixels", "non-uniform 1280x800 desktop")
                if (exercise) exerciseDesktop(id, reader)
                replaceSurfaces(id, task)
            }
        } finally {
            RdpNative.stop(id)
            surface.release()
            reader.close()
            RdpNative.destroy(id)
            task.get(12, TimeUnit.SECONDS)
            check(RdpNative.metrics(id) == null)
        }
    }

    // Explicit opt-in only on the dedicated Xvfb fixture, with no applications under this point.
    private fun exerciseDesktop(id: Long, reader: ImageReader) {
        val route = RemoteInput { op,a,b,c -> RdpNative.command(id,op,a,b,c) }
        fun drain(ms: Int) {
            val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ms.toLong())
            while (System.nanoTime() < end) {
                reader.acquireLatestImage()?.close()
                Thread.sleep(5)
            }
        }
        for (button in listOf(0x1000,0x2000,0x4000)) {
            route.focus()
            route.move(705 to 725)
            route.key(29,true)
            route.button(705 to 725,button,true)
            drain(300)
            route.blur()
            drain(250)
        }
        val begin = RdpNative.metrics(id)!!
        val start = System.nanoTime()
        drain(5000)
        val seconds = (System.nanoTime()-start) / 1e9
        val end = RdpNative.metrics(id)!!
        check(end[0].toInt() == RdpStatus.LIVE.ordinal)
        report.putString("interval", "${end[3]-begin[3]} frames, ${end[4]-begin[4]} bytes over $seconds s")
    }
}
