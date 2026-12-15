"""Import one Android signing identity into the branch-restricted GitHub environment."""

import argparse
import base64
from getpass import getpass
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
from urllib.parse import urlencode


REPO = "beiyuge/Aries-AI"
BRANCH = "xuanyu/flutter-rust-preview"
ENVIRONMENT = "flutter-rust-preview"
ENV_PATH = f"environments/{ENVIRONMENT}"
PIN = "ARIES_PREVIEW_CERT_SHA256"
KEY = "ARIES_PREVIEW_KEYSTORE_BASE64"
PASSWORD = "ARIES_PREVIEW_KEYSTORE_PASSWORD"
# Verified using apksigner on the original artifact from Android CI run 49468885774.
BUILD_13 = "7fd515858f4d2e45f64b358d020ea3f0473738fb5223e7f4afbfd8f9099e1632"


def keytool(*args, **passwords):
    binary = shutil.which("keytool")
    if not binary and os.environ.get("JAVA_HOME"):
        binary = shutil.which("keytool", path=str(Path(os.environ["JAVA_HOME"]) / "bin"))
    if not binary:
        raise SystemExit("找不到 keytool。请安装 JDK 17 或更高版本并设置 JAVA_HOME。")
    # Passwords go only to this child. Do not put them in argv, diagnostics or the gh environment.
    result = subprocess.run(
        [binary, "-J-Duser.language=en", "-J-Duser.country=US", "-J-Dfile.encoding=UTF-8", *args],
        env={**os.environ, **passwords}, stdin=subprocess.DEVNULL, capture_output=True,
    )
    if result.returncode:
        raise SystemExit(f"keytool {args[0]} 失败。请检查文件、别名和密码。")
    return result.stdout


def aliases(path, password):
    output = keytool("-list", "-v", "-keystore", path, "-storepass:env", "SOURCE_PASS",
                     SOURCE_PASS=password).decode("utf-8")
    entries = re.split(r"(?m)^Alias name: ", output)[1:]
    return [entry.splitlines()[0] for entry in entries if "\nEntry type: PrivateKeyEntry" in entry]


def export_identity(path, alias, store_pass, key_pass):
    # Wrap only the selected entry in PKCS#12 with a new transport password. The
    # signing key and certificate stay identical. Original passwords stay local.
    password = secrets.token_hex(24)
    source_cert = keytool("-exportcert", "-keystore", path, "-alias", alias,
                          "-storepass:env", "SOURCE_PASS", SOURCE_PASS=store_pass)
    with TemporaryDirectory(prefix="aries-signing-") as folder:
        copy = Path(folder) / "preview.p12"
        keytool("-importkeystore", "-noprompt", "-srckeystore", path, "-srcalias", alias,
                "-srcstorepass:env", "SOURCE_PASS", "-srckeypass:env", "ENTRY_PASS",
                "-destkeystore", copy, "-deststoretype", "PKCS12", "-destalias", "aries-preview",
                "-deststorepass:env", "DEST_PASS", "-destkeypass:env", "DEST_PASS",
                SOURCE_PASS=store_pass, ENTRY_PASS=key_pass, DEST_PASS=password)
        cert = keytool("-exportcert", "-keystore", copy, "-alias", "aries-preview",
                       "-storepass:env", "DEST_PASS", DEST_PASS=password)
        if not cert or cert != source_cert:
            raise SystemExit("导出前后证书不一致，已停止。")
        encoded = base64.b64encode(copy.read_bytes())
    if len(encoded) > 48 * 1024:
        raise SystemExit("所选条目超过 GitHub Secret 的 48 KB 限制。")
    return hashlib.sha256(cert).hexdigest(), encoded, password.encode("ascii")


def gh(*args, data=None, missing_ok=False):
    env = {**os.environ, "GH_HOST": "github.com", "GH_PROMPT_DISABLED": "1"}
    env.pop("GH_DEBUG", None)
    result = subprocess.run(["gh", *args], input=data or b"", capture_output=True, env=env)
    if result.returncode:
        # Never echo gh request bodies, authentication details or secret values.
        status = re.search(rb"HTTP (\d+)", result.stderr)
        if missing_ok and status and status[1] == b"404":
            return b"null"
        reason = f" (HTTP {status[1].decode()})" if status else ""
        raise SystemExit(f"gh {args[0]} {args[1]} 失败{reason}。请检查 gh 登录及仓库管理权限。")
    return result.stdout


def api(path, body=None, *, missing_ok=False):
    route = f"repos/{REPO}/{path}"
    if body is None:
        return json.loads(gh("api", route, missing_ok=missing_ok))
    return gh("api", route, "--method", "POST", "--input", "-", data=json.dumps(body).encode())


