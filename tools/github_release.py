"""Stage frozen JARs through the Git Data API and attach them from GitHub Actions."""
import base64
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import re
import socket
import subprocess
import sys
import tempfile
import time
from urllib.error import HTTPError
from urllib.parse import quote, urlencode
from urllib.request import build_opener, HTTPRedirectHandler, ProxyHandler, Request

from release_files import PREFIX, SHA256, ReleaseError, checksums, filename, inspect_jar, sha

BLOB_ID = re.compile(r"[0-9a-f]{40}")
WORKFLOW = "actions/workflows/release-assets.yml"


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


class GitHub:
    def __init__(self, repo, token, loopback=False):
        if not re.fullmatch(r"[\w.-]+/[\w.-]+", repo) or not token:
            raise ReleaseError("GitHub repository or credential is missing.")
        self.repo, self.token, self.loopback = repo, token, loopback
        self.http = build_opener(ProxyHandler({}), NoRedirect())

    def request(self, method, path, payload=None, *, upload=False, missing=False):
        host = "uploads.github.com" if upload else "api.github.com"
        if self.loopback:
            peers = socket.getaddrinfo(host, 443, type=socket.SOCK_STREAM)
            if not peers or any(not ipaddress.ip_address(peer[4][0]).is_loopback for peer in peers):
                raise ReleaseError("The configured GitHub loopback route is unavailable.")
        headers = {"User-Agent": "Area-Hints-Reimagined-publisher", "Accept": "application/vnd.github+json",
                   "Authorization": "Bearer " + self.token, "X-GitHub-Api-Version": "2022-11-28"}
        data = None
        if isinstance(payload, bytes):
            data = payload
            headers["Content-Type"] = "application/octet-stream"
        elif payload is not None:
            data = json.dumps(payload).encode()
            headers["Content-Type"] = "application/json"
        req = Request(f"https://{host}/repos/{self.repo}/{path}", data=data, headers=headers, method=method)
        for attempt in range(3):
            try:
                with self.http.open(req, timeout=45) as response:
                    body = response.read()
                    return json.loads(body) if body else None
            except HTTPError as error:
                if error.code == 404 and missing:
                    return None
                if method != "GET" or attempt == 2 or error.code not in (502, 503, 504):
                    raise ReleaseError(f"GitHub {method} {path.split('?')[0]} returned HTTP {error.code}.") from None
            except OSError:
                if method != "GET" or attempt == 2:
                    raise ReleaseError(f"GitHub {method} did not return a response. Rerun to reconcile the release.") from None
            time.sleep(2 ** attempt)

    def pages(self, path):
        page = 1
        while True:
            items = self.request("GET", f"{path}?per_page=100&page={page}")
            yield from items
            if len(items) < 100:
                return
            page += 1

    def tag_commit(self, tag):
        ref = self.request("GET", "git/ref/tags/" + quote(tag, safe=""), missing=True)
        if not ref or ref["object"]["type"] != "tag":
            raise ReleaseError(f"Push the annotated {tag} release tag first.")
        target = self.request("GET", "git/tags/" + ref["object"]["sha"])["object"]
        if target["type"] != "commit":
            raise ReleaseError(f"Tag {tag} does not point to a commit.")
        return target["sha"]

    def store_blob(self, data):
        oid = git_blob_id(data)
        saved = self.request("POST", "git/blobs", {"encoding": "base64", "content": base64.b64encode(data).decode()})
        if saved["sha"] != oid:
            raise ReleaseError("GitHub returned a different Git blob ID.")
        return oid

    def read_blob(self, oid):
        if not isinstance(oid, str) or not BLOB_ID.fullmatch(oid):
            raise ReleaseError("Invalid Git blob ID.")
        value = self.request("GET", f"git/blobs/{oid}")
        if value.get("encoding") != "base64":
            raise ReleaseError("Unexpected Git blob encoding.")
        data = base64.b64decode("".join(value["content"].split()), validate=True)
        if git_blob_id(data) != oid:
            raise ReleaseError("Git blob content does not match its ID.")
        return data


def git_blob_id(data):
    return hashlib.sha1(f"blob {len(data)}\0".encode() + data, usedforsecurity=False).hexdigest()


