#!/usr/bin/env python3
"""Check whether a LensCast version is released on GitHub and on F-Droid.

With no version arguments the latest stable GitHub release is detected
automatically (the /releases/latest endpoint excludes drafts and
pre-releases, so betas never satisfy it). Pass one or more versions —
``0.2.6``, ``v0.2.6`` or ``0.2.7-beta.1`` — as positional arguments or
repeated ``--version`` flags to check specific releases instead.

Each version is also tracked through the upstream pipeline — fdroiddata
recipe ``Builds`` entries, then the F-Droid buildserver (current/last
cycle success and failure lists), then the published repo — so "not on
F-Droid yet" distinguishes waiting for a build from a failed build.
Those diagnostics degrade to "unknown" on fetch errors and never affect
the exit code; --no-fdroiddata skips them.

Exit codes: 0 = every checked version is released, 1 = at least one
checked version is missing somewhere, 2 = network/API/usage error.
"""

from __future__ import annotations

import argparse
import datetime
import json
import os
import re
import sys
import urllib.error
import urllib.request

DEFAULT_REPO = "raulshma/lenscast"
DEFAULT_PACKAGE_ID = "com.raulshma.lenscast"
DEFAULT_GITHUB_BASE_URL = "https://api.github.com"
DEFAULT_FDROID_BASE_URL = "https://f-droid.org"
DEFAULT_FDROIDDATA_BASE_URL = "https://gitlab.com/fdroid/fdroiddata"
USER_AGENT = "lenscast-check-releases"

CORE = r"[0-9]+\.[0-9]+\.[0-9]+"
VERSION_PATTERN = re.compile(rf"v?({CORE}(?:-beta\.[0-9]+)?)")
STABLE_PATTERN = re.compile(rf"{CORE}")


class CheckError(Exception):
    """A network, API or usage problem (exit code 2)."""


def normalize_version(value):
    match = VERSION_PATTERN.fullmatch(value.strip())
    if not match:
        raise CheckError(
            f"Invalid version {value!r}: expected e.g. 0.2.6, v0.2.6 or 0.2.7-beta.1"
        )
    return match[1]


def parts(version):
    core = version.split("-", 1)[0]
    return tuple(map(int, core.split(".")))


def is_stable(version):
    return STABLE_PATTERN.fullmatch(version) is not None


def fetch_bytes(url, token=None, timeout=30):
    """GET a document; return None on 404 so callers can treat it as absent."""
    request = urllib.request.Request(
        url,
        headers={
            "Accept": "application/vnd.github+json",
            "User-Agent": USER_AGENT,
        },
    )
    if token:
        request.add_header("Authorization", f"Bearer {token}")
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return response.read()
    except urllib.error.HTTPError as error:
        if error.code == 404:
            return None
        raise CheckError(f"GET {url} failed: HTTP {error.code} {error.reason}") from error
    except (urllib.error.URLError, TimeoutError) as error:
        raise CheckError(f"GET {url} failed: {error}") from error


def fetch_json(url, token=None, timeout=30):
    raw = fetch_bytes(url, token, timeout)
    if raw is None:
        return None
    try:
        return json.loads(raw)
    except (UnicodeDecodeError, json.JSONDecodeError) as error:
        raise CheckError(f"GET {url} returned invalid JSON: {error}") from error


def fetch_text(url, timeout=30):
    raw = fetch_bytes(url, None, timeout)
    if raw is None:
        return None
    return raw.decode("utf-8", errors="replace")


def parse_github_release(payload):
    if payload is None:
        return None
    tag = payload.get("tag_name", "")
    match = VERSION_PATTERN.fullmatch(tag or "")
    return {
        "version": match[1] if match else tag.lstrip("v"),
        "tag": tag,
        "prerelease": bool(payload.get("prerelease")),
        "draft": bool(payload.get("draft")),
        "published_at": payload.get("published_at"),
        "url": payload.get("html_url"),
    }


def parse_fdroid_packages(payload):
    """Map versionName -> sorted versionCodes, ignoring unusable entries."""
    versions = {}
    for package in payload.get("packages", []) if payload else []:
        name = package.get("versionName", "")
        code = package.get("versionCode")
        if not name or not isinstance(code, int):
            continue
        versions.setdefault(name, []).append(code)
    return {name: sorted(codes) for name, codes in versions.items()}


def latest_version(versions):
    if not versions:
        return None
    parseable = [name for name in versions if VERSION_PATTERN.fullmatch(name)]
    if not parseable:
        return None
    return max(parseable, key=parts)


