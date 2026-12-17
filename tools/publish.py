"""Build, freeze and publish selected Stonecutter targets."""
import argparse
import contextlib
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import zipfile

from release_files import ReleaseError, VERSION, checksums, filename, inspect_jar, sha

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "build" / "publishing"
PLATFORMS = ("modrinth", "curseforge")
TOKENS = {name: f"{name.upper()}_TOKEN" for name in PLATFORMS}
UA = "FrogBishop/Area-Hints-Reimagined publisher"


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def api(method, route, token, body=None, missing=False):
    url = "https://api.modrinth.com/" + route
    data = None if body is None else json.dumps(body, ensure_ascii=False).encode()
    req = urllib.request.Request(url, data=data, method=method, headers={
        "User-Agent": UA, "Authorization": token, "Content-Type": "application/json"})
    for attempt in range(3):
        try:
            with urllib.request.build_opener(NoRedirect()).open(req, timeout=40) as response:
                payload = response.read()
                return json.loads(payload) if payload else None
        except urllib.error.HTTPError as error:
            if error.code == 404 and missing:
                return None
            if attempt == 2 or error.code not in (429, 502, 503, 504):
                raise ReleaseError(f"Modrinth {method} returned HTTP {error.code}.") from None
        except OSError:
            if attempt == 2:
                raise ReleaseError(f"Modrinth {method} did not return a response.") from None
        time.sleep(2 ** attempt)


def read_credentials(path):
    values = {}
    if path is None:
        default = ROOT.parent / "ahr-publish.local.json"
        if default.is_file():
            path = default
    if path:
        path = Path(path).resolve()
        if path.is_relative_to(ROOT):
            raise ReleaseError("Select a credential file outside the checkout.")
        values = json.loads(path.read_text(encoding="utf-8-sig"))
    return {key: os.environ.get(key) or values.get(key) or ""
            for platform in PLATFORMS for key in (TOKENS[platform], platform.upper() + "_PROJECT_ID")}


def select_items(value, available, label):
    if value == "all":
        return list(available)
    selected = list(dict.fromkeys(part.strip() for part in value.split(",")))
    unknown = [item for item in selected if item not in available]
    if unknown:
        raise ReleaseError(f"Unknown {label}: {', '.join(item or '(empty)' for item in unknown)}. "
                           f"Available: {', '.join(available)}.")
    return selected


def properties(path):
    values = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        key, separator, value = line.partition("=")
        if separator and not key.lstrip().startswith(("#", "!")):
            values[key.strip()] = value.strip()
    return values


def release_config():
    config = properties(ROOT / "gradle.properties")
    tag = config.get("modVersion", "")
    versions = [v.strip() for v in config.get("minecraftVersions", "").split(",")]
    if not VERSION.fullmatch(tag) or any(not VERSION.fullmatch(v) for v in versions):
        raise ReleaseError("Check modVersion and minecraftVersions in gradle.properties.")
    if len(set(versions)) != len(versions):
        raise ReleaseError("Duplicate Minecraft target in gradle.properties.")
    return tag, versions


def clean_environment():
    return {k: v for k, v in os.environ.items() if k not in {*TOKENS.values(), "GH_TOKEN", "GITHUB_TOKEN"}}


def gradle():
    return [str(ROOT / "gradlew.bat")] if os.name == "nt" else ["sh", str(ROOT / "gradlew")]


def build_targets(versions, run):
    tasks = [f":{mc}:{task}" for mc in versions for task in ("build", "runClientGameTest")]
    map_tests = {}
    for mc in versions:
        pins = properties(ROOT / "versions" / mc / "gradle.properties")
        maps = [short for short, key in (("world", "xaeroWorldMap"), ("mini", "xaeroMinimap"), ("blue", "blueMap")) if pins.get(key)]
        if maps:
            map_tests[mc] = ",".join(maps)
    stages = [("build", versions, tasks)]
    if map_tests:
        properties_by_target = [f"-PtestMapMods.{mc}={maps}" for mc, maps in map_tests.items()]
        game_tests = [f":{mc}:runClientGameTest" for mc in map_tests]
        stages.append(("map-tests", list(map_tests), properties_by_target + game_tests))
    for name, targets, arguments in stages:
        print(f"Running {name} for {', '.join(targets)}.", flush=True)
        log = run / f"{name}.log"
        with log.open("wb") as stream:
            result = subprocess.run([*gradle(), *arguments, "--console=plain", "--max-workers=1"],
                                    cwd=ROOT, env=clean_environment(), stdout=stream, stderr=subprocess.STDOUT)
        if result.returncode:
            raise ReleaseError(f"{name} failed. See {log.relative_to(ROOT)}.")


