"""Compare the Android settings allowlist with the settings classification manifest."""
import os
from pathlib import Path
import re
import tomllib
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
MANIFEST = Path(os.environ.get("COLLIE_SETTINGS_MANIFEST", ROOT / "tooling/settings-backup.toml"))
SOURCE = ROOT / "app/src/main/java/org/thoughtcrime/securesms/backup/settings/CollieSettingsSnapshot.kt"


class SettingsRegistryTest(unittest.TestCase):
    def test_only_classified_keys_can_be_exported(self):
        entries = tomllib.loads(MANIFEST.read_text())["settings"]
        expected = {
            key: (entry["category"], entry["v2_backup"], entry["owner"])
            for key, entry in entries.items() if entry["device_export"]
        }
        rows = re.findall(r'"([^"]+)" to SettingScope\("([^"]+)", (true|false), "[^"]+", SettingOwner\.(\w+)\)', SOURCE.read_text())
        self.assertEqual(len(expected), len(rows))
        self.assertEqual(expected, {key: (category, portable == "true", owner.lower()) for key, category, portable, owner in rows})

    def test_push_registration_stays_on_the_source_phone(self):
        entries = tomllib.loads(MANIFEST.read_text())["settings"]
        stores = {
            "unifiedpush.locked_state": ("account", "shared_prefs", "collie_locked_push"),
            "unifiedpush.connector": ("installation", "shared_prefs", "unifiedpush.connector"),
            "unifiedpush-connector": ("installation", "database", "unifiedpush-connector"),
        }
        xml = ROOT / "app/src/main/res/xml"
        extraction = ET.parse(xml / "data_extraction_rules.xml")
        policies = (
            ET.parse(xml / "backup_rules.xml").getroot(),
            extraction.find("cloud-backup"),
            extraction.find("device-transfer"),
        )
        for key, (owner, storage, name) in stores.items():
            entry = entries[key]
            self.assertEqual((owner, storage), (entry["owner"], entry["storage"]))
            self.assertFalse(entry["v2_backup"] or entry["device_export"])
            self.assertIn(name, [key, *entry.get("match_keys", [])])
            if storage == "database":
                domain, suffixes = "database", ("", "-journal", "-wal", "-shm")
            else:
                domain, suffixes = "sharedpref", (".xml", ".xml.bak")
            for policy in policies:
                paths = {rule.attrib["path"] for rule in policy.findall("exclude") if rule.get("domain") == domain}
                for suffix in suffixes:
                    self.assertIn(name + suffix, paths, policy.tag)
