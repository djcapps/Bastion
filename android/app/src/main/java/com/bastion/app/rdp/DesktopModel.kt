package com.bastion.app.rdp

import com.bastion.app.data.SavedHost
import org.json.JSONObject
import kotlin.math.*

internal enum class Resolution(val title: String, val w: Int, val h: Int) {
    FIT("Fit window", 0, 0), HD("720p",1280,720), FULL("1080p",1920,1080),
    QHD("1440p",2560,1440), UHD("4K",3840,2160);

    fun dimensions(width: Int, height: Int, metered: Boolean): Pair<Int, Int> {
        if (this != FIT) return w to h
        if (width < 1 || height < 1) return 1280 to 720
        val scale = max(1f, 960f / max(width, height))
            .coerceAtMost((if (metered) 1920f else 3840f) / max(width,height))
            .coerceAtMost(sqrt((if (metered) 2073600f else 8294400f) / width / height))
        fun dimension(value: Int) = ((value * scale).toInt() and -2).coerceIn(320,3840)
        return dimension(width) to dimension(height)
    }
}

internal data class DesktopProfile(
    val address: String, val port: Int = 3389, val user: String = "", val domain: String = "",
    val nla: Boolean = true, val resolution: Resolution = Resolution.FIT, val retry: Boolean = true,
    val pin: String = "", val sealedPassword: String = "",
    val video: Boolean = false, val compactPointer: Boolean = true,
    val trackpad: Boolean = false, val followHost: Boolean = false,
    val lastRoute: String = ""
) {
    val validEndpoint get() = address.length in 1..253 && address.all { it.isLetterOrDigit() || it in ".:-_%" } &&
        port in 1..65535 && user.length <= 256 && domain.length <= 256 &&
        listOf(user, domain).none { it.any(Char::isISOControl) }
    val valid get() = validEndpoint && (!nla || account.isNotBlank())

    // FreeRDP accepts domain and account separately. Preserve a UPN and a
    // saved login's exact spelling in the encrypted profile and its associated data.
    val account get() = if (domain.isEmpty()) user.substringAfter('\\') else user
    val realm get() = domain.ifEmpty { user.substringBefore('\\', "") }

    fun bind(previous: DesktopProfile): DesktopProfile {
        val sameHost = address.equals(previous.address, true) && port == previous.port
        val sameLogin = sameHost && nla == previous.nla && user == previous.user && domain == previous.domain
        return copy(pin = if (sameHost) previous.pin else "",
            sealedPassword = if (sameLogin) previous.sealedPassword else "",
            lastRoute = if (sameHost) previous.lastRoute else "",
            followHost = sameHost && previous.followHost)
    }

    // A paired agent can introduce its own listener. Never use a new report to
    // replace a user's pin, or to authorize a custom address or a different port.
    fun forConnection(previous: DesktopProfile, host: SavedHost, savedPin: String,
                      manualCheck: Boolean = false): DesktopProfile {
        val bound = bind(previous)
        if (bound.pin.isNotEmpty()) return bound
        // A deliberately forgotten mismatch must not immediately import the same stale report.
        if (manualCheck) return bound.copy(sealedPassword="", followHost=false, lastRoute="")
        val reported = host.rdpFingerprint
        if (previous.pin.isNotEmpty() || savedPin.isNotEmpty() ||
            reported == null || !reported.matches(Regex("[A-F0-9]{64}")) ||
            port != host.rdpPort || address !in host.endpoints()) return bound.copy(followHost=false)
        return bound.copy(pin=reported, followHost=address == previous.address)
    }

    // The durable credential stays bound to the original profile. Only an
    // authenticated snapshot for the identical listener can update its route.
    fun routes(host: SavedHost): List<String> {
        val known = host.endpoints()
        if (followHost && pin.isNotEmpty() && pin == host.rdpFingerprint && port == host.rdpPort) {
            return (listOfNotNull(lastRoute.takeIf { it in known }) + known + address).distinct()
        }
        return listOf(address)
    }

    fun route(host: SavedHost) = routes(host).first()

    // Only a successful sign-in can replace the durable login. TLS-only mode
    // may reach a server's login screen without authenticating the user.
    fun afterLogin(replacement: String, previous: DesktopProfile): DesktopProfile {
        if (nla && replacement.isNotEmpty()) return copy(sealedPassword=replacement)
        // Using a different account once cannot erase the saved account.
        if (previous.sealedPassword.isNotEmpty() && sealedPassword.isEmpty()) return previous
        return if (nla) this else copy(sealedPassword="")
    }

    fun associatedData(id: String) = listOf(id,address.lowercase(),port,user,domain,nla,pin)
        .joinToString("\u0000").toByteArray()

    fun encode(identity: String) = JSONObject().apply {
        put("machine", identity); put("address",address); put("port",port)
        put("user", user); put("domain", domain); put("nla",nla)
        put("resolution",resolution.name); put("retry",retry)
        put("pin",pin); put("ciphertext", sealedPassword)
        put("video",video); put("compactPointer",compactPointer)
        put("trackpad",trackpad); put("followHost",followHost); put("lastRoute",lastRoute)
    }.toString()

    companion object {
        fun default(host: SavedHost) = DesktopProfile(host.endpoints().firstOrNull() ?: host.name, host.rdpPort ?: 3389)
        fun decode(identity: String, json: String): DesktopProfile {
            val o = JSONObject(json)
            require(o.getString("machine") == identity)
            return DesktopProfile(o.getString("address"),o.getInt("port"),o.getString("user"),
                o.getString("domain"),o.getBoolean("nla"),Resolution.valueOf(o.getString("resolution")),
                o.getBoolean("retry"),o.getString("pin"),o.getString("ciphertext"),
                o.optBoolean("video",false),o.optBoolean("compactPointer",true),
                o.optBoolean("trackpad"),o.optBoolean("followHost"),o.optString("lastRoute"))
        }
    }
}

