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

[layers.upgrade]
kind = "upstream"
about = "Upstream merges"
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
        self.assertTrue(any("StableScreen.kt" in e and "un-gated UI/preference addition" in e and "Gating-Exempt: <reason>" in e for e in errors), errors)

        self.git("commit", "--amend", "-m", "Add UI fix\n\nLayer: shipped\nGating-Exempt: intentional stable bugfix")
        self.assertEqual(beta_gating.check_repo(self.repo, base="base", head="HEAD"), [])

        # Gating-Exempt on an ordinary merge commit is honored too.
        self.git("checkout", "-q", "-B", "side", "base")
        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/FixedSettingsActivity.kt",
            "class FixedSettingsActivity : Activity()\n",
        )
        self.commit("Add settings activity fix\n\nLayer: shipped")
        self.git("checkout", "-q", "main")
        self.git("reset", "--hard", "base")
        self.git("merge", "-q", "--no-ff", "side", "-m", "Merge side fix\n\nLayer: shipped\nGating-Exempt: security fix activity")
        self.assertEqual(beta_gating.check_repo(self.repo, base="base", head="HEAD"), [])

        # Per-file check: adding CollieFlags in one file must not exempt an un-gated file.
        self.git("reset", "--hard", "base")
        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/GatedEntry.kt",
            "import org.thoughtcrime.securesms.flags.CollieFlags\nfun on(): Boolean = CollieFlags.betaFeat\n",
        )
        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/UnrelatedPanel.kt",
            'fun helper() { Rows.ToggleRow(checked = false, text = "Leak") }\n',
        )
        self.commit("Gate one file, leak another\n\nLayer: shipped")
        errors = beta_gating.check_repo(self.repo, base="base", head="HEAD")
        self.assertTrue(any("UnrelatedPanel.kt" in e for e in errors), errors)

        # Putting CollieFlags directly inside the file that adds the UI control passes.
        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/UnrelatedPanel.kt",
            'import org.thoughtcrime.securesms.flags.CollieFlags\nfun helper() { if (CollieFlags.betaFeat) Rows.ToggleRow(checked = false, text = "Ok") }\n',
        )
        self.git("add", "-A")
        self.git("commit", "--amend", "-m", "Gated per file\n\nLayer: shipped")
        self.assertEqual(beta_gating.check_repo(self.repo, base="base", head="HEAD"), [])

    def test_tightened_signals_close_dialog_pref_keys_and_collie_strings(self):
        # Lowercase closeDialog() must not trigger composable detection, while bug-fix strings.xml copy edits stay quiet.
        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/Helper.kt",
            "class Helper { private fun closeDialog() {} }\n",
        )
        self.write(
            "app/src/main/res/values/strings.xml",
            '<resources>\n  <string name="bugfix_hint">Updated wording</string>\n</resources>\n',
        )
        self.commit("Safe helper and bugfix copy\n\nLayer: shipped")
        self.assertEqual(beta_gating.check_repo(self.repo, base="base", head="HEAD"), [])

        # PascalCase Dialog composable fails without gate.
        self.git("reset", "--hard", "base")
        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/ConfirmUi.kt",
            "fun NewFeatureDialog() {}\n",
        )
        self.commit("Un-gated dialog composable\n\nLayer: shipped")
        errors = beta_gating.check_repo(self.repo, base="base", head="HEAD")
        self.assertTrue(any("ConfirmUi.kt" in e and "screen/dialog composable" in e for e in errors), errors)

        # Un-gated preference key in keyvalue/*Values.kt triggers failure.
        self.git("reset", "--hard", "base")
        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/keyvalue/SettingsValues.kt",
            'package org.thoughtcrime.securesms.keyvalue\nclass SettingsValues {\n  private companion object {\n    const val NEW_EXPIRY_MODE = "settings.new_expiry"\n  }\n}\n',
        )
        self.commit("Un-gated preference key\n\nLayer: shipped")
        errors = beta_gating.check_repo(self.repo, base="base", head="HEAD")
        self.assertTrue(any("SettingsValues.kt" in e and "preference key" in e for e in errors), errors)

        # New Collie string resource in collie_*.xml requires at least a code gate (passes once paired with CollieFlags.).
        self.git("reset", "--hard", "base")
        self.write(
            "app/src/main/res/values/collie_feature.xml",
            '<resources>\n  <string name="CollieFeature__title">Title</string>\n</resources>\n',
        )
        self.commit("Un-gated Collie strings\n\nLayer: shipped")
        errors = beta_gating.check_repo(self.repo, base="base", head="HEAD")
        self.assertTrue(any("collie_feature.xml" in e and "Collie string resource" in e for e in errors), errors)

        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/CollieFeatureEntry.kt",
            "import org.thoughtcrime.securesms.flags.CollieFlags\nfun show() = CollieFlags.betaFeat\n",
        )
        self.git("add", "-A")
        self.git("commit", "--amend", "-m", "Gated Collie strings\n\nLayer: shipped")
        self.assertEqual(beta_gating.check_repo(self.repo, base="base", head="HEAD"), [])

    def test_upstream_merge_with_upgrade_layer_passes(self):
        self.git("checkout", "-q", "--orphan", "upstream-tag")
        self.git("rm", "-q", "-rf", ".")
        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/UpstreamScreenFragment.kt",
            "class UpstreamScreenFragment : Fragment()\n",
        )
        self.commit("Upstream Signal commit without Collie trailers")
        upstream_oid = self.git("rev-parse", "HEAD").strip()

        self.git("checkout", "-q", "main")
        self.git(
            "merge",
            "-q",
            "--no-ff",
            "--allow-unrelated-histories",
            upstream_oid,
            "-m",
            "Merge upstream Signal release\n\nLayer: upgrade\nUpstream: signalapp/Signal-Android v9.0.0",
        )
        self.assertEqual(beta_gating.check_repo(self.repo, base="base", head="HEAD"), [])

        # Follow-up compatibility fixup tagged Layer: upgrade also skips UI leakage cleanly.
        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/UpstreamCompatDialogFragment.kt",
            "class UpstreamCompatDialogFragment : DialogFragment()\n",
        )
        self.commit("Upstream compatibility fixup\n\nLayer: upgrade")
        self.assertEqual(beta_gating.check_repo(self.repo, base="base", head="HEAD"), [])

        # Adding an un-gated non-upgrade UI commit on top must still fail on the Collie commit only.
        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/CollieLeakActivity.kt",
            "class CollieLeakActivity : Activity()\n",
        )
        self.commit("Sneak un-gated activity after upstream merge\n\nLayer: shipped")
        errors = beta_gating.check_repo(self.repo, base="base", head="HEAD")
        self.assertTrue(any("CollieLeakActivity.kt" in e for e in errors), errors)
        self.assertFalse(any("UpstreamScreenFragment.kt" in e for e in errors), errors)

    def test_behind_main_merge_base_diff_ignores_main_advances(self):
        # Branch PR before main advances with unrelated UI and catalog additions.
        self.git("checkout", "-q", "-b", "feature-pr", "base")
        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/ExampleFeature.kt",
            "package org.thoughtcrime.securesms\nimport org.thoughtcrime.securesms.flags.CollieFlags\nfun enabled(): Boolean = CollieFlags.betaFeat\nfun helper(): Int = 1\n",
        )
        self.commit("Refactor helper cleanly\n\nLayer: shipped")

        # Advance base with a new Screen, Fragment, and new beta layer on main.
        self.git("checkout", "-q", "main")
        self.write(
            beta_gating.CATALOG_PATH,
            self.repo.joinpath(beta_gating.CATALOG_PATH).read_text(encoding="utf-8")
            + '\n[layers.later-main]\nkind = "feature"\nabout = "Added later"\nedition = "beta"\nflag = "laterMain"\n',
        )
        self.write(
            beta_gating.FLAGS_PATH,
            FLAGS_HEADER
            + """  val betaFeat: Boolean
    get() = BuildConfig.TRAILBLAZER_BETA

  val laterMain: Boolean
    get() = BuildConfig.TRAILBLAZER_BETA
}
""",
        )
        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/MainLaterScreen.kt",
            "import org.thoughtcrime.securesms.flags.CollieFlags\nfun LaterGate() = CollieFlags.laterMain\nclass MainLaterFragment : Fragment()\n",
        )
        self.commit("Main advances with later feature\n\nLayer: later-main")
        self.git("branch", "-f", "base", "HEAD")

        self.git("checkout", "-q", "feature-pr")
        self.assertEqual(beta_gating.check_repo(self.repo, base="base", head="HEAD"), [])

        # Behind-main PR adding its own un-gated UI still gets caught.
        self.write(
            "app/src/main/java/org/thoughtcrime/securesms/PrSneakActivity.kt",
            "class PrSneakActivity : Activity()\n",
        )
        self.commit("Add un-gated PR activity while behind main\n\nLayer: shipped")
        errors = beta_gating.check_repo(self.repo, base="base", head="HEAD")
        self.assertTrue(any("PrSneakActivity.kt" in e for e in errors), errors)

    def test_multiline_xml_comments_are_ignored(self):
        # Single-line and multiline XML comments enclosing <string name=...> must not trigger false positives.
        self.write(
            "app/src/main/res/values/collie_commented.xml",
            """<resources>
  <!-- <string name="InlineComment__title">Ignored</string> -->
  <!--
    <string name="MultilineComment__title">Also ignored</string>
  -->
</resources>
""",
        )
        self.commit("Add only XML comments in collie resource\n\nLayer: shipped")
        self.assertEqual(beta_gating.check_repo(self.repo, base="base", head="HEAD"), [])

        # An active <string> after a closed multiline XML comment still requires gating.
        self.write(
            "app/src/main/res/values/collie_commented.xml",
            """<resources>
  <!--
    <string name="MultilineComment__title">Ignored</string>
  -->
  <string name="RealFeature__title">Live string</string>
</resources>
""",
        )
        self.git("add", "-A")
        self.git("commit", "--amend", "-m", "Add live string after multiline XML comment\n\nLayer: shipped")
        errors = beta_gating.check_repo(self.repo, base="base", head="HEAD")
        self.assertTrue(any("collie_commented.xml" in e and "Collie string resource" in e for e in errors), errors)


if __name__ == "__main__":
    unittest.main()
