#!/usr/bin/env bash
# Linux (including WSL), CMake 3.28, Ninja, Git, Perl, make and Android NDK r27c.
set -euo pipefail
export LC_ALL=C
: "${ANDROID_NDK_ROOT:?Set ANDROID_NDK_ROOT to the Linux NDK r27c}"
grep -q '27.2.12479018' "$ANDROID_NDK_ROOT/source.properties"
main=$(cd "$(dirname "$0")/../android/app/src/main" && pwd)
build=${BASTION_RDP_BUILD:-$HOME/.cache/bastion-rdp/3.34.2-3.5.10-r27c}
mkdir -p "$build"
cd "$build"
fetch() {
    if [[ ! -d $1 ]]; then
        git clone --depth 1 --branch "$2" "https://github.com/$3.git" "$1"
    fi
    [[ $(git -C "$1" rev-parse HEAD) == "$4" ]] && git -C "$1" diff --quiet HEAD -- ||
        { echo "Unexpected source in $1" >&2; exit 1; }
}
fetch FreeRDP 3.34.2 FreeRDP/FreeRDP f7bb5b712d625c4213db35ec2b3d2688cf971ff7
fetch openssl openssl-3.5.10 openssl/openssl 938b2b47eb2a7c2d12fd0f23aa14b560249883ca
# FreeRDP 3.34.2 retries a transport failure inside freerdp_connect even with
# AutoReconnectionEnabled off. A rejected NLA login can look like that failure.
# Patch only a generated tree. Any upstream change must be reviewed explicitly.
mkdir -p client-src
git -C FreeRDP archive HEAD | tar -x -C client-src
core=client-src/libfreerdp/core/freerdp.c
[[ $(grep -Fc 'status = freerdp_reconnect(instance);' "$core") == 1 ]]
sed -i '/if (freerdp_get_last_error(instance->context) == FREERDP_ERROR_CONNECT_TRANSPORT_FAILED)/,+3c\
        /* Modified by Bastion: only the application may start a new connection. */\
        goto freerdp_connect_finally;' "$core"
grep -q 'Modified by Bastion' "$core"
if grep -qF 'freerdp_reconnect(instance)' "$core"; then exit 1; fi
bin=$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin
jobs=${JOBS:-12}
for abi in x86_64 arm64-v8a; do
    mkdir -p "$abi/ssl" "$main/jniLibs/$abi"
    if [[ ! -e $abi/ssl/libcrypto.a || ! -e $abi/ssl/libssl.a ]]; then
        (
            cd "$abi/ssl"
            export PATH="$bin:$PATH"
            ../../openssl/Configure android-${abi%-v8a} -D__ANDROID_API__=28 no-shared no-tests \
                no-apps no-module no-engine no-docs -fPIC --prefix="$PWD/install"
            make -j"$jobs" build_libs
        )
    fi
    ssl=$PWD/$abi/ssl
    mkdir -p "$ssl/headers"
    cp -r openssl/include/openssl "$ssl/headers/"
    cp -r "$ssl/include/openssl" "$ssl/headers/"
    channels=()
    for channel in FreeRDP/channels/*/ChannelOptions.cmake; do
        name=$(basename "$(dirname "$channel")")
        case "$name" in
            drdynvc|disp|rdpgfx) channels+=("-DCHANNEL_${name^^}=ON" "-DCHANNEL_${name^^}_CLIENT=ON");;
            *) channels+=("-DCHANNEL_${name^^}=OFF");;
        esac
    done
    cmake -G Ninja -S client-src -B "$abi/rdp-client" \
        -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_ROOT/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-28 -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
        -DCMAKE_BUILD_TYPE=MinSizeRel -DCMAKE_POSITION_INDEPENDENT_CODE=ON -DBUILD_SHARED_LIBS=OFF \
        -DWITH_CLIENT=OFF -DWITH_CLIENT_COMMON=ON -DWITH_SERVER=OFF -DWITH_SERVER_INTERFACE=OFF \
        -DWITH_SAMPLE=OFF -DWITH_SHADOW=OFF -DWITH_CHANNELS=ON -DWITH_CLIENT_CHANNELS=ON \
        -DWITH_FFMPEG=OFF -DWITH_MEDIACODEC=ON -DWITH_SWSCALE=OFF -DWITH_CUPS=OFF -DWITH_KRB5=OFF -DWITH_OPENSSL=ON \
        -DWITH_MANPAGES=OFF -DWITH_SMARTCARD_INSPECT=OFF -DWITH_FUSE=OFF -DWITH_X11=OFF \
        -DWITH_WINPR_TOOLS=OFF -DWITH_ICU=OFF -DWITH_LIBSYSTEMD=OFF -DWITH_PCSC=OFF \
        -DOPENSSL_INCLUDE_DIR="$ssl/headers" -DOPENSSL_CRYPTO_LIBRARY="$ssl/libcrypto.a" \
        -DOPENSSL_SSL_LIBRARY="$ssl/libssl.a" "${channels[@]}"
    cmake --build "$abi/rdp-client" --target freerdp-client -j"$jobs"
    rdp=$abi/rdp-client
    target=x86_64
    if [[ $abi == arm64-v8a ]]; then target=aarch64; fi
    "$bin/${target}-linux-android28-clang++" -std=c++17 -Os -flto=thin -fvisibility=hidden \
        -Wall -Wextra -fPIC -shared -static-libstdc++ -Wl,--no-undefined,--exclude-libs,ALL \
        -Wl,-z,max-page-size=16384,-z,relro,-z,now,--gc-sections,-soname,libbastion_rdp.so \
        -isystem "$rdp/include" -isystem "$rdp/winpr/include" -isystem FreeRDP/include \
        -isystem FreeRDP/winpr/include -isystem "$ssl/headers" "$main/cpp/bastion_rdp.cpp" \
        -Wl,--start-group "$rdp/client/common/libfreerdp-client3.a" "$rdp/libfreerdp/libfreerdp3.a" \
        "$rdp/winpr/libwinpr/libwinpr3.a" "$ssl/libssl.a" "$ssl/libcrypto.a" -Wl,--end-group \
        -landroid -lmediandk -llog -lz -ldl -o "$abi/libbastion_rdp.so"
    "$bin/llvm-strip" --strip-unneeded -o "$main/jniLibs/$abi/libbastion_rdp.so" "$abi/libbastion_rdp.so"
done
mkdir -p "$main/assets/rdp-notices"
cp FreeRDP/LICENSE "$main/assets/rdp-notices/FreeRDP-3.34.2.txt"
cp openssl/LICENSE.txt "$main/assets/rdp-notices/OpenSSL-3.5.10.txt"
