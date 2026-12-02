"""Verify the three offline Native build artifacts without modifying them."""

import argparse
import hashlib
from pathlib import Path
import re
import subprocess
from xml.etree import ElementTree
from zipfile import BadZipFile, ZipFile

ANDROID = "{http://schemas.android.com/apk/res/android}"
APP_ID = "com.disnana.mane_chan.native"
APP_LABEL = "マネーちゃん Native（実験版）"
ABIS = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
JAR_SIGNATURE = re.compile(r"META-INF/(SIG-[^/]+|[^/]+\.(SF|RSA|DSA|EC))", re.IGNORECASE)
APK_SIGNING_BLOCK_MAGIC = b"APK Sig Block 42"


def output(*command: str | Path) -> str:
    return subprocess.check_output(command, text=True, encoding="utf-8").strip()


def verify_archive(path: Path, bundle: bool, unsigned: bool) -> None:
    with ZipFile(path) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)) or archive.testzip() is not None:
            raise ValueError(f"{path.name}: invalid ZIP entries")
        prefix = "base/lib" if bundle else "lib"
        expected = {f"{prefix}/{abi}/libmane_finance.so" for abi in ABIS}
        actual = {name for name in names if name.startswith(f"{prefix}/") and name.endswith("/libmane_finance.so")}
        if actual != expected:
            raise ValueError(f"{path.name}: unexpected Rust library entries {sorted(actual)}")
        if unsigned and any(JAR_SIGNATURE.fullmatch(name) for name in names):
            raise ValueError(f"{path.name}: JAR signature metadata present")
        if unsigned and not bundle:
            with path.open("rb") as apk:
                apk.seek(archive.start_dir - len(APK_SIGNING_BLOCK_MAGIC))
                if apk.read(len(APK_SIGNING_BLOCK_MAGIC)) == APK_SIGNING_BLOCK_MAGIC:
                    raise ValueError(f"{path.name}: APK signing block present")


def verify_apk(path: Path, tools: Path, debug: bool) -> None:
    verify_archive(path, bundle=False, unsigned=not debug)
    badging = output(tools / "aapt", "dump", "badging", path)
    lines = badging.splitlines()
    if not badging.startswith(f"package: name='{APP_ID}' ") or f"application-label:'{APP_LABEL}'" not in lines:
        raise ValueError(f"{path.name}: unexpected app ID or label")
    sdk = re.search(r"^sdkVersion:'(\d+)'$", badging, re.MULTILINE)
    if sdk is None or int(sdk[1]) > 29:
        raise ValueError(f"{path.name}: requires an SDK newer than Android 10")
    if ("application-debuggable" in lines) != debug:
        raise ValueError(f"{path.name}: unexpected debuggable flag")
    output(tools / "zipalign", "-c", "-P", "16", "4", path)
    if debug:
        signature = output(tools / "apksigner", "verify", "--print-certs", path)
        certificates = re.findall(r"^Signer #\d+ certificate DN: (.+)$", signature, re.MULTILINE)
        if certificates != ["CN=Android Debug, O=Android, C=US"]:
            raise ValueError(f"{path.name}: expected one Android Debug signing certificate")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build-tools", type=Path, required=True)
    parser.add_argument("--bundletool", type=Path, required=True)
    parser.add_argument("debug_apk", type=Path)
    parser.add_argument("release_apk", type=Path)
    parser.add_argument("release_bundle", type=Path)
    args = parser.parse_args()
    try:
        verify_apk(args.debug_apk, args.build_tools, debug=True)
        verify_apk(args.release_apk, args.build_tools, debug=False)
        bundle = args.release_bundle
        verify_archive(bundle, bundle=True, unsigned=True)
        tool = ("java", "-jar", args.bundletool)
        output(*tool, "validate", f"--bundle={bundle}")
        manifest = ElementTree.fromstring(output(*tool, "dump", "manifest", f"--bundle={bundle}", "--module=base"))
        sdk = manifest.find("uses-sdk")
        app = manifest.find("application")
        if manifest.get("package") != APP_ID or app is None or app.get(ANDROID + "label") != APP_LABEL:
            raise ValueError(f"{bundle.name}: unexpected app ID or label")
        if sdk is None or int(sdk.get(ANDROID + "minSdkVersion", "30")) > 29:
            raise ValueError(f"{bundle.name}: requires an SDK newer than Android 10")
        if app.get(ANDROID + "debuggable", "false") != "false":
            raise ValueError(f"{bundle.name}: unexpected debuggable flag")
        for path in (args.debug_apk, args.release_apk, bundle):
            with path.open("rb") as artifact:
                digest = hashlib.file_digest(artifact, "sha256").hexdigest()
            print(f"{digest}  {path.name}  ({path.stat().st_size} bytes)")
    except (ValueError, OSError, BadZipFile, ElementTree.ParseError, subprocess.CalledProcessError) as error:
        raise SystemExit(str(error)) from error


if __name__ == "__main__":
    main()
