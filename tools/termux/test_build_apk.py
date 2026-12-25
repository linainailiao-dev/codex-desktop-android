"""Ensure a stale desktop build cannot be labeled as a Codex Native APK."""
import json
from pathlib import Path
import tempfile
import unittest

import build_apk


class ApkMetadataTest(unittest.TestCase):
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
