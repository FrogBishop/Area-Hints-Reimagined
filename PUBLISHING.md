# Publishing Area Hints Reimagined

Use the repository Gradle wrapper with JDK 25 to build an exact Minecraft/loader target. The independent `publishing/` build uses Mod Publish Plugin 2.2.1 and Python 3.11 or later. The example below previews the current Fabric target.

```shell
sh ./gradlew :26.3:build :26.3:runClientGameTest
python tools/publish.py --versions 26.3
```

On Windows, use `gradlew.bat`. The preview freezes the distributable JAR, checks its embedded metadata, and writes the exact SHA-256 manifest under `build/publishing/releases/`. It runs the plugin's dry run for each selected platform. The matching section of `CHANGELOG.md` supplies the version notes.

## Modrinth and CurseForge

Put the project IDs and API tokens in a JSON file outside the checkout using the keys in `publishing/credentials.example.json`. Environment variables with the same names override file values. Choose a destination with `--platforms modrinth` or `--platforms curseforge`. Add `--publish --credentials-file PATH` for a live run. For a Modrinth version draft, also pass `--modrinth-status draft`.

Each destination receives one primary JAR, the exact Minecraft version, Fabric, the required Fabric API dependency and the three optional map integrations. Clients and servers can both load the mod. An upload receipt records the remote ID and checksum. Rerunning verifies an existing Modrinth file by its SHA-512. An uncertain upload must be reconciled before a retry. The wrapper passes the selected token only to the live publishing process and uses a temporary external Gradle project cache.

The Modrinth project description is synchronized from `modrinth.md`. Review the project's content disclosures and visibility in the Modrinth dashboard. `curseforge.md` is the copy for the owner's manual CurseForge project-page update.

## GitHub

Commit the release notes and publishing sources. Create an annotated tag using the mod version, then create a release draft at that tag. Use the frozen JAR and `SHA256SUMS.txt` as the two release attachments.

The **Attach verified release files** workflow can transfer those bytes entirely within GitHub. Upload the checked JAR as a Git blob through the repository's Git Data API, dispatch the workflow at the release tag with its blob ID, release ID, exact Minecraft version and SHA-256, then verify the two remote asset digests before publishing the draft. The workflow accepts an existing matching asset when resuming a partial run.
