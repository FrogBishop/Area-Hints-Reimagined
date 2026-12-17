# Area Hints Reimagined 0.2.0

This release adds **Mark Crosshair Position** for Minecraft Java Edition 26.3 on Fabric. Bind it under **Options → Controls → Key Binds** to place an editor mark at the nearest integer coordinates of a block or entity hit. The key starts unbound. [Release notes](CHANGELOG.md) · [Region editor](docs/region-editor.md#marking-and-editing-points)

## Verification

The release build passed 33 unit tests and the Fabric client game tests. The client test marked a block face at negative X, checked a miss and verified the sphere's two-point limit. A separate release-client run passed with BlueMap 5.29, Xaero's World Map 1.47.2 and Xaero's Minimap 26.6.2 installed together.

## Distribution files

| File | SHA-256 |
| --- | --- |
| `area-hints-reimagined-0.2.0+26.3.jar` | `26be54439a1a6ee255293566adc8c124834a4ba2924f099df092f2bbb63321cd` |

The platform version number is `0.2.0+26.3`. The GitHub Release includes the frozen JAR and `SHA256SUMS.txt`. [Publishing workflow](PUBLISHING.md)