def parse_fdroiddata(text):
    """Extract Builds versionCodes and CurrentVersion from a recipe YAML.

    Deliberately line-based (no YAML dependency): it only needs the
    ``- versionName:`` / ``versionCode:`` pairs under Builds plus the
    CurrentVersion trailer, which is all the pipeline stage relies on.
    """
    parsed = {
        "present": text is not None,
        "current_version": None,
        "current_version_code": None,
        "builds": {},
        "error": None,
    }
    if text is None:
        return parsed
    name = None
    for line in text.splitlines():
        match = re.match(r"\s*-\s*versionName:\s*(\S+)", line)
        if match:
            name = match[1].strip("'\"")
            parsed["builds"].setdefault(name, [])
            continue
        match = re.match(r"CurrentVersion:\s*(\S+)", line)
        if match:
            parsed["current_version"] = match[1].strip("'\"")
            continue
        match = re.match(r"CurrentVersionCode:\s*([0-9]+)", line)
        if match:
            parsed["current_version_code"] = int(match[1])
            continue
        match = re.match(r"\s*versionCode:\s*([0-9]+)", line)
        if match and name:
            parsed["builds"][name].append(int(match[1]))
    parsed["builds"] = {
        version: sorted(set(codes)) for version, codes in parsed["builds"].items()
    }
    return parsed


def status_codes(payload, key, package_id):
    codes = set()
    for entry in (payload or {}).get(key, []):
        if isinstance(entry, (list, tuple)) and len(entry) == 2:
            app, code = entry
            if app == package_id and isinstance(code, int):
                codes.add(code)
    return codes


def fetch_diagnostics(fdroid_base, fdroiddata_base, package_id, timeout):
    """Best-effort fdroiddata + buildserver state; failures degrade to errors."""
    try:
        recipe_url = f"{fdroiddata_base}/-/raw/master/metadata/{package_id}.yml"
        fdroiddata = parse_fdroiddata(fetch_text(recipe_url, timeout))
    except CheckError as error:
        fdroiddata = parse_fdroiddata(None)
        fdroiddata["error"] = str(error)

    buildserver = {
        "running_success": [],
        "running_failed": [],
        "last_success": [],
        "last_failed": [],
        "running_started_at": None,
        "running_success_total": 0,
        "running_failed_total": 0,
        "running_last_completed": None,
        "last_duration_hours": None,
        "last_success_total": 0,
        "last_failed_total": 0,
        "error": None,
    }
    try:
        running = fetch_json(f"{fdroid_base}/repo/status/running.json", None, timeout)
        last = fetch_json(f"{fdroid_base}/repo/status/build.json", None, timeout)
        buildserver["running_success"] = sorted(
            status_codes(running, "successfulBuildIds", package_id)
        )
        buildserver["running_failed"] = sorted(
            status_codes(running, "failedBuilds", package_id)
        )
        buildserver["last_success"] = sorted(
            status_codes(last, "successfulBuildIds", package_id)
        )
        buildserver["last_failed"] = sorted(
            status_codes(last, "failedBuilds", package_id)
        )
        if running:
            buildserver["running_started_at"] = running.get("startTimestamp")
            successes = running.get("successfulBuildIds") or []
            buildserver["running_success_total"] = len(successes)
            buildserver["running_failed_total"] = len(running.get("failedBuilds") or [])
            if successes:
                app, code = successes[-1]
                buildserver["running_last_completed"] = f"{app}:{code}"
        if last:
            buildserver["last_success_total"] = len(last.get("successfulBuildIds") or [])
            buildserver["last_failed_total"] = len(last.get("failedBuilds") or [])
            if last.get("startTimestamp") and last.get("endTimestamp"):
                span = last["endTimestamp"] - last["startTimestamp"]
                buildserver["last_duration_hours"] = round(span / 3_600_000, 1)
    except CheckError as error:
        buildserver["error"] = str(error)
    return {"fdroiddata": fdroiddata, "buildserver": buildserver}


def build_report(repo, package_id, latest_stable, fdroid_versions, checks, diagnostics=None):
    fdroid_latest = latest_version(fdroid_versions)
    return {
        "repo": repo,
        "package_id": package_id,
        "github_latest_stable": latest_stable,
        "fdroid_latest": (
            {"version": fdroid_latest, "version_codes": fdroid_versions[fdroid_latest]}
            if fdroid_latest
            else None
        ),
        "checks": checks,
        "all_released": all(c["on_github"] and c["on_fdroid"] for c in checks),
        "fdroiddata": (
            {
                "present": diagnostics["fdroiddata"]["present"],
                "current_version": diagnostics["fdroiddata"]["current_version"],
                "current_version_code": diagnostics["fdroiddata"]["current_version_code"],
                "error": diagnostics["fdroiddata"]["error"],
            }
            if diagnostics
            else None
        ),
        "buildserver": diagnostics["buildserver"] if diagnostics else None,
    }


