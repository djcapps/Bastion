"""Small synthetic fixtures for verify-play.py. No build, device or SDK required."""

import struct
import unittest
from importlib import import_module
from io import BytesIO
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile

play = import_module("verify-play")
ASSETS = Path(__file__).resolve().parents[1] / "android/app/src/main/assets"


def elf(machine, alignment=16384, address=0):
    header = struct.pack("<16sHHIQQQIHHHHHH", b"\x7fELF\x02\x01", 3, machine, 1,
                         0, 64, 0, 0, 64, 56, 2, 0, 0, 0)
    first = struct.pack("<II6Q", 1, 4, 0, 0, 0, 64, 64, 16384)
    second = struct.pack("<II6Q", 1, 5, 0, address, 0, 64, 64, alignment)
    return header + first + second


def package(bundle=False):
    prefix = "base/" if bundle else ""
    files = {prefix + "assets/" + name: b"notice" for name in play.NOTICES}
    for notice in (play.FONT_NOTICE, play.RUST_NOTICE):
        files[prefix + "assets/" + notice] = (ASSETS / notice).read_bytes()
    files["base/dex/classes.dex" if bundle else "classes.dex"] = b"dex"
    files["base/manifest/AndroidManifest.xml" if bundle else "AndroidManifest.xml"] = b"fixture"
    files.update({f"{prefix}lib/{abi}/{name}": elf(machine)
                  for abi, machine in play.ABIS.items() for name in play.LIBRARIES})
    return files


def inspect(files, bundle=False, compress=False):
    with ZipFile(BytesIO(), "w", compression=ZIP_DEFLATED if compress else ZIP_STORED) as archive:
        for name, data in files.items():
            archive.writestr(name, data)
        return "\n".join(play.check_archive(archive, bundle))


MANIFEST = """<manifest xmlns:a="http://schemas.android.com/apk/res/android"
    package="io.github.djcapps.bastion" a:versionName="1.2.0" a:versionCode="12">
    <uses-sdk a:minSdkVersion="28" a:targetSdkVersion="36"/>
    <uses-permission a:name="android.permission.CAMERA"/>
    <uses-permission a:name="android.permission.INTERNET"/>
    <uses-permission a:name="android.permission.ACCESS_NETWORK_STATE"/>
    <uses-feature a:name="android.hardware.camera" a:required="false"/>
    <uses-feature a:name="android.hardware.camera.autofocus" a:required="false"/>
    <application a:allowBackup="false" a:extractNativeLibs="false" a:fullBackupContent="@xml/backup"
        a:dataExtractionRules="@xml/data" a:networkSecurityConfig="@xml/network"/>
</manifest>"""


class PlayChecks(unittest.TestCase):
    def test_check_all_load_segments_and_architecture(self):
        for image in (elf(62), elf(183, 4096), elf(183, 24576), elf(183, address=4096),
                      elf(183)[:-1], b"truncated"):
            with self.assertRaises(ValueError):
                play.check_elf(image, 183)

    def test_uncompressed_apk_and_compressed_bundle(self):
        self.assertEqual(inspect(package()), "")
        self.assertEqual(inspect(package(True), bundle=True, compress=True), "")
        self.assertIn("compressed in APK", inspect(package(), compress=True))

    def test_bundle_cannot_skip_alignment_or_release_guards(self):
        config = '{"optimizations":{"uncompressNativeLibraries":{"enabled":true,"alignment":"PAGE_ALIGNMENT_16K"}}}'
        with TemporaryDirectory() as temp:
            target = Path(temp, "test.aab")
            with ZipFile(target, "w", ZIP_DEFLATED) as archive:
                for name, data in package(True).items():
                    archive.writestr(name, data)
            with patch.object(play, "run", side_effect=["", config, MANIFEST]):
                self.assertEqual(list(play.verify(target, False)), [])
            debug = MANIFEST.replace("<application", '<application a:debuggable="true"')
            with patch.object(play, "run", side_effect=["", config.replace("16K", "4K"), debug]):
                issues = list(play.verify(target, True))
            self.assertIn("debuggable build", issues)
            self.assertIn("16 KiB", " ".join(issues))

    def test_abi_and_dependency_drift(self):
        files = package(True)
        del files["base/lib/x86_64/libbastion_rdp.so"]
        files["base/lib/armeabi-v7a/libunknown.so"] = b"elf"
        files["base/lib/arm64-v8a/libbastion_core.so"] = elf(62)
        files["base/assets/zxing-notices/NOTICE.txt"] = b""
        issues = inspect(files, bundle=True)
        for reason in ("missing library", "unexpected library", "architecture", "empty"):
            self.assertIn(reason, issues)

    def test_font_notices(self):
        for bundle in (False, True):
            files = package(bundle)
            path = ("base/" if bundle else "") + "assets/font-notices/OFL-1.1.txt"
            notice = files.pop(path)
            self.assertIn(path, inspect(files, bundle))
            for marker in (b"Microsoft Corporation", b"JetBrains Mono", b"Space Grotesk", b"DEALINGS"):
                files[path] = notice.replace(marker, b"")
                self.assertIn("incomplete font license", inspect(files, bundle))

    def test_rust_notices(self):
        for bundle in (False, True):
            files = package(bundle)
            path = ("base/" if bundle else "") + "assets/native-notices/Rust.txt"
            notice = files.pop(path)
            self.assertIn(path, inspect(files, bundle))
            for broken in (notice[:15000], notice.replace(b"Tokio Contributors", b"")):
                files[path] = broken
                self.assertIn("incomplete Rust licenses", inspect(files, bundle))

    def test_release_residue(self):
        files = package()
        files["assets/mlkit_barcode_models/model.tflite"] = b""
        files["classes2.dex"] = b"Lcom/google/mlkit/barcode HTTP ENDPOINT"
        issues = inspect(files)
        for reason in ("scanner files", "ML Kit reference", "HTTP prompt"):
            self.assertIn(reason, issues)

    def test_manifest_guardrails(self):
        self.assertEqual(list(play.check_manifest(MANIFEST, False)), [])
        for old, new in (("1.2.0", "1.1.4"), ("36", "35"), ("CAMERA", "RECORD_AUDIO"),
                         ('required="false"', 'required="true"'), ('allowBackup="false"', 'allowBackup="true"'),
                         ("<application", '<application a:testOnly="true"'),
                         ("</manifest>", '<uses-permission-sdk-23 a:name="android.permission.READ_MEDIA_IMAGES"/></manifest>')):
            with self.subTest(new=new):
                self.assertTrue(list(play.check_manifest(MANIFEST.replace(old, new), False)))
        debug = MANIFEST.replace("<application", '<application a:debuggable="true"')
        self.assertEqual(list(play.check_manifest(debug, False)), ["debuggable build"])
        self.assertEqual(list(play.check_manifest(debug, True)), [])


if __name__ == "__main__":
    unittest.main()
