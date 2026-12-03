import importlib.util
from pathlib import Path
import unittest

SPEC = importlib.util.spec_from_file_location("evidence", Path(__file__).with_name("module_run_evidence.py"))
evidence = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(evidence)


class ModuleRunEvidenceTests(unittest.TestCase):
    def setUp(self):
        self.value = {
            "schema": 1, "checkout": {"commit": "a" * 40, "tree": "b" * 40},
            "actions": {key: "value" for key in ("run_id", "run_attempt", "workflow_revision", "event", "repository", "ref")},
            "scope": {"shard": "modules", "gradle_tasks": ["testDebugUnitTest"]},
            "trust": "diagnostic only pending trusted independent identity verification",
        }

    def test_complete_metadata_is_well_formed_but_only_diagnostic(self):
        self.assertTrue(evidence.validate(self.value))

    def test_missing_or_fabricated_checkout_and_scope_are_rejected(self):
        for key in ("commit", "tree"):
            candidate = {**self.value, "checkout": {**self.value["checkout"], key: "fake"}}
            self.assertFalse(evidence.validate(candidate))
        for shard in (None, "app-0"):
            candidate = {**self.value, "scope": {**self.value["scope"], "shard": shard}}
            self.assertFalse(evidence.validate(candidate))

    def test_missing_actions_or_trust_cannot_establish_equivalence(self):
        candidate = {**self.value, "actions": {**self.value["actions"], "run_attempt": None}}
        self.assertFalse(evidence.validate(candidate))
        self.assertFalse(evidence.validate({**self.value, "trust": "equivalent"}))


if __name__ == "__main__":
    unittest.main()
