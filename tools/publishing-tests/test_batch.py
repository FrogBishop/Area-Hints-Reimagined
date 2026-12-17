import base64
import contextlib
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
from urllib.parse import parse_qs
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import github_release as gh
import publish
from release_files import ReleaseError, checksums, filename, sha

TAG = "1.2.3"
TARGETS = ["26.2", "26.3"]


def make_jar(root, mc, *, declared=None, java=25):
    name = filename(TAG, mc)
    path = root / "versions" / mc / "build" / "libs" / name
    path.parent.mkdir(parents=True, exist_ok=True)
    metadata = {"id": "area_hints_reimagined", "version": f"{TAG}+{mc}", "environment": "*",
                "depends": {"minecraft": declared or mc, "java": f">={java}", "fabricloader": "*", "fabric-api": "*"},
                "suggests": {"xaeroworldmap": "*"}}
    with zipfile.ZipFile(path, "w") as jar:
        jar.writestr(zipfile.ZipInfo("fabric.mod.json"), json.dumps(metadata))
        jar.writestr(zipfile.ZipInfo("io/github/imsng1019/ahr/Fixture.class"),
                     b"\xca\xfe\xba\xbe\0\0" + (java + 44).to_bytes(2, "big"))
    return path


class ReleaseFixture(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name) / "checkout"
        self.root.mkdir()
        self.out = self.root / "build" / "publishing"
        self.enterContext(patch.multiple(publish, ROOT=self.root, OUT=self.out))
        (self.root / "gradle.properties").write_text("modVersion=1.2.3\nminecraftVersions=26.2,26.3\n")
        (self.root / "CHANGELOG.md").write_text("# Changes\n## 1.2.3\nTwo target release.\n## 1.2.2\nOld\n")
        for platform in publish.PLATFORMS:
            (self.root / f"{platform}.md").write_text(platform + " page")
        for mc in TARGETS:
            make_jar(self.root, mc)
            pins = "xaeroWorldMap=a\n" + ("xaeroMinimap=b\nblueMap=c\n" if mc == "26.3" else "")
            (self.root / "versions" / mc / "gradle.properties").write_text(pins)
        self.enterContext(contextlib.redirect_stdout(io.StringIO()))
        self.enterContext(contextlib.redirect_stderr(io.StringIO()))

    def batch(self, versions=TARGETS):
        run = Path(tempfile.mkdtemp(dir=self.root))
        publish.prepare_batch(TAG, versions, run)
        return run


