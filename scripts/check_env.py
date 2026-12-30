"""Check the Android build environment. Installation is always explicit."""

import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
WINDOWS = os.name == "nt"
JAR_SHA256 = "81a82aaea5abcc8ff68b3dfcb58b3c3c429378efd98e7433460610fecd7ae45f"
PACKAGES = {
    "platforms;android-36": "platforms/android-36/android.jar",
    "build-tools;35.0.0": "build-tools/35.0.0/aapt2" + (".exe" if WINDOWS else ""),
    "platform-tools": "platform-tools/adb" + (".exe" if WINDOWS else ""),
}


def check_java():
    home = os.environ.get("JAVA_HOME")
    for tool in ("java", "javac"):
        command = str(Path(home) / "bin" / tool) if home else tool
        executable = shutil.which(command)
        if not executable:
            sys.exit(f"Missing {tool}. Set JAVA_HOME to a JDK (recommended: 21).")
        result = subprocess.run([executable, "-version"], capture_output=True, check=True)
        version = (result.stdout + result.stderr).decode(errors="replace")
        major = re.search(r'^(?:(?:openjdk|java) version "|javac )(\d+)', version, re.MULTILINE)
        if not major or not 17 <= int(major[1]) <= 23:
            sys.exit(f"Use JDK 17 through 23 for this Wrapper. Check {tool} -version.")
        print(f"{tool} {major[1]}")


def sdk_path():
    home = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    local = ROOT / "local.properties"
    if local.is_file():
        for line in local.read_text(encoding="utf-8-sig").splitlines():
            if line.strip().startswith("sdk.dir="):
                raw = line.split("=", 1)[1].strip()
                path = Path(raw.replace("\\:", ":").replace("\\\\", "\\").replace("\\ ", " "))
                if home and Path(home).resolve() != path.resolve():
                    sys.exit("ANDROID_HOME and local.properties point to different SDKs.")
                return path
    if not home:
        sys.exit("Set ANDROID_HOME or create local.properties with sdk.dir=...")
    return Path(home)


def install(sdk, package):
    tools = sdk / "cmdline-tools/latest/bin"
    cli = tools / ("android.exe" if WINDOWS else "android")
    manager = tools / ("sdkmanager.bat" if WINDOWS else "sdkmanager")
    if cli.is_file():
        command = [str(cli), "--no-metrics", f"--sdk={sdk}", "sdk", "install", package]
    elif manager.is_file() and not WINDOWS:
        command = [str(manager), f"--sdk_root={sdk}", package]
    elif manager.is_file():
        sys.exit("Install via Android Studio or update Command-line Tools to include android.exe.")
    else:
        sys.exit("Install Android SDK Command-line Tools (latest) in ANDROID_HOME first.")
    subprocess.run(command, check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--install-sdk", action="store_true", help="install missing SDK packages")
    args = parser.parse_args()
    check_java()
    jar = ROOT / "gradle/wrapper/gradle-wrapper.jar"
    if not jar.is_file() or hashlib.sha256(jar.read_bytes()).hexdigest() != JAR_SHA256:
        sys.exit("Missing or unexpected Gradle Wrapper JAR. Check official Gradle checksums.")
    print("Gradle Wrapper JAR checksum OK")
    sdk = sdk_path()
    missing = []
    for package, marker in PACKAGES.items():
        if args.install_sdk and not (sdk / marker).is_file():
            install(sdk, package)
        if (sdk / marker).is_file():
            print(f"{package} OK")
        else:
            missing.append(package)
    if missing:
        sys.exit("Missing SDK packages: " + ", ".join(missing) + ". Try --install-sdk.")


if __name__ == "__main__":
    main()
