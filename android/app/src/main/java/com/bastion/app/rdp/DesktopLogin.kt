package com.bastion.app.rdp

import android.app.Activity
import android.app.KeyguardManager
import android.graphics.Typeface
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.bastion.app.ui.screens.TailscaleHelp
import com.bastion.app.ui.theme.*
import java.nio.CharBuffer

@Composable
private fun Setting(label: String, value: String, modifier: Modifier = Modifier,
                    numeric: Boolean = false, change: (String) -> Unit) {
    OutlinedTextField(value,{ change(it.take(256)) },label={ Text(label,style=BastionType.Label) },
        singleLine=true, textStyle=BastionType.TermSm, modifier=modifier,
        keyboardOptions=KeyboardOptions(keyboardType=if (numeric) KeyboardType.Number else KeyboardType.Ascii))
}

/** Password text never enters Compose saved state, a Bundle, a clipboard or a log. */
private fun EditText.takeSecret(): ByteArray {
    val chars = CharArray(text.length)
    text.getChars(0,chars.size,chars,0)
    text.clear()
    val encoded = Charsets.UTF_8.encode(CharBuffer.wrap(chars))
    return try { ByteArray(encoded.remaining()).also { encoded.get(it) } }
    finally {
        chars.fill('\u0000')
        if (encoded.hasArray()) encoded.array().fill(0)
    }
}

