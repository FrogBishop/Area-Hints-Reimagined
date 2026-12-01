# Changelog

## 0.1.0 — 2026-12-01

First release for Minecraft Java Edition 26.3 on Fabric. Install Java 25, Fabric Loader 0.19.5 or later and Fabric API for 26.3, version 0.162.0 or later.

- Define named regions with exact integer geometry. Combine spheres, vertical cylinders, prisms and triangulated polyhedra with `!`, `&`, `|` and parentheses. Regions can overlap and support cutouts.
- Create regions in game, mark and edit points, and preview translucent faces and colored outlines. The menu and marking keys start unbound.
- Give regions localized names and rich-text hints. Configure paths, animations, position and the client detection interval. Use `/ahr here` or `/ahr list` to inspect the current world.
- Store regions per dimension and synchronize authoritative world edits to connected clients. Each player controls their own automatic hints.
- Display region geometry in BlueMap, Xaero's World Map and Xaero's Minimap. Each map has an independent switch. The full-screen map shows details for the primitive under the cursor.

The base mod and the three optional integrations passed release checks on 26.3, including 32 unit tests and in-game editor, synchronization and map tests. [Installation and usage](https://github.com/FrogBishop/Area-Hints-Reimagined/blob/0.1.0/README.md)
