"""Tests for TrailBlazer Beta feature gating enforcement in tooling/ci/check_beta_gating.py."""

import importlib.util
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


SCRIPT = Path(__file__).with_name("check_beta_gating.py")
REPO_ROOT = SCRIPT.parents[2]
SPEC = importlib.util.spec_from_file_location("check_beta_gating", SCRIPT)
beta_gating = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(beta_gating)


FLAGS_HEADER = """package org.thoughtcrime.securesms.flags

import org.thoughtcrime.securesms.BuildConfig

object CollieFlags {
"""


class TreeCheckTests(unittest.TestCase):
    def setUp(self):
        scratch = Path(os.environ.get("RUNNER_TEMP", Path.home() / "agent-scratch/collieim-android/ci-tests"))
        scratch.mkdir(parents=True, exist_ok=True)
        temp = tempfile.TemporaryDirectory(prefix="beta-gating-", dir=scratch)
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def write(self, rel_path: str, content: str):
        path = self.root / rel_path
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")

    def seed_valid_tree(self):
        self.write(
            beta_gating.CATALOG_PATH,
            """
[layers.shipped]
kind = "feature"
about = "Already shipped"
edition = "stable"

[layers.beta-feat]
kind = "feature"
about = "Beta feature"
edition = "beta"
flag = "betaFeat"

[layers.ci]
kind = "infra"
about = "CI scripts"
""",
        )
        self.write(
            beta_gating.FLAGS_PATH,
            FLAGS_HEADER
            + """  val betaFeat: Boolean
    get() = BuildConfig.TRAILBLAZER_BETA
}
""",
        )
        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/ExampleFeature.kt",
            """package org.thoughtcrime.securesms
import org.thoughtcrime.securesms.flags.CollieFlags
fun enabled(): Boolean = CollieFlags.betaFeat
""",
        )

    def test_repository_tree_passes(self):
        self.assertEqual(beta_gating.check_catalog_and_tree(REPO_ROOT), [])

    def test_valid_synthetic_tree_passes(self):
        self.seed_valid_tree()
        self.assertEqual(beta_gating.check_catalog_and_tree(self.root), [])

    def test_missing_edition_on_feature_fails(self):
        self.seed_valid_tree()
        self.write(
            beta_gating.CATALOG_PATH,
            """
[layers.beta-feat]
kind = "feature"
about = "Missing edition"
""",
        )
        errors = beta_gating.check_catalog_and_tree(self.root)
        self.assertTrue(any("must declare edition" in e for e in errors), errors)

    def test_beta_feature_without_flag_fails(self):
        self.seed_valid_tree()
        self.write(
            beta_gating.CATALOG_PATH,
            """
[layers.beta-feat]
kind = "feature"
about = "Missing flag"
edition = "beta"
""",
        )
        errors = beta_gating.check_catalog_and_tree(self.root)
        self.assertTrue(any("must declare flag" in e for e in errors), errors)

    def test_beta_feature_with_orphan_flag_fails(self):
        self.seed_valid_tree()
        self.write("app/src/main/java/org/thoughtcrime/securesms/ExampleFeature.kt", "fun unused() = false\n")
        errors = beta_gating.check_catalog_and_tree(self.root)
        self.assertTrue(any("Orphan gate" in e for e in errors), errors)

    def test_unmapped_beta_flag_in_collie_flags_fails(self):
        self.seed_valid_tree()
        self.write(
            beta_gating.FLAGS_PATH,
            FLAGS_HEADER
            + """  val betaFeat: Boolean
    get() = BuildConfig.TRAILBLAZER_BETA

  val unmappedFlag: Boolean
    get() = BuildConfig.TRAILBLAZER_BETA
}
""",
        )
        errors = beta_gating.check_catalog_and_tree(self.root)
        self.assertTrue(any("unmappedFlag" in e and "no edition" in e for e in errors), errors)

    def test_adhoc_trailblazer_beta_check_outside_collie_flags_fails(self):
        self.seed_valid_tree()
        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/LeakyScreen.kt",
            "val leaked = org.thoughtcrime.securesms.BuildConfig.TRAILBLAZER_BETA\n",
        )
        errors = beta_gating.check_catalog_and_tree(self.root)
        self.assertTrue(any("LeakyScreen.kt" in e and "ad-hoc edition check" in e for e in errors), errors)

    def test_adhoc_build_type_beta_check_fails(self):
        self.seed_valid_tree()
        self.write(
            "feature/app-settings/src/main/java/org/signal/appsettings/Leaky.kt",
            'val leaked = BuildConfig.BUILD_TYPE == "beta"\n',
        )
        errors = beta_gating.check_catalog_and_tree(self.root)
        self.assertTrue(any("Leaky.kt" in e and "ad-hoc edition check" in e for e in errors), errors)

    def test_non_feature_with_edition_or_flag_fails(self):
        self.seed_valid_tree()
        self.write(
            beta_gating.CATALOG_PATH,
            """
[layers.beta-feat]
kind = "feature"
about = "Beta"
edition = "beta"
flag = "betaFeat"

[layers.ci]
kind = "infra"
about = "CI"
edition = "stable"
""",
        )
        errors = beta_gating.check_catalog_and_tree(self.root)
        self.assertTrue(any("non-feature layer 'ci'" in e for e in errors), errors)