def github_release_url(base, repo, tag):
    return f"{base}/repos/{repo}/releases/tags/{tag}"


def pipeline_stage(published_codes, fdroiddata_codes, buildserver):
    if published_codes:
        return "published"
    if buildserver is None or buildserver.get("error"):
        return "unknown"
    known = set(published_codes) | set(fdroiddata_codes)
    if known & set(buildserver["running_failed"] + buildserver["last_failed"]):
        return "build-failed"
    if known & set(buildserver["running_success"] + buildserver["last_success"]):
        return "built-awaiting-publish"
    if fdroiddata_codes:
        return "awaiting-build"
    return "not-in-fdroiddata"


def check_version(version, github, fdroid_versions, diagnostics=None):
    release = parse_github_release(github)
    published_codes = fdroid_versions.get(version, [])
    fdroiddata_codes = []
    buildserver = None
    if diagnostics:
        fdroiddata_codes = diagnostics["fdroiddata"]["builds"].get(version, [])
        buildserver = diagnostics["buildserver"]
    stage = pipeline_stage(published_codes, fdroiddata_codes, buildserver)
    known = set(published_codes) | set(fdroiddata_codes)
    if buildserver and not buildserver.get("error"):
        success_codes = sorted(
            known & set(buildserver["running_success"] + buildserver["last_success"])
        )
        failed_codes = sorted(
            known & set(buildserver["running_failed"] + buildserver["last_failed"])
        )
    else:
        success_codes, failed_codes = [], []
    stages = {
        "github": release is not None,
        # Published implies a recipe entry existed, even if it is unreachable now.
        "fdroiddata": bool(fdroiddata_codes or published_codes),
        "buildserver": stage in ("built-awaiting-publish", "published"),
        "fdroid": bool(published_codes),
    }
    return {
        "version": version,
        "on_github": release is not None,
        "github": release,
        "on_fdroid": bool(published_codes),
        "fdroid_version_codes": published_codes,
        "in_fdroiddata": bool(fdroiddata_codes),
        "fdroiddata_version_codes": fdroiddata_codes,
        "stage": stage,
        "stages": stages,
        "progress_completed": sum(stages.values()),
        "progress_total": len(stages),
        "buildserver_successful_codes": success_codes,
        "buildserver_failed_codes": failed_codes,
    }


def fmt_ts(ms):
    moment = datetime.datetime.fromtimestamp(ms / 1000, datetime.timezone.utc)
    return moment.strftime("%Y-%m-%d %H:%M UTC")


def fmt_ago(ms):
    moment = datetime.datetime.fromtimestamp(ms / 1000, datetime.timezone.utc)
    seconds = (datetime.datetime.now(datetime.timezone.utc) - moment).total_seconds()
    if seconds < 3600:
        return f"{round(seconds / 60)}m ago"
    if seconds < 48 * 3600:
        return f"{seconds / 3600:.1f}h ago"
    return f"{seconds / 86400:.1f}d ago"


def progress_bar(completed, total, width=12):
    filled = round(completed / total * width) if total else 0
    return "█" * filled + "░" * (width - filled)


def codes_text(codes):
    return ", ".join(str(c) for c in codes)


def next_step(check, package_id):
    stage = check["stage"]
    if stage == "published":
        return "done — released on F-Droid"
    if not check["on_github"]:
        return "publish the GitHub release/tag first"
    if stage == "unknown":
        return "retry when fdroiddata/buildserver are reachable"
    if stage == "build-failed":
        return (
            f"fix the build failure (logs: "
            f"monitor.f-droid.org/builds/log/{package_id}/<code>); "
            f"it retries in a later cycle"
        )
    if stage == "built-awaiting-publish":
        return "wait for this cycle's publish → index → deploy steps"
    if stage == "awaiting-build":
        return (
            "wait for the buildserver to reach it (descending app-id order, "
            "from the cycle's fdroiddata snapshot)"
        )
    return "wait for the checkupdates bot to add Builds entries in fdroiddata"


def describe_github(release):
    if release is None:
        return "missing"
    kind = "draft" if release["draft"] else "pre-release" if release["prerelease"] else "stable"
    when = (release["published_at"] or "")[:10]
    return f"{release['tag']} ({kind}{f', {when}' if when else ''})"


