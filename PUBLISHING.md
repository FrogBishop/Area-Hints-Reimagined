# Publishing Area Hints Reimagined

Use Python 3.11 or later and the repository's Gradle wrapper. The current Minecraft 26.3 target uses JDK 25. The independent `publishing/` build uses Mod Publish Plugin 2.2.1 for Modrinth and CurseForge.

## Build and preview

`gradle.properties` supplies both the mod's release version (`modVersion`) and Stonecutter's comma-separated Minecraft version list (`minecraftVersions`). The current list contains `26.3`. When adding a port, add its dependency pins in `versions/<minecraft>/gradle.properties` and its ID to that list. The publisher reads the same list as Stonecutter and selects exact JAR names.

Run these commands from the repository root. The Windows examples use `py -3`. On systems with `python3`, substitute `python3` for `py -3`.

```powershell
# Build all configured targets, run their tests, and preview all three destinations.
py -3 tools/publish.py --build --github

# Preview just the existing 26.3 JAR on Modrinth.
py -3 tools/publish.py --versions 26.3 --platforms modrinth
```

`--versions all` is the default. A comma-separated list selects a subset. For example, once both ports are configured, `--versions 26.2,26.3` selects those two. Unknown targets fail before publishing. `--build` runs each selected node's build and client game tests, then repeats its client tests with the map integrations pinned for that node.

By default the script runs the plugin's dry run for each selected Minecraft version and mod platform using placeholder project IDs. `--github` also prepares the GitHub asset plan. Every JAR in a batch must pass the mod ID, exact version, loader, Java bytecode and integrity checks before any upload starts.

Each run prints its output directory under `build/publishing/runs/`. Its `files/` directory contains all selected JARs and a single `SHA256SUMS.txt` sorted by filename. `manifest.json` describes the batch, `changelog.md` contains its section from `CHANGELOG.md`, and `result.json` records the outcome of publication or preview. Published file receipts use the existing per-target directories under `build/publishing/releases/<mod-version>+<minecraft>/`.

## Publish

For Modrinth and CurseForge, configure the project IDs and tokens using `publishing/credentials.example.json`. Live runs read `ahr-publish.local.json` from the parent of the checkout if present. `--credentials-file PATH` selects a different external file. Nonempty environment variables with the same names take precedence. Build and preview processes use an environment with the publishing tokens removed. The live plugin receives only its destination token and uses a temporary external Gradle project cache.

For GitHub, commit the release sources and changelog and push the matching annotated mod-version tag. The tagged source and the default branch must include the batch workflow for a multi-JAR release. The publisher uses the GitHub repository at `origin` and authenticates with `GH_TOKEN`, `GITHUB_TOKEN`, or the configured Git credential helper. The credential needs access to releases, Git data and workflow dispatch. Local GitHub requests use the system DNS resolver and TLS. To require a configured loopback accelerator on the publishing machine, set `$env:AHR_GITHUB_LOOPBACK_ONLY = '1'` in PowerShell.

```powershell
# Publish the checked artifacts for every configured target to all three destinations.
py -3 tools/publish.py --publish --github

# Publish a particular target to CurseForge, or just the complete batch to GitHub.
py -3 tools/publish.py --versions 26.3 --platforms curseforge --publish
py -3 tools/publish.py --platforms github --publish
```

`--platforms all` retains its original meaning of Modrinth and CurseForge. Use `--github` to include GitHub, or supply an explicit comma-separated destination list. `--build --publish` combines the build and upload steps.

Modrinth and CurseForge each receive a separate primary JAR per exact game version, with Fabric API required and the map integrations declared by that JAR listed as optional. The Modrinth page is synchronized from `modrinth.md` once all selected Modrinth versions are confirmed. Pass `--modrinth-status draft` to upload version drafts. `curseforge.md` supplies the copy for the owner's manual project-page update.

GitHub receives one Release per mod version. The script creates or resumes its draft, stages the frozen bytes as Git blobs, and dispatches **Attach verified release files** at the tag. The worker verifies the JARs, uploads missing attachments, and adds the combined checksums last. The local publisher verifies GitHub's attachment digests before making the release public. Use the full intended GitHub target set on retries.

## Check or resume a run

```powershell
py -3 tools/publish.py --status --github
```

Status reads local receipts. Rerun the same publishing command after an interruption. Confirmed CurseForge files are skipped. Modrinth versions are reconciled by filename, exact game version, loader and SHA-512. GitHub reuses matching attachments and reports conflicting digests. Other destinations and versions can finish if one upload fails. A partially completed invocation exits with an error and records the affected targets in its run report.

If CurseForge accepted a request but the response was lost, inspect that file in the author dashboard. Use the key printed by `--status` and the verified file ID to confirm it locally. If you verified that no file was uploaded, mark that pending request for retry instead.

```shell
python3 tools/publish.py --record-upload "curseforge:PROJECT_ID:MOD_VERSION+MINECRAFT" FILE_ID
python3 tools/publish.py --mark-not-uploaded "curseforge:PROJECT_ID:MOD_VERSION+MINECRAFT"
```

Run the isolated publisher regression tests with `py -3 -m unittest discover -s tools/publishing-tests -v`. They use synthetic target artifacts and simulated upload responses.
