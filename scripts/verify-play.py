#!/usr/bin/env python3
"""Inspect Bastion's universal APK and/or AAB locally. See play-store/PLAY_REVIEW.md."""

import argparse
import json
import os
import shutil
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile
from collections.abc import Iterator
from pathlib import Path

PACKAGE = "io.github.djcapps.bastion"
ANDROID = "{http://schemas.android.com/apk/res/android}"
ABIS = {"arm64-v8a": 183, "x86_64": 62}  # ELF e_machine
LIBRARIES = {"libbastion_core.so", "libbastion_rdp.so", "libandroidx.graphics.path.so",
             "libimage_processing_util_jni.so", "libsurface_util_jni.so"}
FONT_NOTICE = "font-notices/OFL-1.1.txt"
RUST_NOTICE = "native-notices/Rust.txt"
NOTICES = {FONT_NOTICE, RUST_NOTICE,
           "rdp-notices/FreeRDP-3.34.2.txt", "rdp-notices/OpenSSL-3.5.10.txt", "rdp-notices/NOTICE.txt",
           "zxing-notices/ZXing-3.5.4.txt", "zxing-notices/NOTICE.txt"}
PERMISSIONS = {"android.permission." + name for name in ("CAMERA", "ACCESS_NETWORK_STATE", "INTERNET")}
RECEIVER = PACKAGE + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"


def check_elf(image: bytes, machine: int) -> None:
    """Require a little-endian ELF64 shared object with 16 KiB compatible PT_LOAD segments."""
    if len(image) < 64 or image[:6] != b"\x7fELF\x02\x01" or struct.unpack_from("<HH", image, 16) != (3, machine):
        raise ValueError("wrong ELF type or architecture")
    offset, = struct.unpack_from("<Q", image, 32)
    size, count = struct.unpack_from("<HH", image, 54)
    if size != 56 or offset < 64 or offset + size * count > len(image):
        raise ValueError("invalid ELF program headers")
    loads = 0
    for pos in range(offset, offset + size * count, size):
        kind, _, start, address, _, length, memory, align = struct.unpack_from("<II6Q", image, pos)
        if kind == 1:
            loads += 1
            if align < 16384 or align & (align - 1) or (address - start) % align:
                raise ValueError("PT_LOAD incompatible with 16 KiB pages")
            if length > memory or start + length > len(image):
                raise ValueError("invalid PT_LOAD extent")
    if not loads:
        raise ValueError("missing PT_LOAD")


def check_archive(archive: zipfile.ZipFile, bundle: bool, allow_debug: bool = False) -> Iterator[str]:
    prefix = "base/" if bundle else ""
    names = set(archive.namelist())
    if len(names) != len(archive.infolist()):
        yield "duplicate ZIP entries"
    if bundle and {n for n in names if n.endswith("/manifest/AndroidManifest.xml")} != {
            "base/manifest/AndroidManifest.xml"}:
        yield "expected a single base module"
    expected = {f"{prefix}lib/{abi}/{lib}": machine for abi, machine in ABIS.items() for lib in LIBRARIES}
    for name in sorted({n for n in names if n.endswith(".so")} ^ expected.keys()):
        yield f"{'unexpected' if name in names else 'missing'} library {name}"
    for name in sorted(expected.keys() & names):
        if not bundle and archive.getinfo(name).compress_type != zipfile.ZIP_STORED:
            yield f"{name} is compressed in APK"
        try:
            check_elf(archive.read(name), expected[name])
        except ValueError as exc:
            yield f"{name}: {exc}"
    for notice in sorted(NOTICES):
        path = f"{prefix}assets/{notice}"
        content = archive.read(path) if path in names else b""
        if not content.strip():
            yield f"missing or empty {path}"
        elif notice == FONT_NOTICE and not all(term in content for term in (
                b"Microsoft Corporation", b"Reserved Font Name Cascadia Code", b"JetBrains Mono Project Authors",
                b"Space Grotesk Project Authors", b"SIL OPEN FONT LICENSE Version 1.1", b"DEALINGS IN THE FONT SOFTWARE.")):
            yield f"incomplete font license or attribution in {path}"
        elif notice == RUST_NOTICE and (len(content) < 30_000 or not all(term in content for term in (
                b"Copyright (c) Tokio Contributors", b"curve25519-dalek-", b"Copyright 2015 Brian Smith.",
                b"AWS Libcrypto (AWS-LC)", b"Full License Texts", b"END OF TERMS AND CONDITIONS"))):
            yield f"incomplete Rust licenses or attributions in {path}"
    dex = sorted(n for n in names if n.endswith(".dex"))
    if ("base/dex/classes.dex" if bundle else "classes.dex") not in names:
        yield "missing primary DEX"
    if any(marker in name.lower() for name in names for marker in ("mlkit", "barhopper", "barcode-scanning")):
        yield "ML Kit scanner files remain"
    for name in dex:
        code = archive.read(name).lower()
        if b"mlkit" in code or b"barhopper" in code:
            yield f"ML Kit reference in {name}"
        # R8 removes the disabled HTTP prompt screen and its labels in release builds.
        if not allow_debug and (b"http endpoint" in code or b"waiting for host..." in code):
            yield f"optional HTTP prompt UI remains in {name}"


