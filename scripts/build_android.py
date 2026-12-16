"""Build both Android ABIs and the debug/release Flutter module before running Gradle."""

import argparse
import os
from pathlib import Path
import shutil
import struct
import subprocess
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parents[1]
RUST = ROOT / "rust"
UI = ROOT / "flutter_module"
# ELF e_machine values for EM_AARCH64 and EM_X86_64, respectively.
ELF_MACHINES = {"arm64-v8a": 183, "x86_64": 62}
NDK = "28.2.13676358"


def run(cwd, *args, env=None):
    executable = shutil.which(args[0])
    if not executable:
        raise SystemExit(f"{args[0]} is missing from PATH")
    print("+", " ".join(args), flush=True)
    subprocess.run([executable, *args[1:]], cwd=cwd, env=env, check=True)


def ndk_environment():
    # Some cargo-ndk failures include the inherited environment in their diagnostic.
    # Fetch the locked dependencies first, then cross-compile offline with only build variables.
    allowed = {
        "PATH", "HOME", "USERPROFILE", "TMP", "TEMP", "TMPDIR", "APPDATA", "LOCALAPPDATA",
        "SYSTEMROOT", "WINDIR", "COMSPEC", "PATHEXT", "CARGO_HOME", "RUSTUP_HOME",
        "CARGO_BUILD_JOBS", "ANDROID_HOME", "ANDROID_SDK_ROOT",
    }
    env = {k: v for k, v in os.environ.items() if k.upper() in allowed}
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    ndk = os.environ.get("ANDROID_NDK_HOME") or (Path(sdk) / "ndk" / NDK if sdk else None)
    if not ndk or not (Path(ndk) / "source.properties").is_file():
        raise SystemExit(f"Install ndk;{NDK} under ANDROID_HOME or supply ANDROID_NDK_HOME")
    env["ANDROID_NDK_HOME"] = str(ndk)
    return env


def build(check, offline):
    cached = ("--offline",) if offline else ()
    run(RUST, "cargo", "fetch", "--locked", *cached)
    run(UI, "flutter", "pub", "get", "--enforce-lockfile", *cached)
    run(UI, "dart", "run", "pigeon", "--input", "pigeons/task_api.dart")
    # Pigeon 26 emits trailing spaces in Kotlin callback closures.
    bridge = ROOT / "app/src/main/java/com/ai/phoneagent/automation/TaskApi.g.kt"
    lines = bridge.read_text(encoding="utf-8").splitlines()
    bridge.write_text("".join(f"{line.rstrip()}\n" for line in lines), encoding="utf-8")
    if check:
        run(RUST, "cargo", "fmt", "--all", "--", "--check")
        run(RUST, "cargo", "test", "--workspace", "--frozen")
        run(RUST, "cargo", "clippy", "--workspace", "--all-targets", "--frozen", "--", "-D", "warnings")
        run(UI, "dart", "format", "--output=none", "--set-exit-if-changed", "lib/main.dart",
            "lib/core/android_surface.dart", "lib/features", "lib/design_system", "test", "pigeons")
        run(UI, "flutter", "analyze", "--no-pub")
        run(UI, "flutter", "test", "--no-pub")
    # Host JVM tests exercise the same JNI contract as the Android application.
    run(RUST, "cargo", "build", "--frozen", "-p", "aries-android")
    targets = [arg for abi in ELF_MACHINES for arg in ("-t", abi)]
    run(RUST, "cargo", "ndk", "--platform", "30", *targets,
        "-o", "target/android", "build", "--frozen", "--release", "-p", "aries-android",
        env=ndk_environment())
    run(UI, "flutter", "build", "aar", "--no-pub", "--no-profile",
        "--target-platform", "android-arm64,android-x64")
    print("Android libraries are ready. Run Gradle to build the APK.")


def verify_apk(path):
    """Check for missing runtime payloads and 16 KiB alignment in the actual APK."""
    with ZipFile(path) as apk:
        names = apk.namelist()
        if not any(n.startswith("assets/flutter_assets/") for n in names):
            raise SystemExit("Missing Flutter assets")
        for abi, machine in ELF_MACHINES.items():
            libs = ["libaries_android.so", "libflutter.so"]
            if "assets/flutter_assets/kernel_blob.bin" not in names:
                libs.append("libapp.so")
            for lib in libs:
                name = f"lib/{abi}/{lib}"
                info = apk.getinfo(name)
                if info.compress_type != 0:
                    raise SystemExit(f"Compressed JNI library {name}")
                with open(path, "rb") as raw:
                    raw.seek(info.header_offset + 26)
                    filename_size, extra_size = struct.unpack("<HH", raw.read(4))
                    if (raw.tell() + filename_size + extra_size) % 16384:
                        raise SystemExit(f"Unaligned ZIP entry {name}")
                data = apk.read(name)
                if data[:6] != b"\x7fELF\x02\x01":
                    raise SystemExit(f"Expected little-endian 64-bit ELF in {name}")
                # Both supported ABIs are ELF64. Check the actual shared object, not just its path.
                if len(data) < 64 or struct.unpack_from("<HH", data, 16) != (3, machine):
                    raise SystemExit(f"Expected a shared library for {abi} in {name}")
                offset = struct.unpack_from("<Q", data, 32)[0]
                size, count = struct.unpack_from("<HH", data, 54)
                loads = [
                    struct.unpack_from("<Q", data, pos + 48)[0]
                    for pos in (offset + size * i for i in range(count))
                    if struct.unpack_from("<I", data, pos)[0] == 1
                ]
                if not loads or min(loads) < 16384:
                    raise SystemExit(f"Unaligned ELF segments in {name}")
                print(f"Verified {name}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="also run Rust and Flutter checks")
    parser.add_argument("--offline", action="store_true", help="use cached Cargo and pub packages")
    parser.add_argument("--verify-apk", type=Path, nargs="+", help="only check the named APK(s)")
    args = parser.parse_args()
    if args.verify_apk:
        for apk_path in args.verify_apk:
            verify_apk(apk_path)
    else:
        build(args.check, args.offline)