class GitHistoryTests(unittest.TestCase):
    def setUp(self):
        scratch = Path(os.environ.get("RUNNER_TEMP", Path.home() / "agent-scratch/collieim-android/ci-tests"))
        scratch.mkdir(parents=True, exist_ok=True)
        temp = tempfile.TemporaryDirectory(prefix="beta-gating-git-", dir=scratch)
        self.addCleanup(temp.cleanup)
        self.repo = Path(temp.name) / "repo"
        self.repo.mkdir()
        self.env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        self.env.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull)
        self.git("-c", "init.templateDir=", "init", "--initial-branch=main")
        self.git("config", "user.name", "Test")
        self.git("config", "user.email", "test@example.com")

        self.write(
            beta_gating.CATALOG_PATH,
            """
[layers.shipped]
kind = "feature"
about = "Shipped"
edition = "stable"

[layers.beta-feat]
kind = "feature"
about = "Beta"
edition = "beta"
flag = "betaFeat"
""",
        )
        self.write(
            beta_gating.FLAGS_PATH,
            FLAGS_HEADER
            + """  val betaFeat: Boolean
    get() = BuildConfig.TRAILBLAZER_BETA
}
""",
        )
        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/ExampleFeature.kt",
            """package org.thoughtcrime.securesms
import org.thoughtcrime.securesms.flags.CollieFlags
fun enabled(): Boolean = CollieFlags.betaFeat
""",
        )
        self.write(
            "feature/app-settings/src/main/java/org/signal/appsettings/StableScreen.kt",
            "package org.signal.appsettings\nfun StableScreen() {}\n",
        )
        self.commit("Initial commit\n\nLayer: shipped")
        self.git("branch", "base")

    def git(self, *args: str) -> str:
        return subprocess.check_output(["git", "-C", str(self.repo), *args], text=True, env=self.env)

    def write(self, rel_path: str, content: str):
        path = self.repo / rel_path
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")

    def commit(self, message: str):
        self.git("add", "-A")
        self.git("commit", "-m", message)

    def test_new_feature_cannot_start_as_stable(self):
        self.write(
            beta_gating.CATALOG_PATH,
            self.repo.joinpath(beta_gating.CATALOG_PATH).read_text(encoding="utf-8")
            + '\n[layers.brand-new]\nkind = "feature"\nabout = "Brand new"\nedition = "stable"\n',
        )
        self.commit("Add new stable feature\n\nLayer: brand-new")
        errors = beta_gating.check_repo(self.repo, base="base", head="HEAD")
        self.assertTrue(any("must start with edition = \"beta\"" in e for e in errors), errors)

    def test_new_feature_starting_as_beta_with_flag_passes(self):
        self.write(
            beta_gating.CATALOG_PATH,
            self.repo.joinpath(beta_gating.CATALOG_PATH).read_text(encoding="utf-8")
            + '\n[layers.brand-new]\nkind = "feature"\nabout = "Brand new"\nedition = "beta"\nflag = "brandNew"\n',
        )
        self.write(
            beta_gating.FLAGS_PATH,
            FLAGS_HEADER
            + """  val betaFeat: Boolean
    get() = BuildConfig.TRAILBLAZER_BETA

  val brandNew: Boolean
    get() = BuildConfig.TRAILBLAZER_BETA
}
""",
        )
        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/BrandNew.kt",
            "import org.thoughtcrime.securesms.flags.CollieFlags\nfun run() = CollieFlags.brandNew\n",
        )
        self.commit("Add gated new feature\n\nLayer: brand-new")
        self.assertEqual(beta_gating.check_repo(self.repo, base="base", head="HEAD"), [])

    def test_promotion_requires_lockstep_and_trailer(self):
        # Update layers.toml and CollieFlags.kt, omit Promote trailer -> fails.
        self.write(
            beta_gating.CATALOG_PATH,
            """
[layers.shipped]
kind = "feature"
about = "Shipped"
edition = "stable"

[layers.beta-feat]
kind = "feature"
about = "Beta"
edition = "stable"
flag = "betaFeat"
""",
        )
        self.write(
            beta_gating.FLAGS_PATH,
            FLAGS_HEADER
            + """  val betaFeat: Boolean
    get() = true
}
""",
        )
        self.commit("Promote without trailer\n\nLayer: beta-feat")
        errors = beta_gating.check_repo(self.repo, base="base", head="HEAD")
        self.assertTrue(any("Promote: beta-feat" in e for e in errors), errors)

        # Amend commit to include Promote trailer -> passes.
        self.git("commit", "--amend", "-m", "Promote beta feature\n\nLayer: beta-feat\nPromote: beta-feat")
        self.assertEqual(beta_gating.check_repo(self.repo, base="base", head="HEAD"), [])

    def test_flipping_flag_to_true_without_layers_toml_fails(self):
        self.write(
            beta_gating.FLAGS_PATH,
            FLAGS_HEADER
            + """  val betaFeat: Boolean
    get() = true
}
""",
        )
        self.commit("Flip flag quietly\n\nLayer: beta-feat\nPromote: beta-feat")
        errors = beta_gating.check_repo(self.repo, base="base", head="HEAD")
        self.assertTrue(any("edition = \"stable\"" in e or "BuildConfig.TRAILBLAZER_BETA" in e for e in errors), errors)

    def test_ungated_ui_addition_under_stable_layer_fails_and_can_be_gated_or_exempted(self):
        self.write(
            "feature/app-settings/src/main/java/org/signal/appsettings/StableScreen.kt",
            'package org.signal.appsettings\nfun StableScreen() { Rows.ToggleRow(checked = false, text = "Leak") }\n',
        )
        self.commit("Add un-gated toggle\n\nLayer: shipped")
        errors = beta_gating.check_repo(self.repo, base="base", head="HEAD")
        self.assertTrue(any("un-gated UI/preference addition" in e for e in errors), errors)

        self.git("commit", "--amend", "-m", "Add UI fix\n\nLayer: shipped\nGating-Exempt: intentional stable bugfix")
        self.assertEqual(beta_gating.check_repo(self.repo, base="base", head="HEAD"), [])

        # Without Gating-Exempt, adding a CollieFlags gate passes too.
        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/ExampleFeature.kt",
            "import org.thoughtcrime.securesms.flags.CollieFlags\nfun on(): Boolean = CollieFlags.betaFeat\n",
        )
        self.commit("Wire CollieFlags gate\n\nLayer: shipped")
        self.git("reset", "--soft", "base")
        self.commit("Gated UI addition\n\nLayer: shipped")
        self.assertEqual(beta_gating.check_repo(self.repo, base="base", head="HEAD"), [])


if __name__ == "__main__":
    unittest.main()
