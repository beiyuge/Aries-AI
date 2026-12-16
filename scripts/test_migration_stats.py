import unittest

from migration_stats import sizes


class SourceMetrics(unittest.TestCase):
    def test_separates_production_roots_from_all_file_counts(self):
        result = sizes([
            ("app/src/main/java/中文.kt", 7),
            ("app/src/main/java/TaskApi.g.kt", 11),
            ("feature/settings/src/main/java/A.kt", 13),
            ("core/common/src/main/java/B.kt", 17),
            ("app/src/androidTest/java/C.kt", 19),
            ("app/build.gradle.kts", 21),
            ("rust/crates/agent/src/main.rs", 23),
            ("rust/crates/agent/tests/flow.rs", 29),
            ("flutter_module/lib/main.dart", 31),
            ("flutter_module/lib/core/task_api.g.dart", 37),
            ("flutter_module/test/widget_test.dart", 41),
        ])
        self.assertEqual(result, {
            "Android main .kt": 37,
            "Flutter lib .dart": 31,
            "Rust src .rs": 23,
            "All .kt": 67,
            "All .dart": 109,
            "All .rs": 52,
        })