def print_progress_block(check, report, label):
    bar = progress_bar(check["progress_completed"], check["progress_total"])
    print(f"{label} — progress {check['progress_completed']}/{check['progress_total']} {bar}")
    mark = "✓" if check["on_github"] else "○"
    print(f"  {mark} GitHub      {describe_github(check['github'])}")
    data = report["fdroiddata"]
    if data["error"] and check["on_fdroid"]:
        mark, detail = "✓", "yes (published; recipe unreachable)"
    elif data["error"]:
        mark, detail = "?", "unknown"
    elif check["in_fdroiddata"]:
        mark = "✓"
        detail = f"Builds {codes_text(check['fdroiddata_version_codes'])}"
    elif data["present"]:
        mark, detail = "○", "no Builds entry for this version"
    else:
        mark, detail = "○", "no recipe found"
    print(f"  {mark} fdroiddata  {detail}")
    stage = check["stage"]
    if stage == "published":
        mark, detail = "✓", "built & published"
    elif stage == "built-awaiting-publish":
        mark = "✓"
        detail = f"built ({codes_text(check['buildserver_successful_codes'])}), awaiting publish"
    elif stage == "build-failed":
        mark = "✗"
        detail = f"FAILED (codes {codes_text(check['buildserver_failed_codes'])})"
    elif stage == "awaiting-build":
        mark, detail = "○", "not attempted yet"
    elif stage == "not-in-fdroiddata":
        mark, detail = "○", "— (nothing to build yet)"
    else:
        mark, detail = "?", "unknown"
    print(f"  {mark} Buildserver {detail}")
    latest = report["fdroid_latest"]["version"] if report["fdroid_latest"] else "none"
    if check["on_fdroid"]:
        mark, detail = "✓", f"released ({codes_text(check['fdroid_version_codes'])})"
    else:
        mark, detail = "○", f"MISSING (latest {latest})"
    print(f"  {mark} F-Droid     {detail}")
    print(f"  → next: {next_step(check, report['package_id'])}")
    print()


def print_report(report, auto_version):
    latest = report["github_latest_stable"]
    if latest:
        print(f"GitHub latest stable: {describe_github(latest)}  ({latest['url']})")
    fdroid_latest = report["fdroid_latest"]
    if fdroid_latest:
        codes = ", ".join(str(c) for c in fdroid_latest["version_codes"])
        print(f"F-Droid latest:       {fdroid_latest['version']} (codes {codes})")
    else:
        print("F-Droid latest:       none found")
    diagnostics = report.get("fdroiddata") is not None
    if diagnostics:
        data = report["fdroiddata"]
        if data["error"]:
            print(f"fdroiddata:           unknown ({data['error']})")
        elif data["present"]:
            print(
                f"fdroiddata recipe:    CurrentVersion {data['current_version']} "
                f"({data['current_version_code']})"
            )
        else:
            print("fdroiddata recipe:    none found")
        buildserver = report.get("buildserver") or {}
        if buildserver.get("error"):
            print(f"Buildserver cycle:    unknown ({buildserver['error']})")
        elif buildserver.get("running_started_at"):
            line = (
                f"Buildserver cycle:    running since {fmt_ts(buildserver['running_started_at'])} "
                f"({fmt_ago(buildserver['running_started_at'])}) · "
                f"{buildserver['running_success_total']} built · "
                f"{buildserver['running_failed_total']} failed"
            )
            if buildserver["running_last_completed"]:
                line += f" · last completed {buildserver['running_last_completed']}"
            print(line)
            if buildserver["last_duration_hours"] is not None:
                print(
                    f"                      last cycle: {buildserver['last_success_total']} built, "
                    f"{buildserver['last_failed_total']} failed "
                    f"in {buildserver['last_duration_hours']}h"
                )
    print()
    for check in report["checks"]:
        if check["version"] == auto_version:
            label = f"{check['version']} (latest stable)"
        else:
            label = check["version"]
        if diagnostics:
            print_progress_block(check, report, label)
            continue
        fdroid = (
            f"released ({codes_text(check['fdroid_version_codes'])})"
            if check["on_fdroid"]
            else "MISSING"
        )
        print(f"{label}: github {describe_github(check['github'])} · fdroid {fdroid}")
    if diagnostics:
        pass
    else:
        print()
    if report["all_released"]:
        names = ", ".join(c["version"] for c in report["checks"])
        print(f"OK: {names} released on GitHub and F-Droid.")
    else:
        missing = [
            c["version"]
            for c in report["checks"]
            if not (c["on_github"] and c["on_fdroid"])
        ]
        print(f"NOT RELEASED: {', '.join(missing)} (see above).")