def write_json(path, value):
    temporary = path.with_suffix(".tmp")
    temporary.write_text(json.dumps(value, indent=2) + "\n", encoding="utf-8")
    temporary.replace(path)


@contextlib.contextmanager
def lock():
    OUT.mkdir(parents=True, exist_ok=True)
    with (OUT / "release.lock").open("a+b") as stream:
        stream.seek(0)
        try:
            if os.name == "nt":
                import msvcrt
                msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(stream, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:
            raise ReleaseError("Another publisher is using this checkout.") from None
        yield


def release_notes(version):
    match = re.search(r"^## " + re.escape(version) + r"(?:[ \t][^\n]*)?\n(.*?)(?=^## |\Z)",
                      (ROOT / "CHANGELOG.md").read_text(encoding="utf-8"), re.M | re.S)
    if not match or not match[1].strip():
        raise ReleaseError("No changelog section for this release.")
    return match[1].strip()


def prepare_batch(tag, versions, run):
    notes = release_notes(tag)
    descriptions = {p: (ROOT / (p + ".md")).read_bytes() for p in PLATFORMS}
    files = run / "files"
    files.mkdir()
    hashes = {}
    artifacts = []
    for mc in versions:
        name = filename(tag, mc)
        source = ROOT / "versions" / mc / "build" / "libs" / name
        if not source.is_file():
            raise ReleaseError(f"Missing {name}. Build the target or use --build.")
        shutil.copyfile(source, files / name)
        info = inspect_jar((files / name).read_bytes(), tag, mc)
        snapshot = OUT / "releases" / info["version"]
        frozen = snapshot / name
        if frozen.exists() and sha(frozen.read_bytes()) != info["sha256"]:
            raise ReleaseError(f"{name}: an existing release snapshot has a different hash.")
        hashes[name] = info["sha256"]
        artifacts.append((snapshot, info))
    # Keep the previous single-target receipt layout. Only promote validated files
    # into it once *every* selected target has passed the artifact checks.
    for snapshot, info in artifacts:
        snapshot.mkdir(parents=True, exist_ok=True)
        name = info["filename"]
        frozen = snapshot / name
        if not frozen.exists():
            temporary = frozen.with_suffix(".tmp")
            shutil.copyfile(files / name, temporary)
            if sha(temporary.read_bytes()) != info["sha256"]:
                raise ReleaseError(f"{name}: snapshot verification failed.")
            temporary.replace(frozen)
        (snapshot / "SHA256SUMS.txt").write_bytes(checksums({name: info["sha256"]}))
        (snapshot / "changelog.md").write_bytes((notes + "\n").encode())
        for platform, body in descriptions.items():
            (snapshot / (platform + "-description.md")).write_bytes(body)
    (files / "SHA256SUMS.txt").write_bytes(checksums(hashes))
    (run / "changelog.md").write_bytes((notes + "\n").encode())
    write_json(run / "manifest.json", {"schema": 1, "tag": tag, "artifacts": [info for _, info in artifacts]})
    print(f"Frozen {len(artifacts)} JAR(s). Files and SHA256SUMS.txt: {files.relative_to(ROOT)}", flush=True)
    return artifacts


def reconcile(plan, token, receipt):
    route = "v2/project/" + plan["projectId"] + "/version"
    candidates = [v for v in api("GET", route, token) if v["version_number"] == plan["version"]]
    if not candidates and receipt.get("id"):
        existing = api("GET", "v2/version/" + receipt["id"], token, missing=True)
        if existing:
            candidates = [existing]
    if not candidates:
        existing = api("GET", "v2/version_file/" + plan["sha512"] + "?algorithm=sha512", token, missing=True)
        if existing:
            candidates = [existing]
    if not candidates:
        return None
    if len(candidates) != 1:
        raise ReleaseError("More than one remote version matches the release number.")
    version = candidates[0]
    files = version["files"]
    if (version["project_id"] != plan["projectId"] or version["version_number"] != plan["version"]
            or version["loaders"] != ["fabric"] or version["game_versions"] != [plan["minecraft"]]
            or len(files) != 1 or not files[0]["primary"] or files[0]["filename"] != plan["filename"]
            or files[0]["hashes"]["sha512"] != plan["sha512"]):
        raise ReleaseError("Existing Modrinth version differs from the frozen release.")
    return version


def publish(snapshot, common, platform, credentials, args):
    project = credentials.get(platform.upper() + "_PROJECT_ID", "") if args.publish else ""
    token = credentials.get(TOKENS[platform], "") if args.publish else ""
    if args.publish and (not project or not token):
        raise ReleaseError("Missing project ID or token.")
    project = project or ("dryrun00" if platform == "modrinth" else "0")
    if not re.fullmatch(r"[A-Za-z0-9]{8}" if platform == "modrinth" else r"[0-9]+", project):
        raise ReleaseError("Invalid platform project ID.")
    mode = project if args.publish else "preview"
    run = snapshot / f"{platform}-{mode}"
    run.mkdir(exist_ok=True)
    plan = dict(common, platform=platform, projectId=project, preview=not args.publish,
                versionStatus=args.modrinth_status if platform == "modrinth" else "listed")
    manifest = run / "manifest.json"
    write_json(manifest, plan)
    progress = run / "upload.json"
    receipt = json.loads(progress.read_text(encoding="utf-8")) if args.publish and progress.exists() else {}
    if receipt and receipt["sha256"] != plan["sha256"]:
        raise ReleaseError("Receipt hash differs from the release file.")
    already = False
    if args.publish and platform == "modrinth":
        remote = reconcile(plan, token, receipt)
        if remote:
            if remote["status"] != plan["versionStatus"]:
                raise ReleaseError("Remote version visibility differs from the requested status.")
            receipt = {"status": "confirmed", "id": remote["id"], "sha256": plan["sha256"]}
            write_json(progress, receipt)
    if receipt:
        if receipt["status"] == "pending":
            raise ReleaseError(f"Unconfirmed upload {platform}:{project}:{plan['version']}. Check the remote file before retrying.")
        if receipt["status"] not in ("confirmed", "rejected", "retry"):
            raise ReleaseError("Unrecognized upload receipt state.")
        already = receipt["status"] == "confirmed"
    if not already:
        args_gradle = [*gradle(), "-p", "publishing", "publishMods", "-PreleaseManifest=" + str(manifest),
                       "-PpublishLive=" + str(args.publish).lower(), "--no-daemon", "--max-workers=1",
                       "--no-build-cache", "--no-configuration-cache", "--console=plain"]
        env = clean_environment()
        if args.publish:
            env[TOKENS[platform]] = token
        with tempfile.TemporaryDirectory(prefix="ahr-publisher-") as cache:
            proc = subprocess.run(args_gradle + ["--project-cache-dir", cache], cwd=ROOT, env=env,
                                  stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        if proc.returncode:
            # Only report Gradle diagnostics that can be shared without HTTP headers or local paths.
            codes = re.findall(rb"HTTP(?: status)?[ :]+([1-5][0-9]{2})", proc.stdout, re.I)
            detail = f" HTTP {codes[-1].decode()}." if codes else ""
            safe = [line for line in proc.stdout.decode(errors="replace").splitlines()
                    if "BUILD FAILED" in line or "Task :" in line and "FAILED" in line]
            (run / "gradle-status.txt").write_text("\n".join(safe) + "\n", encoding="utf-8")
            if not (args.publish and platform == "modrinth" and reconcile(plan, token, {})):
                raise ReleaseError(f"{platform}: publishing task failed.{detail}")
    if args.publish:
        if platform == "modrinth":
            receipt = json.loads(progress.read_text()) if progress.exists() else {}
            remote = reconcile(plan, token, receipt)
            if not remote or remote["status"] != plan["versionStatus"]:
                raise ReleaseError("Remote Modrinth file or status could not be verified.")
            write_json(progress, {"status": "confirmed", "id": remote["id"], "sha256": plan["sha256"]})
        saved = json.loads(progress.read_text())
        if saved.get("status") != "confirmed" or not saved.get("id") or saved.get("sha256") != plan["sha256"]:
            raise ReleaseError("The platform upload receipt is incomplete.")
        print(f"{platform} {common['version']}: confirmed file {saved['id']}, SHA-256 {common['sha256']}.")
        return saved["id"]
    print(f"{platform}: plugin dry run passed for {common['filename']}.")
    return "preview"


def resolve_pending(key, remote_id=None):
    match = re.fullmatch(r"curseforge:([1-9][0-9]*):([0-9][0-9A-Za-z.-]*)\+([0-9][0-9A-Za-z.-]*)", key)
    if not match or (remote_id is not None and not re.fullmatch(r"[1-9][0-9]*", remote_id)):
        raise ReleaseError("Use curseforge:PROJECT_ID:MOD_VERSION+MINECRAFT and a numeric CurseForge file ID.")
    project, tag, mc = match.groups()
    snapshot = OUT / "releases" / f"{tag}+{mc}"
    path = snapshot / f"curseforge-{project}" / "upload.json"
    if not path.is_file():
        raise ReleaseError("No local receipt exists for this upload.")
    receipt = json.loads(path.read_text(encoding="utf-8"))
    if receipt.get("status") != "pending" or receipt.get("sha256") != sha((snapshot / filename(tag, mc)).read_bytes()):
        raise ReleaseError("Only a pending upload with a matching frozen file can be reconciled.")
    receipt["status"] = "retry" if remote_id is None else "confirmed"
    if remote_id is not None:
        receipt["id"] = remote_id
    write_json(path, receipt)
    print(f"{key}: {receipt['status']}")


def show_status(tag, versions, platforms):
    for mc in versions:
        snapshot = OUT / "releases" / f"{tag}+{mc}"
        for platform in platforms:
            if platform == "github":
                continue
            receipts = sorted(snapshot.glob(f"{platform}-*/upload.json"))
            if not receipts:
                print(f"{platform} {tag}+{mc}: no local upload receipt")
            for path in receipts:
                receipt = json.loads(path.read_text(encoding="utf-8"))
                project = path.parent.name.removeprefix(platform + "-")
                print(f"{platform}:{project}:{tag}+{mc}: {receipt['status']} {receipt.get('id', '')}".rstrip())
    if "github" in platforms:
        receipt = OUT / "github" / f"{tag}.json"
        if receipt.is_file():
            state = json.loads(receipt.read_text(encoding="utf-8"))
            print(f"GitHub {tag}: {state['status']} {state['url']}")
        else:
            legacy = [OUT / "releases" / f"{tag}+{mc}" / "github.json" for mc in versions]
            ids = {str(json.loads(path.read_text(encoding="utf-8"))["release"]) for path in legacy if path.is_file()}
            if ids:
                print(f"GitHub {tag}: legacy release ID {', '.join(sorted(ids))} recorded locally")
            else:
                print(f"GitHub {tag}: no local release receipt")


def run_batch(tag, versions, platforms, args):
    for mc in versions:
        if not (ROOT / "versions" / mc / "gradle.properties").is_file():
            raise ReleaseError(f"Missing dependency pins for configured target {mc}.")
    runs = OUT / "runs"
    runs.mkdir(parents=True, exist_ok=True)
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    run = Path(tempfile.mkdtemp(prefix=f"{stamp}-{tag}-", dir=runs))
    if args.build:
        build_targets(versions, run)
    artifacts = prepare_batch(tag, versions, run)
    community = [platform for platform in platforms if platform in PLATFORMS]
    credentials = read_credentials(args.credentials_file) if args.publish and community else {}
    failures = []
    results = {}
    for platform in community:
        complete = True
        for snapshot, info in artifacts:
            key = f"{platform} {info['version']}"
            try:
                results[key] = publish(snapshot, info, platform, credentials, args)
            except (ReleaseError, OSError, ValueError, KeyError) as error:
                reason = str(error) if isinstance(error, ReleaseError) else type(error).__name__
                complete = False
                failures.append(f"{key}: {reason}")
                print(failures[-1], file=sys.stderr, flush=True)
        if platform == "modrinth" and args.publish and complete:
            try:
                body = (artifacts[0][0] / "modrinth-description.md").read_text(encoding="utf-8").strip()
                api("PATCH", "v2/project/" + credentials["MODRINTH_PROJECT_ID"],
                    credentials["MODRINTH_TOKEN"], {"body": body})
            except ReleaseError as error:
                failures.append(f"Modrinth project description: {error}")
                print(failures[-1], file=sys.stderr)
    if "github" in platforms:
        if args.publish:
            from github_release import publish_release
            try:
                url = publish_release(ROOT, run)
                receipt = OUT / "github" / f"{tag}.json"
                receipt.parent.mkdir(parents=True, exist_ok=True)
                write_json(receipt, {"status": "confirmed", "url": url, "versions": versions})
                results["github"] = url
                print(f"GitHub: {url}")
            except (ReleaseError, OSError, ValueError, KeyError) as error:
                reason = str(error) if isinstance(error, ReleaseError) else type(error).__name__
                failures.append(f"GitHub: {reason}")
                print(failures[-1], file=sys.stderr)
        else:
            results["github"] = "preview"
            print(f"GitHub preview: tag {tag}, {len(artifacts)} JAR(s) and SHA256SUMS.txt.")
    write_json(run / "result.json", {"preview": not args.publish, "results": results, "errors": failures})
    if failures:
        raise ReleaseError(f"Release incomplete. See {(run / 'result.json').relative_to(ROOT)}.")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--versions", default="all", help="Configured Minecraft versions, comma-separated, or all (default)")
    parser.add_argument("--platforms", default="all", help="Comma-separated destinations. all selects Modrinth and CurseForge.")
    parser.add_argument("--github", action="store_true", help="Also publish one GitHub Release for the selected targets")
    parser.add_argument("--build", action="store_true", help="Build and run the selected targets' release checks first")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--publish", action="store_true", help="Perform live uploads")
    mode.add_argument("--dry-run", action="store_true", help="Preview the release (default)")
    mode.add_argument("--status", action="store_true", help="Read local upload receipts")
    mode.add_argument("--record-upload", nargs=2, metavar=("KEY", "FILE_ID"),
                      help="Record a pending CurseForge upload verified in the author dashboard")
    mode.add_argument("--mark-not-uploaded", metavar="KEY", help="Allow a pending CurseForge upload verified absent to retry")
    parser.add_argument("--modrinth-status", choices=["listed", "draft"], default="listed")
    parser.add_argument("--credentials-file")
    args = parser.parse_args(argv)
    if args.record_upload or args.mark_not_uploaded:
        if args.build:
            parser.error("Receipt reconciliation cannot be combined with --build")
        with lock():
            if args.record_upload:
                resolve_pending(*args.record_upload)
            else:
                resolve_pending(args.mark_not_uploaded)
        return
    tag, configured = release_config()
    versions = select_items(args.versions, configured, "Minecraft version")
    platforms = list(PLATFORMS) if args.platforms == "all" else select_items(args.platforms, (*PLATFORMS, "github"), "platform")
    if args.github and "github" not in platforms:
        platforms.append("github")
    if args.status:
        if args.build:
            parser.error("--status and --build cannot be combined")
        show_status(tag, versions, platforms)
        return
    with lock():
        run_batch(tag, versions, platforms, args)


if __name__ == "__main__":
    try:
        main()
    except ReleaseError as error:
        sys.exit(str(error))
    except (OSError, ValueError, KeyError, zipfile.BadZipFile) as error:
        sys.exit(f"Release preparation failed ({type(error).__name__}).")
