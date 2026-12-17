"""Conventions shared by the local publisher and the GitHub asset workflow."""
import hashlib
import io
import json
import re
import zipfile

MOD_ID = "area_hints_reimagined"
PREFIX = "area-hints-reimagined-"
OPTIONAL = {"bluemap": "bluemap", "xaeroworldmap": "xaeros-world-map", "xaerominimap": "xaeros-minimap"}
VERSION = re.compile(r"[0-9][0-9A-Za-z.-]*")
SHA256 = re.compile(r"[0-9a-f]{64}")


class ReleaseError(Exception):
    pass


def sha(data):
    return hashlib.sha256(data).hexdigest()


def filename(tag, mc):
    if not all(isinstance(v, str) and VERSION.fullmatch(v) for v in (tag, mc)):
        raise ReleaseError("Expected a mod version and an exact Minecraft version ID.")
    return f"{PREFIX}{tag}+{mc}.jar"


def inspect_jar(data, tag, mc):
    name = filename(tag, mc)
    try:
        with zipfile.ZipFile(io.BytesIO(data)) as jar:
            if jar.testzip() is not None:
                raise ReleaseError(f"{name}: ZIP integrity check failed.")
            meta = json.loads(jar.read("fabric.mod.json"))
            depends = meta["depends"]
            suggests = meta.get("suggests", {})
            if not isinstance(depends, dict) or not isinstance(suggests, dict):
                raise ReleaseError(f"{name}: invalid Fabric dependency metadata.")
            if (meta["id"] != MOD_ID or meta["version"] != f"{tag}+{mc}" or meta["environment"] != "*"
                    or depends["minecraft"] != mc or "fabricloader" not in depends or "fabric-api" not in depends):
                raise ReleaseError(f"{name}: incorrect mod, version, environment or dependencies.")
            classes = [n for n in jar.namelist() if n.endswith(".class")]
            if not classes or any("gametest" in n.lower() or not n.startswith("io/github/imsng1019/ahr/") for n in classes):
                raise ReleaseError(f"{name}: unexpected mod classes.")
            majors = set()
            for entry in classes:
                with jar.open(entry) as stream:
                    header = stream.read(8)
                if len(header) != 8 or header[:4] != b"\xca\xfe\xba\xbe":
                    raise ReleaseError(f"{name}: invalid Java class.")
                majors.add(int.from_bytes(header[6:8], "big") - 44)
            java = max(majors)
            if depends["java"] != f">={java}":
                raise ReleaseError(f"{name}: bytecode and declared Java versions differ.")
    except (KeyError, ValueError, TypeError, zipfile.BadZipFile) as error:
        raise ReleaseError(f"{name}: invalid JAR metadata.") from error
    return {"filename": name, "version": f"{tag}+{mc}", "minecraft": mc, "java": java,
            "title": f"Area Hints Reimagined {tag} | Minecraft {mc} | Fabric",
            "sha256": sha(data), "sha512": hashlib.sha512(data).hexdigest(),
            "optional": [slug for mod, slug in OPTIONAL.items() if mod in suggests]}


def checksums(files):
    return "".join(f"{files[name]}  {name}\n" for name in sorted(files)).encode("ascii")
