# Area Hints Reimagined

Define named places in a Minecraft world and show a localized title as a player enters one. Build a region from spheres, vertical cylinders, prisms and polyhedra. A Boolean expression can combine shapes, cut holes and reuse a primitive. Each client tests membership at integer block coordinates.

## Related Project

Area Hints Reimagined is a rewrite of **Area Hints** by IMSng. [Original mod on Modrinth](https://modrinth.com/mod/area-hints) · [Original source code](https://github.com/IMSng1019/area-hints)

## Make your first region

1. Install the mod and Fabric API for Minecraft Java Edition 26.3. Use Java 25 and Fabric Loader 0.19.5 or newer. For multiplayer, install the mod on the server and on each client that wants hints.
2. Open **Options → Controls → Key Binds** and bind **Open Area Hints Menu**. Use **Mark Player Position** to mark the block at your feet, or bind **Mark Crosshair Position** to snap the point you are aiming at to the nearest integer coordinates. All three keys start unbound.
3. Choose **New Region → Properties**, enter an identifier and a fallback display name, then return. Choose **Add Sphere**, mark its center, and mark one point on its surface. Use **Save Primitive** followed by **Save**.
4. Walk into the region to see its hint. Use `/ahr here` to see every matching region at your feet, or `/ahr hints off` to turn off your own automatic hints.

## Names, shapes and maps

Use translations and styled Minecraft text components for titles. Choose a full path, screen position and animation, including fade, wipe and typewriter effects. The detection interval defaults to one game second. The world owner and authorized authors can manage regions through the editor, commands or the per-dimension JSON files.

Enable primitive faces and outlines in **Global Settings** to preview the geometry as you edit. Each region can use its own color. BlueMap, Xaero's World Map and Xaero's Minimap each have an independent world setting for showing regions. The full-screen Xaero map also identifies the primitive under the cursor and gives its height range where applicable.

[Source and documentation](https://github.com/FrogBishop/Area-Hints-Reimagined) · [Report an issue](https://github.com/FrogBishop/Area-Hints-Reimagined/issues)

## Development

The author designed the region model, geometry rules, editor interactions, hint behavior and map integrations. Generative AI was used to write most of the implementation and tests and to prepare the project text.