@Suppress("DEPRECATION")
@Composable
internal fun DesktopLogin(session: DesktopSession, activity: Activity) {
    if (session.busy) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    val base = session.profile
    var form by remember(base) { mutableStateOf(base) }
    var port by remember(base) { mutableStateOf(base.port.toString()) }
    var more by remember { mutableStateOf(false) }
    var save by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf<EditText?>(null) }
    var manual by remember(base) { mutableStateOf(false) }
    val next = session.connection(form.copy(address=form.address.trim(),port=port.toIntOrNull() ?: 0,
        user=form.user.trim(),domain=form.domain.trim()))
    val pinned = next.pin.isNotEmpty()
    val saved = next.sealedPassword.isNotEmpty()
    val keyboard = LocalSoftwareKeyboardController.current

    val unlock = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        session.completeUnlock(it.resultCode == Activity.RESULT_OK)
    }
    fun connect(stored: Boolean) {
        keyboard?.hide()
        val secret = if (pinned && !stored) input?.takeSecret() ?: byteArrayOf() else byteArrayOf()
        if (pinned && !stored && secret.isEmpty() && next.nla) {
            session.notice = "Enter the desktop password."
            return
        }
        if (pinned && (stored || (next.nla && save))) {
            val intent = activity.getSystemService(KeyguardManager::class.java)
                .createConfirmDeviceCredentialIntent("Bastion", "Confirm desktop access for " + session.host.label)
            if (intent == null) {
                secret.fill(0)
                session.notice = "Set a device screen lock to use saved passwords."
            } else {
                session.prepareUnlock(next,secret,stored)
                try { unlock.launch(intent) }
                catch (_: android.content.ActivityNotFoundException) { session.completeUnlock(false) }
            }
        } else session.start(next,secret,false,false)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement=Arrangement.spacedBy(9.dp)) {
        Text(when {
            saved && !manual -> "Saved desktop"
            pinned -> "Sign in to desktop"
            else -> "Set up remote desktop"
        },style=BastionType.Heading)
        if (session.notice.isNotBlank()) Text(session.notice,style=BastionType.TermSm,color=BastionColors.Steel300)
        val login = if (saved && !manual)
            listOf(next.domain,next.user).filter(String::isNotBlank).joinToString("\\") else ""
        Text(listOf(login,"${next.route(session.host)}:$port",if (next.nla) "NLA" else "TLS only")
            .filter(String::isNotBlank).joinToString("  ·  "),style=BastionType.TermSm,color=BastionColors.Steel300)
        if (next.followHost && pinned) Text("Certificate from paired agent", style=BastionType.TermSm,
            color=BastionColors.StatusOnline)
        if (saved && !manual) GlassAction("Unlock and connect",{ connect(true) },enabled=next.valid)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            BastionPill(if (more) "Less" else "Options",selected=more,onClick={ more=!more })
            if (saved) BastionPill(if (manual) "Use saved login" else "Use another password",
                onClick={ manual=!manual; save=false })
            if (session.canRestore) BastionPill("Restore saved settings",onClick=session::restoreLogin)
        }
        if (!pinned) Text("Check the computer’s certificate before entering a password. Desktop sharing must already be enabled.",
            style=BastionType.TermSm)
        if (!form.nla) Text("Only for a host configured without NLA. TLS and pinning remain required.",
            style=BastionType.TermSm,color=BastionColors.StatusWarn)
        if (more) {
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Setting("Address",form.address,Modifier.weight(1f)) { form=form.copy(address=it) }
                Setting("Port",port,Modifier.width(86.dp),true) { port=it.filter(Char::isDigit).take(5) }
            }
            session.host.endpoints().distinct().forEach { address ->
                if (address != form.address) BastionPill(address,onClick={ form=form.copy(address=address) })
            }
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                BastionPill("NLA",selected=form.nla,onClick={ form=form.copy(nla=true) })
                BastionPill("TLS only",selected=!form.nla,onClick={ form=form.copy(nla=false) })
            }
            Setting("Domain (optional)",form.domain,Modifier.fillMaxWidth()) { form=form.copy(domain=it) }
            Text("Resolution",style=BastionType.Label)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                Resolution.entries.forEach { mode ->
                    BastionPill(mode.title,selected=form.resolution==mode,onClick={ form=form.copy(resolution=mode) })
                }
            }
            Toggle("Trackpad mode",form.trackpad) { form=form.copy(trackpad=it) }
            Toggle("Compact mouse pointer",form.compactPointer) { form=form.copy(compactPointer=it) }
            Toggle("Video mode · H.264 (experimental)",form.video) { form=form.copy(video=it) }
            if (form.video) Text("Uses Android MediaCodec when supported. If the display freezes, turn this off and reconnect.",
                style=BastionType.TermSm,color=BastionColors.Steel300)
            Toggle("Retry interrupted sessions",form.retry) { form=form.copy(retry=it) }
            if (pinned) Text((if (next.followHost) "Paired host SHA-256" else "Pinned SHA-256") +
                "\n" + next.pin.pretty(),style=BastionType.TermSm)
            if (saved) BastionPill("Forget password",onClick=session::forgetPassword)
            if (base.pin.isNotEmpty()) BastionPill("Forget desktop settings",destructive=true,onClick={ confirm=true })
        }
        if (pinned && (more || !saved || manual)) Setting(if (next.nla) "Username" else "Username (optional)",form.user,Modifier.fillMaxWidth()) {
            form=form.copy(user=it)
        }
        if (saved && !manual) return@Column
        if (pinned) key(next.address, next.port, next.nla) {
            Text(when {
                session.host.os.equals("linux",ignoreCase=true) ->
                    "For GNOME, use the login details in Settings → System → Remote Desktop → Desktop Sharing."
                session.host.os.equals("windows",ignoreCase=true) ->
                    "Use your Windows account password. A Windows Hello PIN only unlocks the computer locally."
                else -> "Use the login configured for Remote Desktop on this computer."
            },style=BastionType.TermSm,color=BastionColors.Steel300)
            val submit by rememberUpdatedState { if (next.valid) connect(false) }
            AndroidView(factory={ context ->
                EditText(context).apply {
                    isSaveEnabled=false
                    importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                    setSingleLine()
                    inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    imeOptions=EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
                        EditorInfo.IME_ACTION_DONE
                    setOnEditorActionListener { _, action, event ->
                        val done = action == EditorInfo.IME_ACTION_DONE ||
                            (event?.keyCode == android.view.KeyEvent.KEYCODE_ENTER && event.action == android.view.KeyEvent.ACTION_DOWN)
                        if (done) submit()
                        done
                    }
                    filters=arrayOf(InputFilter.LengthFilter(512))
                    hint="Workstation password"
                    setHintTextColor(0xffaab3be.toInt())
                    setTextColor(android.graphics.Color.WHITE)
                    typeface=Typeface.MONOSPACE
                    textSize=14f
                    input=this
                }
            },modifier=Modifier.fillMaxWidth().height(50.dp).blackGlass(),
                onRelease={ it.text.clear(); if (input === it) input=null })
            if (next.nla) {
                Toggle(if (saved) "Replace saved password after sign-in" else "Save with device lock",save) { save=it }
                if (save) Text("Encrypted on this phone. Confirm your device lock to use it again.",style=BastionType.TermSm)
                else if (saved) Text("Use once. Your saved password stays unchanged.",style=BastionType.TermSm)
            }
        }
        GlassAction(if (pinned) "Connect" else "Check certificate",{ connect(false) },
            enabled=if (pinned) next.valid else next.validEndpoint)
        if (!next.validEndpoint) Text("Check the address and port.",style=BastionType.TermSm)
        if (!pinned) Text("Pairing identifies the machine. Desktop access requires a separate OS sign-in.",
            color=BastionColors.Steel400,style=BastionType.TermSm)
    }
    if (confirm) ForgetDialog(session) { confirm=false }
}

private fun String.pretty() = chunked(4).chunked(4).joinToString("\n") { it.joinToString(" ") }