def ensure_environment():
    result = api("environments?per_page=100")
    if result["total_count"] != len(result["environments"]):
        raise SystemExit("无法完整核对已有环境，已停止。")
    if not any(e["name"].casefold() == ENVIRONMENT for e in result["environments"]):
        body = {"deployment_branch_policy": {"protected_branches": False, "custom_branch_policies": True}}
        gh("api", f"repos/{REPO}/{ENV_PATH}", "--method", "PUT", "--input", "-",
           data=json.dumps(body).encode())
    policy = api(ENV_PATH).get("deployment_branch_policy") or {}
    if not policy.get("custom_branch_policies"):
        raise SystemExit(f"请先将 {ENVIRONMENT} 的部署范围限制为 {BRANCH} 分支。")
    rules = f"{ENV_PATH}/deployment-branch-policies"
    if api(rules)["total_count"] == 0:
        api(rules, {"type": "branch", "name": BRANCH})
    check = api(rules)
    if check["total_count"] != 1 or [(r["type"], r["name"]) for r in check["branch_policies"]] != [("branch", BRANCH)]:
        raise SystemExit("该环境还允许其他分支或标签，未上传密钥。")


def configure(digest, encoded, password):
    var = api(f"actions/variables/{PIN}", missing_ok=True)
    pin = var["value"] if var is not None else None
    if pin is not None and pin != digest:
        raise SystemExit("仓库已固定另一张签名证书，未修改配置。")
    ensure_environment()
    existing = api(f"{ENV_PATH}/secrets?per_page=100")
    if len(existing["secrets"]) != existing["total_count"]:
        raise SystemExit("无法完整核对环境中的签名配置，已停止。")
    names = {item["name"].upper() for item in existing["secrets"]}
    if pin is None:
        if {KEY, PASSWORD} & names:
            raise SystemExit("环境中有未固定证书的同名密钥，未覆盖。")
        # Create only. A concurrent importer must not replace the pinned identity.
        api("actions/variables", {"name": PIN, "value": digest})
    if api(f"actions/variables/{PIN}")["value"] != digest:
        raise SystemExit("未能确认仓库证书指纹，已停止。")
    if {KEY, PASSWORD} <= names:
        print("相同指纹已配置，保留现有密钥。")
        return
    for name, value in ((PASSWORD, password), (KEY, encoded)):
        # gh uses the environment public key to encrypt stdin before sending it.
        gh("secret", "set", name, "--repo", REPO, "--env", ENVIRONMENT, data=value)
    saved = api(f"{ENV_PATH}/secrets?per_page=100")
    if not {KEY, PASSWORD} <= {item["name"].upper() for item in saved["secrets"]}:
        raise SystemExit("配置尚未完整写入，请用同一证书重试。")
    print("已核对受限环境、证书指纹和两个 Secret 名称。")


def rerun():
    query = urlencode({"event": "push", "branch": BRANCH, "per_page": 1})
    runs = api(f"actions/workflows/ci.yml/runs?{query}")["workflow_runs"]
    if not runs or runs[0]["status"] != "completed":
        print("请在当前任务结束后重新运行本分支的 Android CI。")
        return
    run = runs[0]
    if run["head_branch"] != BRANCH or run["event"] != "push" or run["path"] != ".github/workflows/ci.yml":
        raise SystemExit("未找到预期的预览版工作流，未触发重跑。")
    gh("run", "rerun", str(run["id"]), "--repo", REPO)
    print("已请求重新构建。", run["html_url"])


def main():
    parser = argparse.ArgumentParser(description="将本机签名导入 beiyuge/Aries-AI 的受限 Actions 环境。")
    parser.add_argument("keystore", nargs="?", type=Path, help=".jks、.keystore 或 .p12 路径")
    parser.add_argument("--check", action="store_true", help="只在本机核对证书，不连接 GitHub")
    args = parser.parse_args()
    if not sys.stdin.isatty():
        raise SystemExit("请在交互式终端运行，避免密码回显。")
    if not args.check and not shutil.which("gh"):
        raise SystemExit("请安装 GitHub CLI，并先运行 gh auth login。")
    path = args.keystore or Path(input("签名文件路径 > ").strip().strip("\"'"))
    path = path.expanduser().resolve()
    if not path.is_file():
        raise SystemExit("找不到签名文件。")
    store_pass = getpass("密钥库密码 > ")
    choices = aliases(path, store_pass)
    if not choices:
        raise SystemExit("这个文件没有可以签名的私钥条目。")
    alias = choices[0]
    if len(choices) > 1:
        for i, name in enumerate(choices, 1):
            print(i, name)
        selection = input("选择要导入的别名编号 > ").strip()
        if not selection.isdecimal() or not 1 <= int(selection) <= len(choices):
            raise SystemExit("编号无效。")
        alias = choices[int(selection) - 1]
    key_pass = getpass("条目密码（与密钥库密码相同可直接回车） > ") or store_pass
    digest, encoded, password = export_identity(path, alias, store_pass, key_pass)
    print("签名证书 SHA-256", digest)
    if digest != BUILD_13:
        print("此证书与 Actions 第 13 次安装包不同，无法直接覆盖该版本。")
    if args.check:
        return
    print(f"将为 {REPO} 的 {ENVIRONMENT} 环境导入所选签名，限定分支 {BRANCH}。")
    if input("确认用此证书签署后续预览版并重新构建？输入 YES 继续 > ").strip() != "YES":
        raise SystemExit("已取消，没有上传。")
    configure(digest, encoded, password)
    rerun()


if __name__ == "__main__":
    try:
        main()
    except OSError as error:
        raise SystemExit(f"本地文件或程序不可用（错误代码 {error.errno}）。") from None
    except (KeyboardInterrupt, EOFError):
        raise SystemExit("已中止。") from None