def validate_manifest(manifest, tag, require_blobs=False):
    if not isinstance(manifest, dict) or manifest.get("schema") != 1 or manifest.get("tag") != tag:
        raise ReleaseError("Release manifest schema or tag mismatch.")
    entries = manifest.get("artifacts")
    if not isinstance(entries, list) or not entries:
        raise ReleaseError("Release manifest contains no artifacts.")
    hashes = {}
    for entry in entries:
        if not isinstance(entry, dict):
            raise ReleaseError("Invalid artifact record.")
        name = filename(tag, entry.get("minecraft"))
        digest = entry.get("sha256")
        if entry.get("filename") != name or name in hashes or not isinstance(digest, str) or not SHA256.fullmatch(digest):
            raise ReleaseError("Duplicate artifact or invalid release manifest entry.")
        if require_blobs and (not isinstance(entry.get("blob"), str) or not BLOB_ID.fullmatch(entry["blob"])):
            raise ReleaseError(f"Missing or invalid blob ID for {name}.")
        hashes[name] = digest
    return hashes


def expected_assets(hashes):
    return {**hashes, "SHA256SUMS.txt": sha(checksums(hashes))}


def missing_assets(api, release_id, tag, hashes):
    expected = expected_assets(hashes)
    missing = set(expected)
    for asset in api.pages(f"releases/{release_id}/assets"):
        name = asset["name"]
        if name not in expected:
            if name.startswith(PREFIX + tag + "+") and name.endswith(".jar"):
                raise ReleaseError(f"Include existing release asset {name} in the GitHub batch.")
            continue
        if asset["state"] != "uploaded" or asset.get("digest") != "sha256:" + expected[name]:
            raise ReleaseError(f"GitHub already has different or incomplete contents for {name}.")
        missing.discard(name)
    return missing


def attach_assets(api, release_id, tag, manifest):
    """Runs on the hosted worker. Validate the whole batch before sending the first attachment."""
    if not str(release_id).isdigit():
        raise ReleaseError("Invalid draft release ID.")
    hashes = validate_manifest(manifest, tag, require_blobs=True)
    release = api.request("GET", f"releases/{release_id}")
    if not release["draft"] or release["tag_name"] != tag:
        raise ReleaseError("Expected the matching GitHub release draft.")
    missing = missing_assets(api, release_id, tag, hashes)
    with tempfile.TemporaryDirectory() as temporary:
        directory = Path(temporary)
        for entry in manifest["artifacts"]:
            name = entry["filename"]
            if name in missing:
                data = api.read_blob(entry["blob"])
                if inspect_jar(data, tag, entry["minecraft"])["sha256"] != hashes[name]:
                    raise ReleaseError(f"GitHub staging hash mismatch for {name}.")
                (directory / name).write_bytes(data)
        (directory / "SHA256SUMS.txt").write_bytes(checksums(hashes))
        for name, digest in expected_assets(hashes).items():
            if name in missing:
                receipt = api.request("POST", f"releases/{release_id}/assets?" + urlencode({"name": name}),
                                      (directory / name).read_bytes(), upload=True)
                if receipt.get("digest") != "sha256:" + digest or receipt.get("state") != "uploaded":
                    raise ReleaseError(f"GitHub upload could not be verified for {name}.")
    if missing_assets(api, release_id, tag, hashes):
        raise ReleaseError("GitHub draft is missing release assets.")