def expand_version_options(argv):
    """Rewrite ``--version X`` as a positional ``X``, in place.

    argparse cannot resume a ``nargs="*"`` positional after an option, so
    ``check_releases.py 0.2.5 --version 0.2.6 0.2.4`` would otherwise fail.
    Expanding in place keeps the user's original ordering.
    """
    expanded = []
    end_of_options = False
    index = 0
    while index < len(argv):
        arg = argv[index]
        if not end_of_options and arg == "--":
            end_of_options = True
            expanded.append(arg)
        elif not end_of_options and arg == "--version":
            if index + 1 >= len(argv):
                raise CheckError("--version requires a value")
            expanded.append(argv[index + 1])
            index += 1
        elif not end_of_options and arg.startswith("--version="):
            expanded.append(arg.split("=", 1)[1])
        else:
            expanded.append(arg)
        index += 1
    return expanded


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="Check whether a version is released on GitHub and F-Droid.",
        epilog="Exit codes: 0 = all checked versions released, "
        "1 = a checked version is missing, 2 = network/API/usage error.",
    )
    parser.add_argument(
        "versions",
        nargs="*",
        metavar="VERSION",
        help="Version to check (0.2.6, v0.2.6, 0.2.7-beta.1), or --version VERSION "
        "repeated. With none, the latest stable GitHub release is checked.",
    )
    parser.add_argument("--repo", default=DEFAULT_REPO, help=f"GitHub owner/repo (default: {DEFAULT_REPO})")
    parser.add_argument(
        "--package-id", default=DEFAULT_PACKAGE_ID, help=f"F-Droid package id (default: {DEFAULT_PACKAGE_ID})"
    )
    parser.add_argument(
        "--no-fdroiddata",
        action="store_true",
        help="Skip the fdroiddata recipe/buildserver pipeline check (GitHub + published F-Droid only)",
    )
    parser.add_argument("--github-base-url", default=DEFAULT_GITHUB_BASE_URL, help=argparse.SUPPRESS)
    parser.add_argument("--fdroid-base-url", default=DEFAULT_FDROID_BASE_URL, help=argparse.SUPPRESS)
    parser.add_argument("--fdroiddata-base-url", default=DEFAULT_FDROIDDATA_BASE_URL, help=argparse.SUPPRESS)
    parser.add_argument("--timeout", type=float, default=30, help="Per-request timeout in seconds (default: 30)")
    parser.add_argument("--json", action="store_true", help="Print machine-readable JSON instead of text")
    if argv is None:
        argv = sys.argv[1:]
    try:
        argv = expand_version_options(list(argv))
    except CheckError as error:
        parser.exit(2, f"error: {error}\n")
    args = parser.parse_args(argv)

    try:
        requested = []
        for value in args.versions:
            normalized = normalize_version(value)
            if normalized not in requested:
                requested.append(normalized)

        token = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN")
        github_base = args.github_base_url.rstrip("/")
        fdroid_base = args.fdroid_base_url.rstrip("/")

        latest_payload = fetch_json(
            f"{github_base}/repos/{args.repo}/releases/latest", token, args.timeout
        )
        latest_stable = parse_github_release(latest_payload)

        targets = requested
        auto_version = None
        if not targets:
            if latest_stable is None:
                raise CheckError(f"No stable release found for {args.repo}")
            targets = [latest_stable["version"]]
            auto_version = latest_stable["version"]

        fdroid_payload = fetch_json(
            f"{fdroid_base}/api/v1/packages/{args.package_id}", None, args.timeout
        )
        if fdroid_payload is None:
            raise CheckError(
                f"Package {args.package_id} not found on F-Droid ({fdroid_base})"
            )
        fdroid_versions = parse_fdroid_packages(fdroid_payload)

        diagnostics = None
        if not args.no_fdroiddata:
            diagnostics = fetch_diagnostics(
                fdroid_base,
                args.fdroiddata_base_url.rstrip("/"),
                args.package_id,
                args.timeout,
            )

        checks = []
        for version in targets:
            if version == auto_version:
                payload = latest_payload
            else:
                payload = fetch_json(
                    github_release_url(github_base, args.repo, f"v{version}"),
                    token,
                    args.timeout,
                )
            checks.append(check_version(version, payload, fdroid_versions, diagnostics))

        report = build_report(
            args.repo, args.package_id, latest_stable, fdroid_versions, checks, diagnostics
        )
    except CheckError as error:
        parser.exit(2, f"error: {error}\n")

    if args.json:
        print(json.dumps(report, indent=2))
    else:
        print_report(report, auto_version)
    return 0 if report["all_released"] else 1


if __name__ == "__main__":
    sys.exit(main())