class BatchTest(ReleaseFixture):
    def test_selection_uses_only_declared_targets_and_exact_versions(self):
        make_jar(self.root, "26.1")
        tag, configured = publish.release_config()
        self.assertEqual((TAG, TARGETS), (tag, configured))
        self.assertEqual(TARGETS, publish.select_items("all", configured, "target"))
        self.assertEqual(["26.3", "26.2"], publish.select_items("26.3, 26.2,26.3", configured, "target"))
        for invalid in ("26.1", "", "26.2,", "all,26.3", "../26.3"):
            with self.subTest(invalid=invalid), self.assertRaises(ReleaseError):
                publish.main(["--versions", invalid])

    def test_two_versions_use_independent_plugin_plans_and_one_github_bundle(self):
        calls = []
        def dry_gradle(command, **kwargs):
            plan_path = next(arg.split("=", 1)[1] for arg in command if arg.startswith("-PreleaseManifest="))
            calls.append(json.loads(Path(plan_path).read_text()))
            for key in ("MODRINTH_TOKEN", "CURSEFORGE_TOKEN", "GH_TOKEN", "GITHUB_TOKEN"):
                self.assertNotIn(key, kwargs["env"])
            return subprocess.CompletedProcess(command, 0, b"")
        with patch.object(publish, "read_credentials", side_effect=AssertionError("read credentials in preview")), \
                patch.object(gh, "local_client", side_effect=AssertionError("live GitHub request")), \
                patch.dict(os.environ, {k: "test-only" for k in (*publish.TOKENS.values(), "GH_TOKEN", "GITHUB_TOKEN")}), \
                patch.object(publish.subprocess, "run", side_effect=dry_gradle):
            publish.main(["--versions", "all", "--github", "--credentials-file", "unused"])
        run, = (self.out / "runs").iterdir()
        self.assertEqual([(p, mc) for p in publish.PLATFORMS for mc in TARGETS],
                         [(p["platform"], p["minecraft"]) for p in calls])
        self.assertTrue(all(p["preview"] and p["optional"] == ["xaeros-world-map"] for p in calls))
        expected = {filename(TAG, mc): sha((run / "files" / filename(TAG, mc)).read_bytes()) for mc in TARGETS}
        self.assertEqual(checksums(expected), (run / "files/SHA256SUMS.txt").read_bytes())
        self.assertEqual(set(expected) | {"SHA256SUMS.txt"}, {p.name for p in (run / "files").iterdir()})
        self.assertEqual(2, len(json.loads((run / "manifest.json").read_text())["artifacts"]))
        single = self.batch(["26.2"])
        self.assertEqual(1, len((single / "files/SHA256SUMS.txt").read_text().splitlines()))
        self.assertEqual(checksums(expected), (run / "files/SHA256SUMS.txt").read_bytes())

    def test_invalid_later_jar_prevents_all_publication(self):
        make_jar(self.root, "26.3", declared="26.2")
        with patch.object(publish, "publish") as send, self.assertRaisesRegex(ReleaseError, "incorrect mod"):
            publish.main(["--publish"])
        send.assert_not_called()
        self.assertFalse((self.out / "releases").exists())

    def test_build_is_scoped_and_uses_only_the_maps_pinned_for_each_node(self):
        with patch.object(publish.subprocess, "run", return_value=subprocess.CompletedProcess([], 0)) as invoke:
            publish.build_targets(TARGETS, self.root)
        commands = [args.args[0] for args in invoke.call_args_list]
        self.assertTrue(all(f":{mc}:build" in commands[0] and f":{mc}:runClientGameTest" in commands[0] for mc in TARGETS))
        self.assertEqual(2, len(commands))
        self.assertIn("-PtestMapMods.26.2=world", commands[1])
        self.assertIn("-PtestMapMods.26.3=world,mini,blue", commands[1])
        self.assertFalse(any(arg.startswith("-PtestMapMods=") for arg in commands[1]))
        self.assertTrue(all(f":{mc}:runClientGameTest" in commands[1] for mc in TARGETS))

    def test_legacy_receipt_status_and_partial_resume(self):
        self.batch()
        args = ["--publish", "--platforms", "curseforge,modrinth"]
        self.enterContext(patch.object(publish, "read_credentials", return_value={
            "CURSEFORGE_PROJECT_ID": "12345", "CURSEFORGE_TOKEN": "test-only",
            "MODRINTH_PROJECT_ID": "test0000", "MODRINTH_TOKEN": "test-only"}))
        receipts = []
        for i, mc in enumerate(TARGETS):
            snap = self.out / "releases" / f"{TAG}+{mc}"
            receipt = snap / "curseforge-12345/upload.json"
            receipt.parent.mkdir()
            value = {"status": "confirmed" if i == 0 else "pending", "sha256": sha((snap / filename(TAG, mc)).read_bytes())}
            if i == 0:
                value["id"] = "42"
            publish.write_json(receipt, value)
            receipts.append(receipt)
        before = receipts[0].read_bytes()
        remote = {}
        posts, pages = [], []
        def network(method, route, token, body=None, **kwargs):
            if method == "PATCH":
                pages.append(body)
                return
            if route.endswith("/version"):
                return list(remote.values())
            if "version_file/" in route:
                return None
            return remote.get(route.rsplit("/", 1)[-1])
        def plugin(command, **kwargs):
            manifest = Path(next(arg.split("=", 1)[1] for arg in command if arg.startswith("-PreleaseManifest=")))
            plan = json.loads(manifest.read_text())
            self.assertEqual("modrinth", plan["platform"])
            identifier = "version" + str(len(posts))
            posts.append(plan["minecraft"])
            remote[identifier] = {"id": identifier, "project_id": "test0000", "status": "listed",
                                  "version_number": plan["version"], "loaders": ["fabric"], "game_versions": [plan["minecraft"]],
                                  "files": [{"filename": plan["filename"], "primary": True, "hashes": {"sha512": plan["sha512"]}}]}
            publish.write_json(manifest.parent / "upload.json", {"status": "confirmed", "sha256": plan["sha256"], "id": identifier})
            return subprocess.CompletedProcess(command, 0, b"")
        with patch.object(publish, "api", side_effect=network), patch.object(publish.subprocess, "run", side_effect=plugin):
            with self.assertRaisesRegex(ReleaseError, "incomplete"):
                publish.main(args)
            self.assertEqual(TARGETS, posts)
            self.assertEqual([{"body": "modrinth page"}], pages)
            self.assertEqual(before, receipts[0].read_bytes())
            publish.main(["--record-upload", f"curseforge:12345:{TAG}+26.3", "43"])
            publish.main(args)
            self.assertEqual(TARGETS, posts)
        output = io.StringIO()
        with contextlib.redirect_stdout(output), patch.object(publish, "api", side_effect=AssertionError("network")):
            publish.main(["--status", "--platforms", "curseforge"])
        self.assertIn("confirmed 42", output.getvalue())
        self.assertIn("confirmed 43", output.getvalue())

    def test_only_a_pending_matching_curseforge_file_can_be_reopened(self):
        self.batch(["26.3"])
        snapshot = self.out / "releases" / f"{TAG}+26.3"
        path = snapshot / "curseforge-12345/upload.json"
        path.parent.mkdir()
        key = f"curseforge:12345:{TAG}+26.3"
        digest = sha((snapshot / filename(TAG, "26.3")).read_bytes())
        publish.write_json(path, {"status": "pending", "sha256": "0" * 64})
        with self.assertRaises(ReleaseError):
            publish.main(["--mark-not-uploaded", key])
        publish.write_json(path, {"status": "pending", "sha256": digest})
        publish.main(["--mark-not-uploaded", key])
        self.assertEqual("retry", json.loads(path.read_text())["status"])
        with self.assertRaises(ReleaseError):
            publish.main(["--record-upload", key, "42"])