def local_git(root, arguments, *, input_text=None):
    env = {**os.environ, "GIT_TERMINAL_PROMPT": "0", "GCM_INTERACTIVE": "Never"}
    proc = subprocess.run(["git", "-c", "credential.interactive=false", *arguments], cwd=root, env=env,
                          input=input_text, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if proc.returncode:
        raise ReleaseError(f"Git {arguments[0]} failed. Check the release tag and repository credentials.")
    return proc.stdout.strip()


def local_client(root):
    url = local_git(root, ["remote", "get-url", "--push", "origin"])
    match = re.fullmatch(r"(?:https://github\.com/|git@github\.com:|ssh://git@github\.com/)([\w.-]+/[\w.-]+?)(?:\.git)?/?", url)
    if not match:
        raise ReleaseError("Expected a GitHub origin for this release.")
    repo = match[1]
    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    if not token:
        lines = local_git(root, ["credential", "fill"],
                          input_text=f"protocol=https\nhost=github.com\npath={repo}.git\n\n")
        token = next((line[9:] for line in lines.splitlines() if line.startswith("password=")), "")
    return GitHub(repo, token, os.environ.get("AHR_GITHUB_LOOPBACK_ONLY") == "1")


def find_release(api, tag):
    found = api.request("GET", "releases/tags/" + quote(tag, safe=""), missing=True)
    if found:
        return found
    return next((r for r in api.pages("releases") if r["tag_name"] == tag), None)


def run_workflow(api, tag, commit, release_id, inputs):
    title = f"Attach files to release {tag} (draft {release_id})"
    if "bundle" in inputs:
        title += " [" + inputs["bundle"] + "]"
    path = WORKFLOW + "/runs?" + urlencode({"event": "workflow_dispatch", "head_sha": commit, "per_page": 100})

    def matching_runs():
        return [r for r in api.request("GET", path)["workflow_runs"] if r["display_title"] == title]

    known = matching_runs()
    active = next((r for r in known if r["status"] != "completed"), None)
    if not active:
        api.request("POST", WORKFLOW + "/dispatches", {"ref": tag, "inputs": inputs})
    old_ids = {r["id"] for r in known if r["status"] == "completed"}
    deadline = time.monotonic() + 40 * 60
    while time.monotonic() < deadline:
        run = next((r for r in matching_runs() if r["id"] not in old_ids), None)
        if run and run["status"] == "completed":
            if run["conclusion"] != "success":
                raise ReleaseError(f"GitHub asset workflow ended with {run['conclusion']}: {run['html_url']}")
            return
        time.sleep(6)
    raise ReleaseError("GitHub asset workflow is still outstanding. Rerun the same batch to resume.")


def publish_release(root, run, api=None):
    manifest = json.loads((run / "manifest.json").read_text(encoding="utf-8"))
    tag = manifest["tag"]
    hashes = validate_manifest(manifest, tag)
    directory = run / "files"
    if (directory / "SHA256SUMS.txt").read_bytes() != checksums(hashes):
        raise ReleaseError("Local GitHub checksum manifest differs from the selected artifacts.")
    api = api or local_client(root)
    commit = api.tag_commit(tag)
    release = find_release(api, tag)
    if release and not release["draft"]:
        if missing_assets(api, release["id"], tag, hashes):
            raise ReleaseError("An existing public GitHub Release has an incomplete asset set.")
        return release["html_url"]
    if commit != local_git(root, ["rev-parse", "HEAD"]):
        raise ReleaseError("The pushed release tag and the local release commit differ.")

    if not release:
        notes = (run / "changelog.md").read_text(encoding="utf-8").strip()
        release = api.request("POST", "releases", {"tag_name": tag, "target_commitish": commit,
                              "name": f"Area Hints Reimagined {tag}", "body": notes, "draft": True, "prerelease": False})
    release_id = release["id"]
    if missing_assets(api, release_id, tag, hashes):
        entries = []
        for item in manifest["artifacts"]:
            name = item["filename"]
            data = (directory / name).read_bytes()
            if sha(data) != hashes[name]:
                raise ReleaseError(f"Local GitHub snapshot changed for {name}.")
            entries.append({"filename": name, "minecraft": item["minecraft"], "sha256": hashes[name],
                            "blob": api.store_blob(data)})
        if len(entries) == 1:
            # Existing tags support the original single-file dispatch inputs.
            inputs = {k: entries[0][k] for k in ("minecraft", "sha256", "blob")}
        else:
            batch = {"schema": 1, "tag": tag, "artifacts": entries}
            inputs = {"bundle": api.store_blob(json.dumps(batch, sort_keys=True).encode())}
        run_workflow(api, tag, commit, release_id, {**inputs, "release_id": str(release_id)})
    if api.tag_commit(tag) != commit or missing_assets(api, release_id, tag, hashes):
        raise ReleaseError("The complete draft or the release tag could not be verified.")
    public = api.request("PATCH", f"releases/{release_id}", {"draft": False, "prerelease": False, "make_latest": "true"})
    if public["draft"] or public["tag_name"] != tag:
        raise ReleaseError("GitHub release publication was not confirmed.")
    return public["html_url"]


def worker():
    env = os.environ
    api = GitHub(env["GITHUB_REPOSITORY"], env["GH_TOKEN"])
    tag = env["GITHUB_REF_NAME"]
    bundle = env.get("BUNDLE")
    if bundle:
        if any(env.get(key) for key in ("MC", "SHA256", "BLOB")):
            raise ReleaseError("Choose either batch or single-JAR dispatch inputs.")
        manifest = json.loads(api.read_blob(bundle))
    else:
        mc = env["MC"]
        manifest = {"schema": 1, "tag": tag, "artifacts": [
            {"filename": filename(tag, mc), "minecraft": mc, "sha256": env["SHA256"], "blob": env["BLOB"]}]}
    attach_assets(api, env["RELEASE_ID"], tag, manifest)
    print(f"Verified {len(manifest['artifacts'])} release JAR(s) and SHA256SUMS.txt.")


if __name__ == "__main__":
    try:
        worker()
    except (ReleaseError, ValueError, OSError, KeyError) as error:
        sys.exit(str(error) if isinstance(error, ReleaseError) else type(error).__name__)
