# ReTerraForged

![ReTerraForged](neoforge/src/main/resources/logo.png)

Terrain generation for Minecraft 1.21.1 on NeoForge. The source also holds a Fabric module, but 0.0.10 is neither built nor tested for Fabric.

## 0.0.10

- Realistic Hydrology: rivers run in natural bends, tributaries join at an angle, riverbeds match the biome down to the sea, and lake shores follow the terrain. Larger rivers have flat valley floors with Quick Hydrology too, though it produces narrower valleys and fewer lakes than full mode.
- Worlds with Realistic Hydrology from 0.0.9 and 0.0.9.1 can be opened. Landmasses that are already computed keep their rivers and lakes; landmasses computed in 0.0.10 get the new ones. Once the first new landmass is computed, those older versions cannot open the world, so back it up first. 0.0.10 cannot export rivers from these older worlds, and river datapacks from older versions cannot be used for new worlds.
- Worlds without Realistic Hydrology from 0.0.9.1 keep their terrain, in new chunks too.
- Computing a landmass needs much less memory, and extremely compressed terrain is computed in minutes. The terrain data kept in memory while you explore takes about 0.1 GB.
- New option: "Variable Snow Depth" on the "Miscellaneous Settings" page of the preset editor (new worlds only, off by default). Monsters and animals do not spawn on snow 2 to 7 layers deep.
- The preset editor hides settings that have no effect. Presets keep their values.

## 0.0.9.1

- RTF's support for TerraBlender and C2ME works on NeoForge.

## 0.0.9

- Realistic Hydrology, off by default and for new worlds only: a simulation of erosion cuts the valleys of a whole landmass, rivers run in them and lakes fill the basins. Choose it on the "Realistic Hydrology" page of the preset editor. Quick Hydrology skips the simulation and suits slower computers.
- Other landmasses are computed in the background while you explore. The in-game hydrology screen (Mods > ReTerraForged > Config) shows the map, the progress and the queue. Operators can also use `/rtf hydrology`.
- In worlds with Realistic Hydrology, `/locate`, explorer maps and dolphin treasure search in the background.
- The preset editor has a 3D preview, lets you pick the spawn point, and warns you before you leave with unsaved changes.
- Buried treasure generates on RTF's coasts. With archipelagos enabled, the seed decides where the islands are.
- The sea floor is no longer cut off at Y=0. Existing worlds get the new sea floor in new chunks; their land, coastlines, rivers and lakes are generated as before, unless archipelagos are enabled: then islands, and the coasts and rivers around them, change too.

## 0.0.8

- A skipped continent (ocean only) no longer gets rivers, lakes or wetlands carved into its sea floor, and river biome no longer appears there. Continents that are not skipped are unchanged.
- Worley edge noise no longer returns NaN where the two nearest feature points coincide with the sample; every finite value is unchanged.
- The island beach width slider tops out at 0.45, the value generation already clamps to.

## 0.0.7

- Restores wetland valley and pool shaping with a gradual mountain-edge fade. Both default presets give each eligible river segment a 50% chance to generate a wetland.
- Structure searches no longer build a terrain tile for an uncached one-column height probe. Cached probes and normal structure generation keep using the terrain tile path.

## Island generation

- Optional archipelagos with configurable density, size, height, and terrain scale.
- Dedicated island mountains and volcano-shaped peaks.
- Adjustable offshore depth, beach width, beach coverage, and coast transitions.
- Island-aware climate routing and beach-biome selection that avoids stone-shore dominance.
