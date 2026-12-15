// One FreeRDP context per connection attempt. Only the worker calls the protocol API,
// except the documented abort signal. JNI handles never contain pointer values.
#include <jni.h>
#include <android/native_window_jni.h>
#include <atomic>
#include <array>
#include <chrono>
#include <deque>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>
#include <openssl/ssl.h>
#include <openssl/pem.h>
#include <openssl/x509v3.h>
#include <freerdp/client.h>
#include <freerdp/client/disp.h>
#include <freerdp/codecs.h>
#include <freerdp/gdi/gdi.h>
#include <freerdp/gdi/gfx.h>
#include <freerdp/error.h>
#include <freerdp/event.h>
#include <freerdp/input.h>
#include <winpr/synch.h>
#include <winpr/wlog.h>

namespace {
enum Status { CONNECTING, AUTHENTICATING, LIVE, CERTIFICATE, CHANGED, INVALID_CERT,
              DENIED, UNAVAILABLE, FAILED, INTERRUPTED, CLOSED, INPUT_FULL };
enum Op { MOVE, BUTTON, SCROLL, KEY, TEXT, RELEASE, RESIZE };
struct Command { int op, a, b, c; };
using Clock = std::chrono::steady_clock;
using Window = std::shared_ptr<ANativeWindow>;
struct Session;
struct Context { rdpClientContext client; Session* owner; };
Session& session(rdpContext* ctx) { return *reinterpret_cast<Context*>(ctx)->owner; }
bool validSize(int w, int h) {
    return w >= 200 && h >= 200 && w <= 4096 && h <= 4096 && w * h <= 3840 * 2160;
}

struct Session {
    std::mutex lock;
    rdpContext* active = nullptr;
    HANDLE wake = CreateEvent(nullptr, TRUE, FALSE, nullptr);
    std::atomic<bool> stop{false};
    std::atomic<int> status{CONNECTING}, width{0}, height{0}, error{0}, frames{0};
    std::atomic<int64_t> bytes{0};
    std::atomic<bool> graphics{false}, dirty{true};
    std::atomic<int> codec{-1};
    pcRdpgfxSurfaceCommand draw = nullptr;
    std::string pin, fingerprint, hostname;
    int port = 0;
    Window window;
    std::deque<Command> commands;
    // One bounded backlog. Overload ends the session with an explicit error, never
    // a silent hole in the middle of a command or a dropped key-up.
    static constexpr size_t MaxPending = 16384;
    bool overflow = false;
    std::array<bool,512> keys{};
    int buttons = 0, x = 0, y = 0;
    std::mutex displayLock;
    DispClientContext* display = nullptr;
    bool caps = false;
    int requestedW = 0, requestedH = 0;
    ~Session() { if (wake) CloseHandle(wake); }