class FakeGitHub(gh.GitHub):
    def __init__(self):
        self.blobs, self.assets, self.runs = {}, {}, []
        self.release = None
        self.uploads = []
        self.dispatches = []
        self.break_upload = None

    def tag_commit(self, tag):
        return "a" * 40

    def pages(self, path):
        if path == "releases":
            return list(filter(None, [self.release]))
        return [{"name": n, "state": "uploaded", "digest": "sha256:" + sha(data)} for n, data in self.assets.items()]

    def request(self, method, path, payload=None, **kwargs):
        if path == "git/blobs":
            oid = gh.git_blob_id(base64.b64decode(payload["content"]))
            self.blobs[oid] = dict(payload, sha=oid)
            return self.blobs[oid]
        if path.startswith("git/blobs/"):
            return self.blobs[path.split("/")[-1]]
        if path == "releases" and method == "POST":
            self.release = dict(payload, id=7, html_url="https://github.com/example/mod/releases/tag/" + TAG)
            return self.release
        if path.startswith("releases/tags/"):
            return self.release
        if path == "releases/7":
            if method == "PATCH":
                self.release.update(payload)
            return self.release
        if path.startswith("releases/7/assets?"):
            name = parse_qs(path.partition("?")[2])["name"][0]
            if name == self.break_upload:
                raise ReleaseError("test interruption")
            if name in self.assets:
                raise AssertionError("duplicate attachment")
            self.uploads.append(name)
            self.assets[name] = payload
            return {"digest": "sha256:" + sha(payload), "state": "uploaded"}
        if path.startswith(gh.WORKFLOW + "/runs?"):
            return {"workflow_runs": self.runs}
        if path == gh.WORKFLOW + "/dispatches":
            inputs = payload["inputs"]
            self.dispatches.append(inputs)
            env = {"GH_TOKEN": "test-only", "GITHUB_REPOSITORY": "example/mod", "GITHUB_REF_NAME": TAG,
                   **{k.upper(): v for k, v in inputs.items()}}
            if "minecraft" in inputs:
                env["MC"] = inputs["minecraft"]
            try:
                with patch.dict(os.environ, env, clear=True), patch.object(gh, "GitHub", return_value=self):
                    gh.worker()
                result = "success"
            except ReleaseError:
                result = "failure"
            name = f"Attach files to release {TAG} (draft 7)"
            if "bundle" in inputs:
                name += " [" + inputs["bundle"] + "]"
            self.runs.insert(0, {"id": len(self.runs) + 1, "status": "completed", "conclusion": result,
                                 "display_title": name, "html_url": "https://github.com/example/mod/actions"})
            return None
        raise AssertionError(f"Unexpected test request {method} {path}")


class GitHubTest(ReleaseFixture):
    def test_hosted_worker_resumes_two_jars_and_publishes_the_combined_checksums_last(self):
        batch, api = self.batch(), FakeGitHub()
        second = filename(TAG, "26.3")
        api.break_upload = second
        with patch.object(gh, "local_git", return_value=api.tag_commit(TAG)):
            with self.assertRaisesRegex(ReleaseError, "workflow ended with failure"):
                gh.publish_release(self.root, batch, api)
            self.assertEqual([filename(TAG, "26.2")], api.uploads)
            self.assertTrue(api.release["draft"])
            api.break_upload = None
            gh.publish_release(self.root, batch, api)
            self.assertEqual([filename(TAG, "26.2"), second, "SHA256SUMS.txt"], api.uploads)
            self.assertEqual((batch / "files/SHA256SUMS.txt").read_bytes(), api.assets["SHA256SUMS.txt"])
            self.assertFalse(api.release["draft"])
            gh.publish_release(self.root, batch, api)
            self.assertEqual(2, len(api.dispatches))

    def test_single_target_uses_existing_workflow_inputs(self):
        batch, api = self.batch(["26.3"]), FakeGitHub()
        with patch.object(gh, "local_git", return_value=api.tag_commit(TAG)):
            gh.publish_release(self.root, batch, api)
        self.assertEqual({"minecraft", "sha256", "blob", "release_id"}, set(api.dispatches[0]))
        self.assertEqual([filename(TAG, "26.3"), "SHA256SUMS.txt"], api.uploads)

    def test_corrupt_second_blob_fails_before_the_first_attachment(self):
        batch, api = self.batch(), FakeGitHub()
        manifest = json.loads((batch / "manifest.json").read_text())
        api.release = {"id": 7, "tag_name": TAG, "draft": True}
        for entry in manifest["artifacts"]:
            entry["blob"] = api.store_blob((batch / "files" / entry["filename"]).read_bytes())
        manifest["artifacts"][-1]["sha256"] = "f" * 64
        with self.assertRaisesRegex(ReleaseError, "staging hash mismatch"):
            gh.attach_assets(api, 7, TAG, manifest)
        self.assertFalse(api.uploads)
        manifest["artifacts"][-1]["filename"] = "../escape.jar"
        with self.assertRaises(ReleaseError):
            gh.attach_assets(api, 7, TAG, manifest)