def check_manifest(xml: str, allow_debug: bool) -> Iterator[str]:
    root = ET.fromstring(xml)
    if (root.get("package"), root.get(ANDROID + "versionName"), root.get(ANDROID + "versionCode")) != (
            PACKAGE, "1.2.0", "12"):
        yield "expected Bastion 1.2.0 (12) production package"
    sdk = root.find("uses-sdk")
    if sdk is None or sdk.get(ANDROID + "minSdkVersion") != "28" or sdk.get(ANDROID + "targetSdkVersion") != "36":
        yield "expected min SDK 28 and target SDK 36"
    permissions = {e.get(ANDROID + "name", "") for e in root if e.tag.startswith("uses-permission")}
    for name in sorted((permissions - {RECEIVER}) ^ PERMISSIONS):
        yield f"{'unexpected' if name in permissions else 'missing'} permission {name}"
    features = {e.get(ANDROID + "name"): e.get(ANDROID + "required") for e in root.findall("uses-feature")}
    for name in ("android.hardware.camera", "android.hardware.camera.autofocus"):
        if features.get(name) != "false":
            yield f"{name} must be optional"
    app = root.find("application")
    if app is None:
        yield "missing application"
        return
    if not allow_debug and app.get(ANDROID + "debuggable", "false") != "false":
        yield "debuggable build"
    if app.get(ANDROID + "testOnly", "false") != "false":
        yield "test-only build"
    if app.get(ANDROID + "usesCleartextTraffic", "false") != "false":
        yield "cleartext traffic enabled"
    for name in ("allowBackup", "extractNativeLibs"):
        if app.get(ANDROID + name) != "false":
            yield f"expected {name}=false"
    for name in ("fullBackupContent", "dataExtractionRules", "networkSecurityConfig"):
        if not app.get(ANDROID + name, "").startswith("@"):
            yield f"missing {name} resource"
    if "mlkit" in xml.lower():
        yield "ML Kit manifest reference"


def sdk_tool(name: str, folder: str, suffix: str) -> Path | str:
    sdk = os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT")
    if sdk:
        path = Path(sdk, folder, name + (suffix if os.name == "nt" else ""))
        if path.is_file():
            return path
    return shutil.which(name) or name


def run(*args: Path | str) -> str:
    try:
        return subprocess.check_output(args, encoding="utf-8", timeout=60)
    except FileNotFoundError as exc:
        raise ValueError(f"cannot find {args[0]}. See play-store/PLAY_REVIEW.md for setup") from exc
    except subprocess.CalledProcessError as exc:
        raise ValueError(f"{Path(args[0]).name} {args[1]} failed (exit {exc.returncode})") from exc


def verify(path: Path, allow_debug: bool) -> Iterator[str]:
    if path.suffix not in (".apk", ".aab"):
        raise ValueError("expected .apk or .aab")
    bundle = path.suffix == ".aab"
    allow_debug = allow_debug and not bundle
    with zipfile.ZipFile(path) as archive:
        yield from check_archive(archive, bundle, allow_debug)
    if bundle:
        jar = os.getenv("BUNDLETOOL_JAR")
        tool = ["java", "-jar", jar] if jar else ["bundletool"]
        option = f"--bundle={path}"
        run(*tool, "validate", option)
        config = json.loads(run(*tool, "dump", "config", option))
        native = config.get("optimizations", {}).get("uncompressNativeLibraries", {})
        if native.get("enabled") is not True or native.get("alignment") != "PAGE_ALIGNMENT_16K":
            yield "AAB must request uncompressed 16 KiB aligned native libraries"
        xml = run(*tool, "dump", "manifest", option)
    else:
        run(sdk_tool("zipalign", "build-tools/35.0.0", ".exe"), "-c", "-P", "16", "4", path)
        xml = run(sdk_tool("apkanalyzer", "cmdline-tools/latest/bin", ".bat"), "manifest", "print", path)
    yield from check_manifest(xml, allow_debug)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("files", type=Path, nargs="+")
    parser.add_argument("--allow-debug", action="store_true", help="permit a debuggable development APK")
    args = parser.parse_args()
    failed = False
    for path in args.files:
        issues: list[str] = []
        try:
            issues.extend(verify(path, args.allow_debug))
        except (OSError, ValueError, zipfile.BadZipFile, ET.ParseError, subprocess.SubprocessError) as exc:
            issues.append(str(exc))
        failed |= bool(issues)
        print(f"{path}: {'FAIL' if issues else 'PASS'}")
        for issue in issues:
            print(f"  {issue}")
    return int(failed)


if __name__ == "__main__":
    sys.exit(main())