internal enum class DesktopMode { FLOAT, MAX, FULL, MINI }
internal data class Bounds(val x: Float, val y: Float, val w: Float, val h: Float) {
    fun constrain(width: Float, height: Float): Bounds {
        val winW = w.coerceIn(min(width, 286f), width)
        val winH = h.coerceIn(min(height, 190f), height)
        return Bounds(x.coerceIn(0f,width-winW),y.coerceIn(0f,height-winH),winW,winH)
    }
    fun drag(dx: Float, dy: Float, edge: String, width: Float, height: Float): Bounds {
        if (edge.isEmpty()) return copy(x=x+dx,y=y+dy).constrain(width,height)
        val left = if ('l' in edge) (x+dx).coerceIn(0f,max(0f,x+w-286f)) else x
        val top = if ('t' in edge) (y+dy).coerceIn(0f,max(0f,y+h-190f)) else y
        val right = if ('r' in edge) (x+w+dx).coerceIn(min(width,x+286f),width) else x+w
        val bottom = if ('b' in edge) (y+h+dy).coerceIn(min(height,y+190f),height) else y+h
        return Bounds(left,top,right-left,bottom-top).constrain(width,height)
    }
}

internal data class DesktopWindow(val normal: Bounds? = null, val mode: DesktopMode = DesktopMode.FLOAT,
                                  val previous: DesktopMode = DesktopMode.FLOAT) {
    fun minimize() = if (mode == DesktopMode.MINI) this else copy(mode=DesktopMode.MINI,previous=mode)
    fun restore() = copy(mode=if (mode==DesktopMode.MINI) previous else DesktopMode.FLOAT)
    fun visible(width: Float, height: Float, panel: Boolean = false): Bounds {
        if (mode != DesktopMode.FLOAT) return Bounds(0f,0f,width,height)
        val w = (width * .78f).coerceIn(336f,840f).coerceAtMost(width-12f)
        val h = if (panel) min(height*.78f,510f) else min(height*.68f, max(346f,w*.66f))
        return (normal ?: Bounds((width-w)/2,(height-h)*.33f,w,h)).constrain(width,height)
    }
}

internal data class Viewport(val width: Int, val height: Int, val remoteW: Int, val remoteH: Int,
                             val zoom: Float = 1f, val panX: Float = 0f, val panY: Float = 0f) {
    val scale = min(width.toFloat()/remoteW,height.toFloat()/remoteH) * zoom
    private val extraX = (width-remoteW*scale)/2
    private val extraY = (height-remoteH*scale)/2
    val left = extraX + panX.coerceIn(min(extraX,0f),max(-extraX,0f))
    val top = extraY + panY.coerceIn(min(extraY,0f),max(-extraY,0f))
    fun point(x: Float, y: Float): Pair<Int,Int>? {
        if (scale <= 0 || x < 0 || y < 0 || x >= width || y >= height) return null
        val rx = (x-left)/scale
        val ry = (y-top)/scale
        if (rx < 0 || ry < 0 || rx >= remoteW || ry >= remoteH) return null
        return rx.toInt() to ry.toInt()
    }
    fun transform(x: Float, y: Float, factor: Float, dx: Float, dy: Float): Viewport {
        val z = (zoom*factor).coerceIn(1f,5f)
        val ratio = z/zoom
        val result = copy(zoom=z,panX=(left-extraX)*ratio+(x-width/2f)*(1-ratio)+dx,
            panY=(top-extraY)*ratio+(y-height/2f)*(1-ratio)+dy)
        return result.copy(panX=result.left-result.extraX, panY=result.top-result.extraY)
    }
}

internal fun retryDelay(status: RdpStatus, enabled: Boolean, attempts: Int, wasLive: Boolean): Long? =
    if (enabled && wasLive && attempts in 0..2 && status in listOf(RdpStatus.INTERRUPTED, RdpStatus.UNAVAILABLE))
        1000L shl attempts else null
