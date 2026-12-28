"""Keep the Rust task UI tags and shrinker-safe Android mappings in sync."""
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
CORE = ROOT / "rust/crates/aries-core/src"
MAIN = ROOT / "app/src/main"
ADAPTER = MAIN / "java/com/ai/phoneagent/automation/TaskMessages.kt"


def tags(file, enum):
    # Rustfmt indents variants once and their named fields twice.
    source = (CORE / file).read_text(encoding="utf-8")
    body = source.split(f"pub enum {enum} {{", 1)[1].split("\n}", 1)[0]
    variants = re.findall(r"^    ([A-Z]\w*)\b", body, re.MULTILINE)
    if not variants:
        raise AssertionError(f"No variants found for {enum}")
    return {re.sub(r"(?<!^)([A-Z])", r"_\1", v).lower() for v in variants}


class TaskMessageContract(unittest.TestCase):
    def test_rust_tags_have_host_branches(self):
        host = ADAPTER.read_text(encoding="utf-8")
        handled = set(re.findall(r'"([a-z_]+)"\s*->', host))
        for file, enum in (
            ("task.rs", "TaskMessage"), ("task.rs", "Target"),
            ("task.rs", "Input"), ("task.rs", "Warning"), ("lib.rs", "Blocker"),
        ):
            with self.subTest(enum=enum):
                self.assertFalse(tags(file, enum) - handled)

    def test_host_uses_only_declared_task_resources(self):
        resources = ET.parse(MAIN / "res/values/task_messages.xml")
        declared = {s.attrib["name"] for s in resources.findall("string")}
        host = ADAPTER.read_text(encoding="utf-8")
        self.assertSetEqual(declared, set(re.findall(r"R\.string\.(task_message_\w+)", host)))
