"""Calculate GitHub release outputs from stable tags and F-Droid's Gradle literals."""

import re
import subprocess
import sys
from pathlib import Path

GRADLE = Path("app/build.gradle.kts")
STABLE_STEP = 100
ABI_COUNT = 3
# Keep even the highest beta code below the lowest next-stable code.
MAX_BETAS = (STABLE_STEP - ABI_COUNT) // ABI_COUNT
CORE = r"[0-9]+\.[0-9]+\.[0-9]+"


def git(*args):
    return subprocess.check_output(["git", *args], text=True)


def parts(version):
    return tuple(map(int, version.split(".")))


def literals(source):
    # F-Droid inspects the tagged file, independently of the APK build overrides.
    actual_name = re.search(r'^\s*versionName = "([0-9.]+)"\s*$', source, re.M)
    actual_code = re.search(r"^\s*versionCode = ([0-9]+)\s*$", source, re.M)
    if not actual_name or not actual_code:
        raise ValueError(f"Missing versionName or versionCode literal in {GRADLE}")
    return actual_name[1], int(actual_code[1])


def beta_version(previous, tags, requested):
    major, minor, patch = parts(previous)
    target = f"{major}.{minor}.{patch + 1}"
    number = None
    if requested:
        match = re.fullmatch(rf"v?({CORE})-beta\.([1-9][0-9]*)", requested)
        if not match:
            raise ValueError("Expected a beta version such as 0.2.7-beta.1")
        target, number = match[1], int(match[2])
        if parts(target) <= parts(previous):
            raise ValueError("Beta target must be newer than the last stable release")

    pattern = re.compile(rf"v{re.escape(target)}-beta\.([0-9]+)")
    last = max((int(m[1]) for tag in tags if (m := pattern.fullmatch(tag))), default=0)
    if number is None:
        number = last + 1
    if number <= last:
        raise ValueError(f"Beta must advance past v{target}-beta.{last}")
    if number > MAX_BETAS:
        raise ValueError(f"At most {MAX_BETAS} betas fit before the next stable release")
    return f"{target}-beta.{number}", ABI_COUNT * number


def stable_version(previous, branch):
    # A new major/minor starts at the requested patch. Otherwise advance one patch.
    match = re.search(r"([0-9]+)\.([0-9]+)(?:\.([0-9]+))?", branch)
    if not match:
        raise ValueError("Expected a release branch such as v0.2.7 or release/v0.2.7")
    major, minor, patch = map(int, match.groups("0"))
    old_major, old_minor, old_patch = parts(previous)
    if (major, minor) < (old_major, old_minor):
        raise ValueError(f"Release must advance past v{previous}")
    if (major, minor) == (old_major, old_minor):
        patch = old_patch + 1
    return f"{major}.{minor}.{patch}"


def calculate(channel, ref):
    tags = git("tag", "--list", "v*").splitlines()
    stable = [tag[1:] for tag in tags if re.fullmatch(rf"v{CORE}", tag)]
    if not stable:
        raise ValueError("No stable tags found. Fetch all tags before calculating versions.")
    previous = max(stable, key=parts)
    base = literals(git("show", f"refs/tags/v{previous}:{GRADLE}"))
    if base[0] != previous:
        raise ValueError(f"Tag v{previous} does not match its Gradle versionName {base[0]}")

    if channel == "beta":
        version, increment = beta_version(previous, tags, ref)
        expected = base
    else:
        version = stable_version(previous, ref)
        increment = STABLE_STEP
        expected = version, base[1] + increment

    current = literals(GRADLE.read_text())
    if current != expected:
        raise ValueError(
            f"{GRADLE} must declare {expected[0]} ({expected[1]}), found {current[0]} ({current[1]})"
        )
    return version, base[1] + increment


if __name__ == "__main__":
    if len(sys.argv) != 3 or sys.argv[1] not in ("beta", "stable"):
        sys.exit('Usage: versions.py beta "<optional version>" | stable "<branch>"')
    try:
        version, code = calculate(*sys.argv[1:])
    except ValueError as error:
        sys.exit(f"::error::{error}")
    print(f"tag=v{version}")
    print(f"version_name={version}")
    print(f"version_code={code}")
    print(f"version_base={code - ABI_COUNT}")