    void close() {
        std::lock_guard<std::mutex> guard(lock);
        stop = true;
        if (active && status != LIVE) freerdp_abort_connect_context(active);
        if (wake) SetEvent(wake);
    }
    void invalidate() {
        if (!dirty.exchange(true)) SetEvent(wake);
    }
    void enqueue(Command cmd) {
        std::lock_guard<std::mutex> guard(lock);
        if (status != LIVE || stop || overflow) return;
        if (!commands.empty() && commands.back().op == cmd.op &&
            (cmd.op == MOVE || cmd.op == RESIZE || cmd.op == RELEASE)) {
            commands.back() = cmd;
            return;
        }
        if (commands.size() == MaxPending) overflow = true;
        else commands.push_back(cmd);
        if (commands.size() == 1 || overflow) SetEvent(wake);
    }
    void text(const jchar* units, size_t length) {
        std::lock_guard<std::mutex> guard(lock);
        if (status != LIVE || stop || overflow || !length) return;
        if (length > MaxPending - commands.size()) overflow = true;
        else for (size_t i = 0; i < length; ++i)
            commands.push_back({TEXT, units[i], 0, 0});
        SetEvent(wake);
    }
    bool release(rdpInput* in) {
        bool ok = true;
        for (int flag : {PTR_FLAGS_BUTTON1, PTR_FLAGS_BUTTON2, PTR_FLAGS_BUTTON3})
            if (buttons & flag) ok &= !!freerdp_input_send_mouse_event(in, flag, x, y);
        buttons = 0;
        // Release the action before its modifiers, like a physical shortcut.
        for (int pass=0; pass<2; ++pass) {
            for (size_t i=1; i<keys.size(); ++i) {
                if (!keys[i]) continue;
                bool modifier = i==29 || i==0x11d || i==42 || i==54 ||
                    i==56 || i==0x138 || i==0x15b || i==0x15c;
                if (modifier != (pass == 1)) continue;
                ok &= !!freerdp_input_send_keyboard_event_ex(in, FALSE, FALSE, i);
                keys[i] = false;
            }
        }
        return ok;
    }
    bool send(rdpInput* in, const Command& cmd) {
        switch (cmd.op) {
            case KEY:
                if (cmd.a <= 0 || cmd.a >= int(keys.size())) return true;
                keys[cmd.a] = cmd.b;
                return freerdp_input_send_keyboard_event_ex(in, cmd.b, cmd.c, cmd.a);
            case TEXT:
                return freerdp_input_send_unicode_keyboard_event(in, 0, cmd.a) &&
                       freerdp_input_send_unicode_keyboard_event(in, KBD_FLAGS_RELEASE, cmd.a);
            case RELEASE: return release(in);
            case RESIZE:
                if (validSize(cmd.a,cmd.b)) { requestedW = cmd.a; requestedH = cmd.b; }
                return true;
            case BUTTON:
            case SCROLL:
            case MOVE: {
                x = cmd.a; y = cmd.b;
                int flags = cmd.op == MOVE ? PTR_FLAGS_MOVE : cmd.c;
                if (cmd.op == BUTTON) {
                    if (flags & PTR_FLAGS_DOWN) buttons |= flags & ~PTR_FLAGS_DOWN;
                    else buttons &= ~flags;
                }
                return freerdp_input_send_mouse_event(in, flags, x, y);
            }
        }
        return false;
    }
    void resize() {
        std::lock_guard<std::mutex> guard(displayLock);
        if (!display || !caps || !requestedW) return;
        DISPLAY_CONTROL_MONITOR_LAYOUT m{};
        m.Flags = DISPLAY_CONTROL_MONITOR_PRIMARY;
        m.Width = requestedW; m.Height = requestedH;
        m.PhysicalWidth = m.Width * 254 / 960;
        m.PhysicalHeight = m.Height * 254 / 960;
        m.DesktopScaleFactor = 100; m.DeviceScaleFactor = 100;
        if (m.Width != unsigned(width) || m.Height != unsigned(height))
            display->SendMonitorLayout(display, 1, &m);
        requestedW = 0;
    }
    void present(rdpContext* ctx) {
        Window target;
        { std::lock_guard<std::mutex> guard(lock); target = window; }
        if (!target) return;
        const int expectedW = width.load(), expectedH = height.load();
        if (!validSize(expectedW, expectedH)) return;
        auto* w = target.get();
        if (ANativeWindow_getWidth(w) != expectedW || ANativeWindow_getHeight(w) != expectedH ||
            ANativeWindow_getFormat(w) != WINDOW_FORMAT_RGBX_8888) {
            if (ANativeWindow_setBuffersGeometry(w, expectedW, expectedH, WINDOW_FORMAT_RGBX_8888)) {
                dirty = true;
                return;
            }
        }
        ANativeWindow_Buffer b{};
        if (ANativeWindow_lock(w, &b, nullptr)) { dirty = true; return; }
        // The RDPGFX thread can replace the primary bitmap during a Windows
        // ResetGraphics. Take the same lock as gdi_resize_ex for the entire read.
        // Never wait on Android's buffer queue while holding the update lock.
        bool copied = false;
        rdp_update_lock(ctx->update);
        const auto* gdi = ctx->gdi;
        if (gdi && gdi->primary && gdi->primary_buffer && b.bits &&
            b.width == expectedW && b.height == expectedH && b.stride >= b.width &&
            b.format == WINDOW_FORMAT_RGBX_8888 && gdi->width == b.width &&
            gdi->height == b.height && gdi->stride >= b.width * 4u) {
            const size_t rowBytes = static_cast<size_t>(b.width) * 4;
            if (b.stride == b.width && gdi->stride == rowBytes)
                memcpy(b.bits, gdi->primary_buffer, rowBytes * b.height);
            else
                for (size_t row=0; row<static_cast<size_t>(b.height); ++row)
                    memcpy(static_cast<BYTE*>(b.bits) + row*b.stride*4,
                           gdi->primary_buffer + row*gdi->stride, rowBytes);
            copied = true;
        }
        rdp_update_unlock(ctx->update);
        if (!copied && b.bits && b.format == WINDOW_FORMAT_RGBX_8888 &&
            b.width > 0 && b.height > 0 && b.stride >= b.width)
            memset(b.bits, 0, static_cast<size_t>(b.stride)*b.height*4);
        const int posted = ANativeWindow_unlockAndPost(w);
        if (copied && posted == 0) ++frames;
        else dirty = true;
    }
    void loop(rdpContext* ctx, int fps) {
        auto next = Clock::now();
        auto lastVisible = next;
        bool suppressed = false;
        std::deque<Command> batch;
        while (!freerdp_shall_disconnect_context(ctx)) {
            // Reset before inspecting shared state. A paint or input arriving
            // after this point will wake the wait even on an otherwise idle link.
            ResetEvent(wake);
            if (stop) break;
            {
                std::lock_guard<std::mutex> guard(lock);
                if (overflow) { status = INPUT_FULL; break; }
                batch.swap(commands);
            }
            for (const auto& cmd : batch) {
                if (stop || !send(ctx->input,cmd)) return;
            }
            batch.clear();
            if (!freerdp_check_event_handles(ctx)) break;
            resize();
            bool visible;
            { std::lock_guard<std::mutex> guard(lock); visible = !!window; }
            if (visible) lastVisible = Clock::now();
            const bool hidden = !visible && Clock::now()-lastVisible > std::chrono::milliseconds(450);
            if (hidden != suppressed && ctx->gdi && ctx->update->SuppressOutput &&
                freerdp_settings_get_bool(ctx->settings,FreeRDP_SuppressOutput)) {
                // A short grace period avoids a network round trip on surface recreation.
                (void)gdi_send_suppress_output(ctx->gdi,hidden);
                suppressed = hidden;
                if (visible) dirty = true;
            }
            if (visible && Clock::now() >= next && dirty.exchange(false)) {
                next = Clock::now() + std::chrono::microseconds(1000000/fps);
                present(ctx); // Include the copy in this frame's budget.
            }
            UINT64 rx=0, tx=0, rp=0, tp=0;
            if (freerdp_get_stats(ctx->rdp,&rx,&tx,&rp,&tp)) bytes = rx+tx;
            HANDLE events[64]{wake};
            DWORD n = freerdp_get_event_handles(ctx, events+1, 63);
            if (!n || n>63) break;
            auto delay = std::chrono::ceil<std::chrono::milliseconds>(next-Clock::now()).count();
            DWORD timeout = visible && dirty ? (delay > 0 ? DWORD(delay) : 0) : 250;
            if (WaitForMultipleObjects(n+1,events,FALSE,timeout) == WAIT_FAILED) break;
        }
    }
};

std::mutex registry;
std::unordered_map<jlong,std::shared_ptr<Session>> sessions;
jlong sequence = 0;
std::shared_ptr<Session> lookup(jlong id) {
    std::lock_guard<std::mutex> guard(registry);
    auto it = sessions.find(id);
    return it == sessions.end() ? nullptr : it->second;
}

// Exact leaf pinning, including CA-issued certificates. Return failure before CredSSP
// or the TLS logon packet unless the out-of-band comparison succeeded previously.
int verify(freerdp* client, const BYTE* data, size_t len, const char* name, UINT16 port, DWORD) {
    auto& s = session(client->context);
    s.status = INVALID_CERT;
    if (!name || strcasecmp(name,s.hostname.c_str()) || port != s.port || !data || len>1024*1024) return 0;
    BIO* bio = BIO_new_mem_buf(data, int(len));
    if (!bio) return 0;
    X509* cert = PEM_read_bio_X509(bio,nullptr,nullptr,nullptr);
    BIO_free(bio);
    if (!cert) return 0;
    unsigned char digest[EVP_MAX_MD_SIZE]{};
    unsigned int size = 0;
    bool valid = X509_cmp_current_time(X509_get0_notBefore(cert)) < 0 &&
                 X509_cmp_current_time(X509_get0_notAfter(cert)) > 0 &&
                 X509_check_purpose(cert, X509_PURPOSE_SSL_SERVER, 0) == 1 &&
                 X509_digest(cert,EVP_sha256(),digest,&size) == 1 && size == 32;
    X509_free(cert);
    if (!valid) return 0;
    std::string hex;
    for (unsigned int i=0; i<size; ++i) {
        constexpr char digits[] = "0123456789ABCDEF";
        hex += digits[digest[i]>>4]; hex += digits[digest[i]&15];
    }
    { std::lock_guard<std::mutex> guard(s.lock); s.fingerprint = hex; }
    if (s.pin != hex) { s.status = s.pin.empty() ? CERTIFICATE : CHANGED; return 0; }
    s.status = AUTHENTICATING;
    return 1;
}

BOOL desktopSize(rdpContext* ctx) {
    int w = freerdp_settings_get_uint32(ctx->settings, FreeRDP_DesktopWidth);
    int h = freerdp_settings_get_uint32(ctx->settings, FreeRDP_DesktopHeight);
    if (!validSize(w,h) || (ctx->gdi && !gdi_resize(ctx->gdi,w,h))) return FALSE;
    auto& s = session(ctx);
    s.width = w; s.height = h; s.invalidate();
    return TRUE;
}
BOOL postConnect(freerdp* client) {
    auto* ctx = client->context;
    if (session(ctx).status != AUTHENTICATING || !desktopSize(ctx) ||
        !gdi_init(client, PIXEL_FORMAT_RGBX32)) return FALSE;
    ctx->update->DesktopResize = desktopSize;
    ctx->update->BeginPaint = [](rdpContext* c) -> BOOL {
        if (!c->gdi || !c->gdi->primary) return FALSE;
        c->gdi->primary->hdc->hwnd->invalid->null = TRUE;
        c->gdi->primary->hdc->hwnd->ninvalid = 0;
        return TRUE;
    };
    ctx->update->EndPaint = [](rdpContext* c) -> BOOL {
        if (!c->gdi || !c->gdi->primary) return FALSE;
        if (!c->gdi->primary->hdc->hwnd->invalid->null) session(c).invalidate();
        return TRUE;
    };
    return TRUE;
}
void channelUp(void* opaque, const ChannelConnectedEventArgs* e) {
    auto* ctx = static_cast<rdpContext*>(opaque);
    auto& s = session(ctx);
    if (!strcmp(e->name, DISP_DVC_CHANNEL_NAME)) {
        std::lock_guard<std::mutex> guard(s.displayLock);
        s.display = static_cast<DispClientContext*>(e->pInterface);
        s.display->custom = &s;
        s.display->DisplayControlCaps = [](DispClientContext* d,UINT32,UINT32,UINT32) -> UINT {
            auto* owner = static_cast<Session*>(d->custom);
            std::lock_guard<std::mutex> guard(owner->displayLock);
            owner->caps = true;
            SetEvent(owner->wake);
            return 0;
        };
    } else if (!strcmp(e->name,RDPGFX_DVC_CHANNEL_NAME)) {
        auto* gfx = static_cast<RdpgfxClientContext*>(e->pInterface);
        s.graphics = gdi_graphics_pipeline_init(ctx->gdi,gfx);
        if (s.graphics && gfx->SurfaceCommand) {
            s.draw = gfx->SurfaceCommand;
            gfx->SurfaceCommand = [](RdpgfxClientContext* context, const RDPGFX_SURFACE_COMMAND* cmd) -> UINT {
                auto& owner = session(static_cast<rdpGdi*>(context->custom)->context);
                owner.codec = cmd->codecId;
                return owner.draw(context,cmd);
            };
        }
    }
}
void channelDown(void* opaque, const ChannelDisconnectedEventArgs* e) {
    auto* ctx = static_cast<rdpContext*>(opaque);
    auto& s = session(ctx);
    if (!strcmp(e->name, DISP_DVC_CHANNEL_NAME)) {
        std::lock_guard<std::mutex> guard(s.displayLock);
        s.display = nullptr; s.caps = false;
    } else if (!strcmp(e->name,RDPGFX_DVC_CHANNEL_NAME) && s.graphics.exchange(false)) {
        gdi_graphics_pipeline_uninit(ctx->gdi,static_cast<RdpgfxClientContext*>(e->pInterface));
    }
}

// No interactive FreeRDP CLI prompts, redirects, fallback protocols or automatic retries.
bool configure(rdpContext* ctx, Session& s, const char* user, const char* domain, const char* pw,
               bool nla, int w, int h, bool metered, bool video) {
    auto* client = ctx->instance;
    reinterpret_cast<Context*>(ctx)->owner = &s;
    client->PostConnect = postConnect;
    client->PostDisconnect = [](freerdp* c){ if (c->context->gdi) gdi_free(c); };
    client->LoadChannels = [](freerdp* c) -> BOOL {
        // FreeRDP 3.34.2's add-in loader implicitly requests rdpdr and rdpsnd
        // when autodetect is already set. Register only our display channels,
        // then advertise the independent MCS message channel during negotiation.
        auto* settings = c->context->settings;
        return freerdp_settings_set_bool(settings,FreeRDP_NetworkAutoDetect,FALSE) &&
               freerdp_client_load_channels(c) &&
               !freerdp_settings_get_bool(settings,FreeRDP_DeviceRedirection) &&
               !freerdp_settings_get_bool(settings,FreeRDP_AudioPlayback) &&
               freerdp_settings_set_bool(settings,FreeRDP_NetworkAutoDetect,TRUE);
    };
    client->PreConnect = [](freerdp* c) -> BOOL {
        auto* pub = c->context->pubSub;
        return PubSub_SubscribeChannelConnected(pub,channelUp) >= 0 &&
               PubSub_SubscribeChannelDisconnected(pub,channelDown) >= 0;
    };
    client->Redirect = [](freerdp*) -> BOOL { return FALSE; };
    client->VerifyX509Certificate = verify;
    client->VerifyCertificateEx = nullptr;
    client->VerifyChangedCertificateEx = nullptr;
    client->AuthenticateEx = nullptr;
    client->LogonErrorInfo = nullptr;
    client->GetAccessToken = nullptr;
    client->RetryDialog = [](freerdp*,const char*,size_t,void*) -> SSIZE_T { return -1; };
    auto* cfg = ctx->settings;
    for (auto k : {FreeRDP_RdpSecurity, FreeRDP_ExtSecurity, FreeRDP_RdstlsSecurity,
            FreeRDP_AadSecurity, FreeRDP_IgnoreCertificate, FreeRDP_AutoReconnectionEnabled,
            FreeRDP_RedirectClipboard, FreeRDP_RedirectPrinters, FreeRDP_RedirectDrives,
            FreeRDP_RedirectSmartCards, FreeRDP_DeviceRedirection, FreeRDP_AudioCapture,
            FreeRDP_AudioPlayback, FreeRDP_NetworkAutoDetect, FreeRDP_SupportHeartbeatPdu,
            FreeRDP_SupportMultitransport, FreeRDP_BitmapCachePersistEnabled,
            FreeRDP_GfxAVC444, FreeRDP_GfxAVC444v2, FreeRDP_MstscCookieMode})
        if (!freerdp_settings_set_bool(cfg,k,FALSE)) return false;
    for (auto k : {FreeRDP_ExternalCertificateManagement, FreeRDP_NegotiateSecurityLayer,
            FreeRDP_SupportDisplayControl, FreeRDP_DynamicResolutionUpdate,
            FreeRDP_SupportGraphicsPipeline, FreeRDP_GfxSmallCache, FreeRDP_FastPathOutput,
            FreeRDP_FastPathInput, FreeRDP_SoftwareGdi, FreeRDP_CompressionEnabled,
            FreeRDP_TcpKeepAlive, FreeRDP_AllowFontSmoothing})
        if (!freerdp_settings_set_bool(cfg,k,TRUE)) return false;
    // FreeRDP probes MediaCodec on the worker. Hosts can still select a non-AVC codec.
    const bool avc = video && freerdp_codec_supported(ctx, FREERDP_CODEC_AVC420, FALSE);
    return validSize(w,h) &&
        // X.224 negotiation precedes TLS. Never put a username in its cookie.
        freerdp_settings_set_uint32(cfg,FreeRDP_CookieMaxLength,0) &&
        freerdp_settings_set_bool(cfg,FreeRDP_GfxH264,avc) &&
        freerdp_settings_set_string(cfg,FreeRDP_ServerHostname,s.hostname.c_str()) &&
        freerdp_settings_set_uint32(cfg,FreeRDP_ServerPort,s.port) &&
        freerdp_settings_set_string(cfg,FreeRDP_Username,user) &&
        freerdp_settings_set_string(cfg,FreeRDP_Domain,domain) &&
        freerdp_settings_set_string(cfg,FreeRDP_Password,pw) &&
        freerdp_settings_set_bool(cfg,FreeRDP_NlaSecurity,nla) &&
        freerdp_settings_set_bool(cfg,FreeRDP_TlsSecurity,!nla) &&
        freerdp_settings_set_uint16(cfg,FreeRDP_TLSMinVersion,TLS1_2_VERSION) &&
        freerdp_settings_set_uint32(cfg,FreeRDP_DesktopWidth,w) &&
        freerdp_settings_set_uint32(cfg,FreeRDP_DesktopHeight,h) &&
        freerdp_settings_set_uint32(cfg,FreeRDP_ColorDepth,32) &&
        freerdp_settings_set_bool(cfg,FreeRDP_DisableWallpaper,metered) &&
        freerdp_settings_set_uint32(cfg,FreeRDP_ConnectionType,CONNECTION_TYPE_AUTODETECT) &&
        freerdp_settings_set_uint32(cfg,FreeRDP_TcpConnectTimeout,10000) &&
        freerdp_settings_set_uint32(cfg,FreeRDP_TcpKeepAliveDelay,20) &&
        freerdp_settings_set_uint32(cfg,FreeRDP_TcpKeepAliveRetries,3) &&
        freerdp_settings_set_uint32(cfg,FreeRDP_TcpKeepAliveInterval,5) &&
        freerdp_settings_set_uint32(cfg,FreeRDP_TcpAckTimeout,15000);
}
int classify(UINT32 code, bool wasLive) {
    if (code == FREERDP_ERROR_AUTHENTICATION_FAILED || code == FREERDP_ERROR_CONNECT_NTLM_BLOCKED ||
        code == FREERDP_ERROR_INSUFFICIENT_PRIVILEGES ||
        (code >= FREERDP_ERROR_CONNECT_PASSWORD_EXPIRED &&
         code <= FREERDP_ERROR_CONNECT_NO_OR_MISSING_CREDENTIALS)) return DENIED;
    if (code == FREERDP_ERROR_DNS_ERROR || code == FREERDP_ERROR_DNS_NAME_NOT_FOUND ||
        code == FREERDP_ERROR_CONNECT_FAILED) return UNAVAILABLE;
    if (code == FREERDP_ERROR_CONNECT_TRANSPORT_FAILED) return wasLive ? INTERRUPTED : UNAVAILABLE;
    if (wasLive && !code) return CLOSED;
    return FAILED;
}
std::string stringOf(JNIEnv* env, jstring v) {
    const char* p = env->GetStringUTFChars(v,nullptr);
    std::string text(p ? p : "");
    if (p) env->ReleaseStringUTFChars(v,p);
    return text;
}
} // namespace

