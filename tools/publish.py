"""Freeze and publish one exact Fabric release using Mod Publish Plugin."""
import argparse
import contextlib
import hashlib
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

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "build" / "publishing"
PLATFORMS = ("modrinth", "curseforge")
OPTIONAL = ("bluemap", "xaeros-world-map", "xaeros-minimap")
TOKENS = {name: f"{name.upper()}_TOKEN" for name in PLATFORMS}
UA = "FrogBishop/Area-Hints-Reimagined publisher"


class ReleaseError(Exception):
    pass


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
    if path:
        path = Path(path).resolve()
        if path.is_relative_to(ROOT):
            raise ReleaseError("Select a credential file outside the checkout.")
        values = json.loads(path.read_text(encoding="utf-8-sig"))
    return {key: os.environ.get(key, values.get(key) or "")
            for platform in PLATFORMS for key in (TOKENS[platform], platform.upper() + "_PROJECT_ID")}


def sha(data):
    return hashlib.sha256(data).hexdigest()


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


def freeze(mc):
    text = (ROOT / "gradle.properties").read_text(encoding="utf-8")
    version = re.search(r"^modVersion=([0-9A-Za-z.-]+)$", text, re.M)[1]
    number = f"{version}+{mc}"
    filename = f"area-hints-reimagined-{number}.jar"
    source = ROOT / "versions" / mc / "build" / "libs" / filename
    with zipfile.ZipFile(source) as jar:
        metadata = json.loads(jar.read("fabric.mod.json"))
        depends = metadata["depends"]
        if (metadata["id"] != "area_hints_reimagined" or metadata["version"] != number
                or metadata["environment"] != "*" or depends["minecraft"] != mc
                or "fabricloader" not in depends or "fabric-api" not in depends):
            raise ReleaseError("Incorrect mod, version, environment or dependencies in release JAR.")
        classes = [n for n in jar.namelist() if n.endswith(".class")]
        if not classes or any("gametest" in n.lower() or not n.startswith("io/github/imsng1019/ahr/") for n in classes):
            raise ReleaseError("Unexpected class contents in release JAR.")
        java = max(int.from_bytes(jar.read(n)[6:8], "big") - 44 for n in classes)
        if depends["java"] != f">={java}":
            raise ReleaseError("Bytecode and declared Java versions differ.")
    match = re.search(r"^## " + re.escape(version) + r"(?:[ \t][^\n]*)?\n(.*?)(?=^## |\Z)",
                      (ROOT / "CHANGELOG.md").read_text(encoding="utf-8"), re.M | re.S)
    if not match or not match[1].strip():
        raise ReleaseError("No changelog section for this release.")
    notes = match[1].strip()
    snapshot = OUT / "releases" / number
    snapshot.mkdir(parents=True, exist_ok=True)
    data = source.read_bytes()
    checksum = sha(data)
    frozen = snapshot / filename
    if frozen.exists() and sha(frozen.read_bytes()) != checksum:
        raise ReleaseError("An existing frozen JAR has a different hash.")
    if not frozen.exists():
        frozen.write_bytes(data)
    if sha(frozen.read_bytes()) != checksum:
        raise ReleaseError("Snapshot verification failed.")
    (snapshot / "SHA256SUMS.txt").write_bytes(f"{checksum}  {filename}\n".encode())
    (snapshot / "changelog.md").write_bytes((notes + "\n").encode())
    for platform in PLATFORMS:
        shutil.copyfile(ROOT / (platform + ".md"), snapshot / (platform + "-description.md"))
    return snapshot, {"filename": filename, "version": number, "minecraft": mc, "java": java,
                      "title": f"Area Hints Reimagined {version} | Minecraft {mc} | Fabric",
                      "sha256": checksum, "sha512": hashlib.sha512(data).hexdigest(), "optional": list(OPTIONAL)}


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
        print(f"{platform}: missing project ID or token, skipped.")
        return False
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
    receipt = json.loads(progress.read_text()) if progress.exists() else {}
    already = False
    if args.publish and platform == "modrinth":
        remote = reconcile(plan, token, receipt)
        if remote:
            if remote["status"] != plan["versionStatus"]:
                raise ReleaseError("Remote version visibility differs from the requested status.")
            receipt = {"status": "confirmed", "id": remote["id"], "sha256": plan["sha256"]}
            write_json(progress, receipt)
    if receipt:
        if receipt["sha256"] != plan["sha256"]:
            raise ReleaseError("Receipt hash differs from the release file.")
        if receipt["status"] == "pending":
            raise ReleaseError("Upload outcome is unconfirmed. Inspect the remote version before retrying.")
        already = receipt["status"] == "confirmed"
    if not already:
        wrapper = [str(ROOT / "gradlew.bat")] if os.name == "nt" else ["sh", str(ROOT / "gradlew")]
        args_gradle = [*wrapper, "-p", "publishing", "publishMods", "-PreleaseManifest=" + str(manifest),
                       "-PpublishLive=" + str(args.publish).lower(), "--no-daemon", "--max-workers=1",
                       "--no-build-cache", "--no-configuration-cache", "--console=plain"]
        env = {k: v for k, v in os.environ.items() if k not in {*TOKENS.values(), "GH_TOKEN", "GITHUB_TOKEN"}}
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
            body = (snapshot / "modrinth-description.md").read_text(encoding="utf-8").strip()
            api("PATCH", "v2/project/" + project, token, {"body": body})
        saved = json.loads(progress.read_text())
        print(f"{platform}: confirmed file {saved['id']}, SHA-256 {common['sha256']}.")
    else:
        print(f"{platform}: plugin dry run passed for {common['filename']}.")
    return True


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--versions", default="26.3", metavar="MC")
    parser.add_argument("--platforms", default="all", choices=["all", *PLATFORMS])
    parser.add_argument("--publish", action="store_true")
    parser.add_argument("--modrinth-status", choices=["listed", "draft"], default="listed")
    parser.add_argument("--credentials-file")
    args = parser.parse_args()
    if not re.fullmatch(r"[0-9][0-9A-Za-z.-]*", args.versions):
        raise ReleaseError("Choose one exact Minecraft version.")
    credentials = read_credentials(args.credentials_file) if args.publish else {}
    with lock():
        snapshot, info = freeze(args.versions)
        print(f"Frozen {info['filename']}  SHA-256 {info['sha256']}", flush=True)
        platforms = PLATFORMS if args.platforms == "all" else [args.platforms]
        completed = [publish(snapshot, info, platform, credentials, args) for platform in platforms]
        if not any(completed):
            raise ReleaseError("No destination was configured.")


if __name__ == "__main__":
    try:
        main()
    except ReleaseError as error:
        sys.exit(str(error))
    except (OSError, ValueError, KeyError, zipfile.BadZipFile) as error:
        sys.exit(f"Release preparation failed ({type(error).__name__}).")
