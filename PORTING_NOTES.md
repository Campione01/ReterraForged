# Clean 0.0.7-based feature snapshot

## Baseline and purpose

- Parent is the upstream `rtf-0.0.7` branch at `d343db8d76566fa9552fa02f69bb70c4e3ea80fd` (`v0.0.7`).
- This branch contains the local tracked project snapshot layered directly over that baseline, so maintainers can inspect a 0.0.7-to-local diff and selectively port feature groups to `realistic-hydrology` (0.11).
- This is a source snapshot for review, not a proposed wholesale replacement of 0.11. The current file changes are intentionally broad; they have not been reconciled against 0.11 APIs or semantics.
- `更新一览.txt` lists the requested feature scope (1–48 and 79). `更新一览全面测试手册.md` contains the manual test procedure and the user's reported local acceptance.

## Intentional behavior boundaries (not missing work)

The following differences are deliberate in the local snapshot. Please do not automatically re-add the later upstream behavior just because it is absent or behaves differently; evaluate these as explicit product decisions while selectively porting. The numbers refer to `更新一览.txt`:

- **Terrain seed mapping — #32, #36, #37:** the general terrain seed stream and terrain offsets deliberately retain signed 32-bit wraparound. Phacelle erosion uses a separate full-width `long` mixing path, and the REALISTIC hydrology solver continues to receive the full seed. The full-width seed remains synchronized in the editor/create flow; it is not a promise that the ordinary terrain noise stream uses all 64 bits.
- **Climate and river valley behavior — #18, #20, #21:** climate temperature and humidity are derived from discrete biome-region values. The historical river-valley erosion/weirdness branch is retained, including the moisture input used by REALISTIC rainfall sampling. Do not treat the difference from a continuous/upstream climate-axis rewrite or removal of the river branch as an omission.
- **Optional terrain shaping defaults — #5, #8, #30:** new Stage 6 seabed-ridge, peak-perturbation, extra-beach-width, post-generation island-shore classification, and mountain-height-compression behavior is disabled by default. Stage 5 island enhancement, macro coverage, and mountain variation remain available.
- **`extendedRelief` preset option — #5, #8:** `terrain.general.extendedRelief` is an optional preset field with a default of `false`; its behavior is opt-in and its value participates in preset encoding and cache identity. The submitted snapshot intentionally retains the existing GUI toggle in `TerrainSettingsPage` (`extendedIslandShapingToggle`), so the earlier wording that there is no UI switch was inaccurate. This is intentional, not an unimplemented UI task.
- **Cache invalidation — #9, #32, #48:** hydrology input and island-domain cache fingerprint versions were raised so results prepared from older terrain/climate inputs are rejected and must be prepared again. This invalidation is intentional, not a cache regression.
- **Regression coverage — #5, #8, #18–#21, #32, #36–#37, #48:** tests were added for seed mapping, land climate and its hydrology sampling, island-beach biome selection, preset field encoding, and cache fingerprint changes. Historical test evidence is listed separately below and is not a claim that the current snapshot or target branch passed a full suite.

## Review navigation

- World generation and hydrology: `common/src/main/java/raccoonman/reterraforged/world/worldgen/` and `common/src/main/java/raccoonman/reterraforged/data/worldgen/`.
- Preset editor and preview: `common/src/main/java/raccoonman/reterraforged/client/gui/screen/presetconfig/`.
- Platform integration: `neoforge/`, `fabric/`, `META-INF/`, build files, and the tracked `net/neoforged/neoforge/` source fixtures.
- Automated test sources and fixtures: `common/src/test/`.

## License note

The only production Java source in this snapshot marked `SPDX-License-Identifier: MPL-2.0` is `common/src/main/java/raccoonman/reterraforged/world/worldgen/densityfunction/tile/filter/Erosion.java`. `common/src/test/java/raccoonman/reterraforged/world/worldgen/densityfunction/tile/filter/ErosionUpstreamParityTest.java` checks that source's notice and the bundled full license text. `LICENSE-MPL-2.0.txt` is the full Mozilla Public License 2.0 text included to accompany that source; it is not a claim that every file in this repository is MPL-2.0. Other files retain their existing notices/licenses and should be reviewed under those notices.

## Validation facts

- User-confirmed manual coverage: on 2026-12-25 the user reported that all scenarios in the test guide passed on a local Minecraft 1.21.1 NeoForge setup. The guide records that no per-case screenshots, coordinates, or logs were attached, and the result is not tied to a recorded JAR hash. This is not validation against 0.11.
- Historical local automated evidence: focused runs recorded 124 passing tests across 22 suites, and `:neoforge:build --offline --no-daemon` succeeded. Those runs were on the local 0.0.7-based snapshot, not this clean branch or 0.11.
- The full `:common:test` run was manually interrupted and has no complete aggregate result. Historical notes also record JDK 21.0.12 versus JDK 21.0.11 golden mismatches and one unresolved `RealisticSpawnTest` seeded-island fixture failure. Do not report the full suite as passing.
- An old C2ME development-server attempt failed during Mixin application because of a missing refmap. The user separately reported requested in-game C2ME scenarios passed, without logs or a build hash. Neither fact verifies this clean branch or 0.11.
- No automated tests/build have been run on this clean branch. Please run the target branch's checks when selectively porting changes.

## Exclusions

The archived local game/server world, runtime and crash logs, account/server state, local preset, temporary shell files, internal planning/research notes, and build outputs are not included. The original local archive and its commit history were not modified or pushed.