@Composable
private fun Toggle(label: String, value: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).toggleable(value, role=androidx.compose.ui.semantics.Role.Checkbox,
        onValueChange=change),verticalAlignment=Alignment.CenterVertically) {
        Checkbox(value,null,Modifier.padding(8.dp))
        Text(label,style=BastionType.Label)
    }
}

@Composable
private fun ForgetDialog(session: DesktopSession, dismiss: () -> Unit) {
    GlassAlertDialog(dismiss, { Text("Forget desktop trust?") },
        { Text("This removes the saved desktop password, fingerprint and preferences. Verify the host independently before trusting a replacement.") },
        { TextButton(onClick={ dismiss(); session.forget() }) { Text("Forget") } },
        { TextButton(onClick=dismiss) { Text("Cancel") } })
}

@Composable
internal fun DesktopMessage(session: DesktopSession) {
    val phase = session.status
    var confirm by remember { mutableStateOf(false) }
    val connecting = phase in setOf(RdpStatus.CONNECTING,RdpStatus.AUTHENTICATING,RdpStatus.RECONNECTING)
    val (title,detail) = when (phase) {
        RdpStatus.CONNECTING -> "Connecting" to "Opening an encrypted connection…"
        RdpStatus.AUTHENTICATING -> "Authenticating" to "Checking workstation access…"
        RdpStatus.RECONNECTING -> "Reconnecting" to "Attempt ${session.retryCount} of 3"
        RdpStatus.CERTIFICATE -> "Verify desktop certificate" to
            "Compare all SHA-256 digits with the host administrator over a trusted channel. Trust only a match."
        RdpStatus.CHANGED -> "Certificate changed" to
            "Connection blocked. Verify the change independently. No password was sent."
        RdpStatus.INVALID_CERT -> "Invalid certificate" to "Check its validity, server purpose and both clocks."
        RdpStatus.UNAVAILABLE -> "Host unavailable" to
            "Check your private network or VPN, address and port. The host must already permit RDP."
        RdpStatus.DENIED -> "Authentication failed" to
            "The host refused or interrupted sign-in. Check your network, username, domain and desktop access."
        RdpStatus.INPUT_FULL -> "Input stopped" to
            "The host fell behind. Check what arrived before reconnecting and sending smaller amounts."
        RdpStatus.CLOSED -> "Disconnected" to "The desktop connection has ended."
        RdpStatus.FAILED -> if (session.error == 0x10005) "Session moved" to
            "Another sign-in took over this desktop. Reconnect when you’re ready."
            else "Connection failed" to "Check desktop sharing, your network and the connection options."
        RdpStatus.INTERRUPTED -> "Connection interrupted" to "Check your VPN or network and connect again."
        else -> "Connection failed" to
            "Check the host’s RDP service, security mode and certificate. Windows Home cannot host incoming RDP."
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text(title,style=BastionType.Heading,color=if (phase==RdpStatus.CHANGED) BastionColors.StatusCritical else Color.White)
        Text("${session.destination.ifEmpty { session.profile.route(session.host) }}:${session.profile.port}",style=BastionType.TermSm,color=BastionColors.Steel300)
        Text(session.notice.ifBlank { detail },style=BastionType.Body)
        if ((phase == RdpStatus.UNAVAILABLE || phase == RdpStatus.INTERRUPTED) &&
            session.destination == session.host.tailscaleIp) TailscaleHelp()
        if (connecting || session.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (phase == RdpStatus.CERTIFICATE || phase == RdpStatus.CHANGED) {
            Text(session.certificate.pretty(),style=BastionType.Term)
            if (phase == RdpStatus.CERTIFICATE) GlassAction("Fingerprints match",session::confirmPin,enabled=!session.busy)
            else Text("Previous fingerprint\n" + session.profile.pin.pretty(),style=BastionType.TermSm)
        } else if (!connecting && session.error !in listOf(0,0x10005) && phase != RdpStatus.CLOSED)
            Text("FreeRDP 0x" + session.error.toString(16),style=BastionType.TermSm,color=BastionColors.Steel400)
        if (connecting) BastionPill("Cancel",onClick=session::disconnect)
        else if (!session.busy) {
            if (session.readFailed) BastionPill("Retry secure storage",onClick=session::load)
            else {
                val label = if (session.profile.sealedPassword.isNotEmpty()) "Return to saved login" else "Connection settings"
                BastionPill(label,onClick=session::settings)
                if (session.canRestore) BastionPill("Restore saved settings",onClick=session::restoreLogin)
            }
            if (phase==RdpStatus.CHANGED || session.notice.isNotBlank())
                BastionPill("Forget desktop settings",destructive=true,onClick={ confirm=true })
        }
    }
    if (confirm) ForgetDialog(session) { confirm=false }
}
