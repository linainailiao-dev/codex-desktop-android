"""Ensure a stale desktop build cannot be labeled as a Codex Native APK."""
import hashlib
import json
from pathlib import Path
import tempfile
import unittest

import build_apk
import verify_apk


class ApkMetadataTest(unittest.TestCase):
    def test_native_full_payload_excludes_desktop_archives(self):
        names = {'assets/termux-runtime/runtime.tgz', 'assets/termux-runtime/manifest.json',
                 'assets/termux-runtime/packages.lock.json', 'assets/phone-runtime/release.json',
                 'assets/phone-runtime/inventory.json', 'assets/desktop-client/manifest.json',
                 'assets/termux-va/driver.tgz'}
        verify_apk.check_native_assets(names)
        verify_apk.check_native_assets(names | {verify_apk.IDENTITY})
        for extra in ('assets/desktop-client/client.tgz', 'assets/phone-runtime/codex-phone-rootfs.tgz',
                      'assets/termux-runtime/client.bin', 'assets/codex-phone-rootfs.tar.gz'):
            with self.subTest(extra=extra), self.assertRaises(ValueError):
                verify_apk.check_native_assets(names | {extra})
        with self.assertRaises(ValueError):
            verify_apk.check_native_assets(names - {'assets/termux-runtime/runtime.tgz'})

    def test_startup_identity_covers_the_complete_runtime_inventory(self):
        values = dict(schema='codex.termux.runtime.v1', architecture='aarch64', codexVersion='test',
                      sourceRoot='/data/data/com.termux/files', prefixRelocation='equal-length-v1')
        manifest = dict(values, files=[dict(path='bin/tool')])
        raw = json.dumps(manifest).encode()
        header = dict(values, manifestBytes=len(raw), manifestSha256=hashlib.sha256(raw).hexdigest())
        verify_apk.check_identity(json.dumps(header), manifest, raw)
        for field in header:
            with self.subTest(field=field), self.assertRaises(ValueError):
                verify_apk.check_identity(json.dumps({**header, field: 'changed'}), manifest, raw)
        with self.assertRaises(ValueError):
            verify_apk.check_identity(json.dumps(header), manifest, raw + b' ')

    def test_release_manifest_must_disable_debugging(self):
        package = "package: name='com.ai.ncode' versionCode='110' versionName='1.0.0.12'\n"
        debug = package + "application-debuggable\n"
        self.assertFalse(build_apk.check_manifest(package, "1.0.0.12", 110, "release"))
        self.assertTrue(build_apk.check_manifest(debug, "1.0.0.12", 110, "debug"))
        for badging, variant in ((debug, "release"), (package, "debug"), ("", "release"),
                                 (package.replace("ncode", "codex"), "release")):
            with self.subTest(variant=variant, badging=badging), self.assertRaises(ValueError):
                build_apk.check_manifest(badging, "1.0.0.12", 110, variant)

    def test_signed_release_output_is_distinct_from_debug(self):
        with tempfile.TemporaryDirectory() as tmp:
            apk = Path(tmp) / "app-release.apk"
            metadata = {"applicationId": "com.ai.ncode", "variantName": "release", "elements": [
                {"outputFile": apk.name, "versionName": "1.0.0.12", "versionCode": 110}]}
            apk.with_name("output-metadata.json").write_text(json.dumps(metadata))
            build_apk.check_output(apk, "1.0.0.12", 110, "release")
            with self.assertRaises(ValueError):
                build_apk.check_output(apk, "1.0.0.12", 110, "debug")

    def test_output_must_match_package_variant_and_version(self):
        with tempfile.TemporaryDirectory() as tmp:
            apk = Path(tmp) / "app-debug.apk"
            metadata = apk.with_name("output-metadata.json")
            entry = {"outputFile": apk.name, "versionName": "1.0.0.12", "versionCode": 110}
            data = {"applicationId": "com.ai.ncode", "variantName": "debug", "elements": [entry]}
            metadata.write_text(json.dumps(data))
            build_apk.check_output(apk, "1.0.0.12", 110)
            for change in ({"applicationId": "com.ai.codex"}, {"variantName": "release"},
                           {"elements": [dict(entry, versionCode=109)]},
                           {"elements": [dict(entry, versionName="1.0.0.11")]},
                           {"elements": [dict(entry, outputFile="other.apk")]}):
                with self.subTest(change=change):
                    metadata.write_text(json.dumps({**data, **change}))
                    with self.assertRaises(ValueError):
                        build_apk.check_output(apk, "1.0.0.12", 110)
