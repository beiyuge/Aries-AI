"""Compare committed Android, Flutter and Rust source sizes, independent of the checkout."""
import argparse
from pathlib import Path, PurePosixPath
import subprocess


ROOT = Path(__file__).resolve().parents[1]
COLUMNS = (
    "Android main .kt",
    "Flutter lib .dart",
    "Rust src .rs",
    "All .kt",
    "All .dart",
    "All .rs",
)


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT)


def sizes(entries):
    """Count blob bytes. Source roots omit Pigeon output. All-file totals include it."""
    result = dict.fromkeys(COLUMNS, 0)
    for name, size in entries:
        path = PurePosixPath(name)
        if path.suffix not in {".kt", ".dart", ".rs"}:
            continue
        result["All " + path.suffix] += size
        if path.name.endswith((".g.kt", ".g.dart")):
            continue
        parts = path.parts
        if path.suffix == ".kt" and (
            parts[:3] == ("app", "src", "main")
            or (parts[0] in {"core", "feature"} and parts[2:4] == ("src", "main"))
        ):
            result["Android main .kt"] += size
        elif path.suffix == ".dart" and parts[:2] == ("flutter_module", "lib"):
            result["Flutter lib .dart"] += size
        elif path.suffix == ".rs" and parts[:2] == ("rust", "crates") and parts[3:4] == ("src",):
            result["Rust src .rs"] += size
    return result


def measure(ref):
    commit = git("rev-parse", "--verify", "--end-of-options", ref + "^{commit}").decode().strip()
    entries = []
    for record in git("ls-tree", "-rlz", "--full-tree", commit).split(b"\0"):
        if not record:
            continue
        header, raw_name = record.split(b"\t", 1)
        mode, kind, _, size = header.split()
        if kind == b"blob" and mode in (b"100644", b"100755"):
            entries.append((raw_name.decode("utf-8", errors="surrogateescape"), int(size)))
    return commit[:10], sizes(entries)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("base", help="baseline commit, branch or tag")
    parser.add_argument("head", nargs="?", default="HEAD", help="comparison commit (default HEAD)")
    args = parser.parse_args()
    first, before = measure(args.base)
    last, after = measure(args.head)
    print(f"{'Source bytes':<21} {first:>12} {last:>12} {'Change':>12}")
    for key in COLUMNS:
        print(f"{key:<21} {before[key]:12,} {after[key]:12,} {after[key]-before[key]:+12,}")
    print("Source roots exclude generated Pigeon files. Rust src includes inline tests.")
    print("All-file rows include tests and generated files. GitHub Linguist uses different rules.")


if __name__ == "__main__":
    main()
