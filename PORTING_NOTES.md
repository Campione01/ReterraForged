# 0.0.7-based feature snapshot for `realistic-hydrology`

## Source and target

- Source implementation: ReTerraForged `rtf-0.0.7` / `v0.0.7`, commit `d343db8d76566fa9552fa02f69bb70c4e3ea80fd`, as extended in the local tested 0.0.7-based snapshot.
- PR base: `Campione01/ReterraForged:realistic-hydrology`, the current 0.11 line. The contribution branch was created from `4e888e91ac0ccd901bc2160a16d75e14eece1f91`.
- This is a broad implementation snapshot, not a claim that every changed file has already been reconciled with the 0.11 APIs or semantics. Changed paths intentionally carry the local 0.0.7-based implementation. Please review the actual diff, retain 0.11 behavior where appropriate, and identify concrete compatibility issues or fixes rather than treating this as a ready-to-merge replacement.

## Feature index

The functional index is `更新一览.txt` (items 1–48 and 79). The Chinese test guide `更新一览全面测试手册.md` provides reproducible manual scenarios and records the user's confirmation; it is not a 0.11 test report.

- World generation, terrain, islands, climate, caves, ores, structures, and dimension bounds (items 1–8, 14, 17–23, 26–30, 32): `common/src/main/java/raccoonman/reterraforged/world/worldgen/`, `common/src/main/java/raccoonman/reterraforged/data/worldgen/`, plus their tests under `common/src/test/java/` and fixtures under `common/src/test/resources/`.
- Preset editor, final-biome preview, seed handling, view interaction, preset categories and tooltips (items 4, 15, 24–26, 34–42, 79): `common/src/main/java/raccoonman/reterraforged/client/gui/screen/presetconfig/` and corresponding client tests/resources.
- River currents and boat behavior (items 3 and 47): `common/src/main/java/raccoonman/reterraforged/world/worldgen/hydrology/`, `neoforge/src/main/java/raccoonman/reterraforged/neoforge/current/`, platform mixins and tests.
- Caching, preview/runtime performance, density-function compatibility, progress and generation reporting (items 9–13, 33, 48): `common/src/main/java/raccoonman/reterraforged/`, relevant mixins and tests.
- NeoForge/Fabric integration and loader metadata (items 16, 31, 43–46): `neoforge/`, `fabric/`, `META-INF/`, build configuration and platform tests.

## Validation facts

### User-confirmed manual testing

The user confirmed on 2026-12-25 that the manual coverage in `更新一览全面测试手册.md` passed on a Minecraft 1.21.1 NeoForge setup. The guide says no per-case screenshots, coordinates, or run logs are attached, and the confirmation is not tied to a recorded JAR hash. Treat this as user-reported manual coverage on the local snapshot only; it does not establish compatibility with the 0.11 target tree.

### Automated checks recorded for the local snapshot

- Historical focused runs recorded 124 passing tests across 22 suites (0 failures/errors/skips) on the local snapshot, using an ASCII `R:` workspace mapping for Gradle test execution on Windows. Separate focused runs and NeoForge builds are also recorded in the project notes.
- The recorded NeoForge build command `:neoforge:build --offline --no-daemon` succeeded on the local snapshot. These historical results were not run on this PR branch or on the 0.11 target tree.
- The full `:common:test` run was manually interrupted and has no complete aggregate result. The notes record golden mismatches under local JDK 21.0.12 against data produced with JDK 21.0.11, and a `RealisticSpawnTest` seeded-island fixture failure. These are unresolved test facts, not passes.
- An old `stage5-2-smoke` C2ME development-server attempt failed during Mixin application (`MixinStorageIoWorker` / missing `refMap`). The user separately confirmed their requested in-game C2ME scenarios passed, but those confirmations were not accompanied by a build hash or logs. Neither fact verifies C2ME behavior on the 0.11 target.

No automated test or build has been run against this PR branch or target 0.11 tree. Please rely on the target branch's CI and perform compatibility review before merge.

## Snapshot hygiene

The contribution excludes the archived local test world/server tree, crash and runtime logs, account/server state files, local preset, temporary shell files, local planning/research notes, and build outputs. The source archive and its history were not modified or pushed.