#define BRIDGE extern "C" JNIEXPORT
#define METHOD(name) JNICALL Java_com_bastion_app_rdp_RdpNative_##name
BRIDGE jlong METHOD(create)(JNIEnv* env,jobject,jstring home) {
    static std::once_flag initialized;
    std::call_once(initialized,[&]{
        // WinPR's JNI_OnLoad is hidden with the rest of the static archive.
        // Register its VM before the first WinPR string conversion.
        JavaVM* vm = nullptr;
        env->GetJavaVM(&vm);
        JNI_OnLoad(vm, nullptr);
        setenv("HOME",stringOf(env,home).c_str(),0);
        WLog_SetLogLevel(WLog_GetRoot(), WLOG_OFF);
    });
    auto s = std::make_shared<Session>();
    if (!s->wake) return 0;
    std::lock_guard<std::mutex> guard(registry);
    sessions[++sequence] = s;
    return sequence;
}
BRIDGE jint METHOD(run)(JNIEnv* env,jobject,jlong id,jstring host,jint port,jstring user,
        jstring domain,jbyteArray password,jstring pin,jboolean nla,jint w,jint h,jboolean metered,jboolean video) {
    auto s = lookup(id);
    if (!s || s->stop) return CLOSED;
    s->hostname = stringOf(env,host);
    s->pin = stringOf(env,pin); s->port = port;
    RDP_CLIENT_ENTRY_POINTS entry{};
    entry.Size = sizeof(entry);
    entry.Version = RDP_CLIENT_INTERFACE_VERSION;
    entry.ContextSize = sizeof(Context);
    auto* ctx = freerdp_client_context_new(&entry);
    if (!ctx) return FAILED;
    jsize n = env->GetArrayLength(password);
    std::vector<char> pw(n+1,0);
    env->GetByteArrayRegion(password,0,n,reinterpret_cast<jbyte*>(pw.data()));
    bool ok = configure(ctx,*s,stringOf(env,user).c_str(),stringOf(env,domain).c_str(),
                        pw.data(),nla,w,h,metered,video);
    OPENSSL_cleanse(pw.data(),pw.size());
    { std::lock_guard<std::mutex> guard(s->lock); s->active = ctx; }
    bool live = ok && !s->stop && freerdp_connect(ctx->instance);
    if (live) {
        s->status = LIVE;
        s->loop(ctx,metered ? 30 : 60);
        s->release(ctx->input);
    }
    s->error = freerdp_get_last_error(ctx);
    int result = s->status.load();
    if (result < CERTIFICATE) {
        // A silent close during authentication is ambiguous. Never resubmit on that basis.
        bool authenticating = result == AUTHENTICATING;
        result = classify(s->error,live);
        if (authenticating && result == UNAVAILABLE) result = DENIED;
    }
    if (s->stop) result = CLOSED;
    { std::lock_guard<std::mutex> guard(s->lock); s->active = nullptr; s->status = result; }
    freerdp_disconnect(ctx->instance);
    freerdp_client_context_free(ctx);
    return result;
}
BRIDGE void METHOD(command)(JNIEnv*,jobject,jlong id,jint op,jint a,jint b,jint c) {
    if (auto s = lookup(id)) s->enqueue({op,a,b,c});
}
BRIDGE void METHOD(text)(JNIEnv* env,jobject,jlong id,jstring text) {
    if (auto s = lookup(id)) {
        const jchar* units = env->GetStringChars(text,nullptr);
        if (units) {
            s->text(units,env->GetStringLength(text));
            env->ReleaseStringChars(text,units);
        }
    }
}
BRIDGE void METHOD(surface)(JNIEnv* env,jobject,jlong id,jobject surface) {
    if (auto s = lookup(id)) {
        Window target(surface ? ANativeWindow_fromSurface(env,surface) : nullptr,
                      [](ANativeWindow* w){ if(w) ANativeWindow_release(w); });
        std::lock_guard<std::mutex> guard(s->lock);
        s->window.swap(target);
        s->dirty = true;
        SetEvent(s->wake);
    }
}
BRIDGE jstring METHOD(fingerprint)(JNIEnv* env,jobject,jlong id) {
    if (auto s = lookup(id)) {
        std::lock_guard<std::mutex> guard(s->lock);
        return env->NewStringUTF(s->fingerprint.c_str());
    }
    return env->NewStringUTF("");
}
BRIDGE jlongArray METHOD(metrics)(JNIEnv* env,jobject,jlong id) {
    auto s = lookup(id);
    if (!s) return nullptr;
    jlong data[] = {s->status,s->width,s->height,s->frames,s->bytes,s->graphics,s->error,s->codec};
    auto out = env->NewLongArray(8);
    if (out) env->SetLongArrayRegion(out,0,8,data);
    return out;
}
BRIDGE void METHOD(stop)(JNIEnv*,jobject,jlong id) {
    if (auto s = lookup(id)) s->close();
}
BRIDGE void METHOD(destroy)(JNIEnv*,jobject,jlong id) {
    if (auto s = lookup(id)) s->close();
    std::lock_guard<std::mutex> guard(registry);
    sessions.erase(id);
}
