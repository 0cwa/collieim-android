import unittest
from android_ci_routing import requires_android_build


class AndroidCiRoutingTest(unittest.TestCase):
    def test_safe_paths(self):
        self.assertFalse(requires_android_build(['docs/a.md', 'app/src/test/java/Test.kt', 'tooling/ci/test_example.py']))

    def test_sensitive_or_unknown_paths_fail_closed(self):
        for path in ('app/src/main/java/A.kt', 'app/src/androidTest/A.kt', 'app/build.gradle.kts',
                     'gradle/libs.versions.toml', 'tooling/ci/run_ui_smoke.py',
                     '.github/workflows/debug-apk.yml', 'new-file', 'app/src/testFixtures/A.kt'):
            with self.subTest(path=path):
                self.assertTrue(requires_android_build(['docs/a.md', path]))
        self.assertTrue(requires_android_build([]))


if __name__ == '__main__':
    unittest.main()
