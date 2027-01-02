# ReTerraForged

![ReTerraForged](neoforge/src/main/resources/logo.png)

Terrain generation for Minecraft 1.21.1 on NeoForge. The source also includes a Fabric module, but 0.0.15 is neither built nor tested for Fabric.

## 0.0.15

- New worlds with Realistic Hydrology: waterfalls, some of them more than 30 blocks tall, with plunge pools and boulders below; rare glaciers in cold and temperate mountains; currents that carry swimmers downstream; fewer flow particles.
- New worlds, with or without Realistic Hydrology: large stratovolcanoes with gullies, old lava flows and, if active, a lava lake that rivers and lakes stay out of; finer detail where terrain is stretched horizontally; uneven foothills; cave biomes with curved borders; village houses that would overhang a slope are swapped for others.
- Newly computed landmasses, in full mode and Quick Hydrology: rivers widen and narrow with their bends and bars, have shoals and pools, and drop over gravel where they run gently. Lakes follow the ground and fill up to the natural gap in their rim. Large rivers near the coast reach the sea; rivers that end inland grow narrower and shallower.
- The preset editor shows the 2D and 3D maps side by side, has an "Atlas" layer, and "Check Biomes…" on the "Biomes" tab looks for every biome of every mod and gives the reason when one cannot appear.
- With RoadWeaver, planning roads far away computes much less terrain.
- Fixes: a world that could not be opened after a crash while exploring, a crash with presets from the time of 0.0.6, and coasts where the order of generation changed a block.
- Existing worlds keep their terrain and their computed landmasses. Do not open a world in 0.0.13.1 again once 0.0.15 has opened it; back it up first.

## 0.0.13

- Realistic Hydrology: new rivers in both full mode and Quick Hydrology. Channels widen with their flow and have pools, riffles and beaches on the inner side of bends; tributaries join at an angle, and old, partly filled channels lie beside bends. Bars in wide rivers differ in size and shape. Streams begin in shallow hollows and fall in steps through the mountains, and big rivers cut deep gorges through plateaus. In dry land, grass and sugar cane keep close to the water.
- The preset editor has seven tabs on top and one large map on the right, in 2D or 3D. Click the map to set the spawn; the wheel zooms about the pointer.
- New worlds: "Biome Distribution" gives every biome, modded ones included, the climate that suits it and lets it cover wide stretches of land. Rare biomes stay rare. On the "Biomes" tab, the "Biome Mods" map shows which biome of which mod is where, and "Frequency" changes how often a mod's biomes appear.
- New worlds: volcanoes stand in the middle of volcano regions, grass and coarse dirt return to steep slopes between the rock, and island coasts have more bays and headlands.
- "Erosion Type" on the "Terrain" page: "Droplets" as before, or "Gullies" (Phacelle), which also lets scree cover bare rock. The one file behind "Gullies" is under MPL-2.0; its source and licence are in the jar.
- "Precomputed Islands" and "New Islands" on the "Rivers" tab set the hydrology separately. New worlds prepare the spawn island in full mode and compute islands found while exploring with Quick Hydrology. In a running world, a single island can be computed in either mode.
- Worlds created with 0.0.13 have realistic rivers on continents larger than 2,147 km² too, using Quick Hydrology.
- "World Height" goes up to 2,032 in steps of 16. It sets the top of the world and nothing else; the "Elevation Colors" and "Contours" maps mark summits that would be cut.
- Fly towards land whose rivers are still being computed and only you wait at its edge; the server and the other players go on. Large continents are computed one at a time in the background.
- Creating a world keeps the window responsive while the hydrology data is checked, and can be cancelled until saving begins.
- Existing worlds keep their height, terrain rules, biomes and computed landmasses; landmasses computed in 0.0.13 have the new rivers. Back up your world first, since there may be no way back to an older version. The server and all players need the same version.

## 0.0.11.1

- Changing the world settings a second time on the Create New World screen works: the world uses the latest settings.

## 0.0.11

- Realistic Hydrology: some rivers build deltas into the sea (up to four mouths, with swamp or mangrove swamp on the new land), in both full mode and Quick Hydrology.
- New worlds only: the "Surface Settings" page is back. The settings on it and on the "Miscellaneous Settings" page work: bare rock, coarse dirt and scree on steep ground, stone layers, and RTF's own trees, bushes and forest grass. Snowy mountains keep all their snow. Two options, both off by default, change that: "Natural Snow Decorator" exposes bare rock and scree on their steep slopes, and "Smooth Layer Decorator" shapes snow to the ground. "Variable Snow Depth" is on the "Surface Settings" page.
- New worlds only: horizontal scale works for hills, dales, plateaus, badlands and torridonian terrain, along with all three volcano scales. In presets from older versions, these eight sliders start at 1.0.
- Existing worlds keep their land. Landmasses that are already computed keep their rivers and coasts; landmasses computed in 0.0.11 can have deltas. Structures from other mods that are placed in rings can move by up to 13 chunks.
- Back up your world first, since there is no way back to 0.0.10. Do not put a preset exported from 0.0.11 into an existing world.
- Saved landmasses open much faster, and leaving a world stops a running computation. Leaving can still take minutes while a new world is being created.
- Full mode and Quick Hydrology need no more CPU time or memory than in 0.0.10.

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
