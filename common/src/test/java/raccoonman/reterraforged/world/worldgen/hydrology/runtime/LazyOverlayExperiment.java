package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.io.IOException;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.concurrent.ThreadPools;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/**
 * The headless stop-or-go experiment of the lazy overlay; not a test, a main. It generates one window of a world through RTF's
 * real tile path and its uncached point path, first with every landmass computed beforehand (eager), then lazily in shuffled
 * orders on 1, 4 and 16 requesting threads, and compares every cell. It also runs the same window with the same computed
 * islands under today's fixed-set overlay, and measures how far owned nodes and RTF's own rivers reach from coarse land.
 * <p>
 * Modes: {@code survey key=value...} prints the coarse land and the landmasses of a region; {@code necks key=value...} counts
 * the land that joins coarse components below the coarse grid; {@code run key=value...} runs the experiment. No Minecraft world
 * is opened and nothing is read from or written to a save.
 */
public final class LazyOverlayExperiment {
	private static final int CELL_FIELDS = 32;

	private LazyOverlayExperiment() {
	}

	public static void main(String[] args) throws Exception {
		Map<String, String> options = new HashMap<>();
		for (int i = 1; i < args.length; i++) {
			int at = args[i].indexOf('=');
			options.put(args[i].substring(0, at), args[i].substring(at + 1));
		}
		long fields = Arrays.stream(Cell.class.getFields()).filter(field -> !Modifier.isStatic(field.getModifiers())).count();
		if (fields != CELL_FIELDS) {
			throw new IllegalStateException("Cell has " + fields + " fields, the digest covers " + CELL_FIELDS);
		}
		TestContexts.bootstrapMinecraft();
		switch (args[0]) {
			case "survey" -> survey(options);
			case "necks" -> necks(options);
			case "run" -> new LazyOverlayExperiment.Run(options).run();
			default -> throw new IllegalArgumentException("survey, necks or run");
		}
		System.exit(0);
	}

	static Preset preset(Map<String, String> options) throws IOException {
		String name = options.getOrDefault("preset", "default");
		Preset preset;
		if (name.equals("default")) {
			preset = Presets.makeRTFDefault();
		} else {
			try (var reader = Files.newBufferedReader(Path.of(name))) {
				preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
			}
		}
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.valueOf(options.getOrDefault("quality", "DRAFT"));
		return preset;
	}

	static int number(Map<String, String> options, String key, int fallback) {
		String value = options.get(key);
		return value == null ? fallback : Integer.parseInt(value);
	}

	// ---- survey ----------------------------------------------------------------------------------------------------------

	static void survey(Map<String, String> options) throws IOException {
		Preset preset = preset(options);
		long seed = Long.parseLong(options.getOrDefault("seed", "0"));
		Path out = Path.of(options.get("out"));
		Files.createDirectories(out.getParent());
		int minX = Math.floorDiv(number(options, "minX", -8192), 256), minZ = Math.floorDiv(number(options, "minZ", -8192), 256);
		int maxX = Math.floorDiv(number(options, "maxX", 8192), 256), maxZ = Math.floorDiv(number(options, "maxZ", 8192), 256);
		ProvisionalLandmassSource source = new ProvisionalLandmassSource(preset, TestContexts.noise(preset), seed, out.getParent().resolve("survey-stores"));
		CoarseLandBitmap bitmap = source.bitmap();
		Long2IntOpenHashMap planOf = new Long2IntOpenHashMap();
		planOf.defaultReturnValue(-1);
		List<LandmassSource.Plan> plans = new ArrayList<>();
		long begun = System.nanoTime();
		for (int gz = minZ; gz <= maxZ; gz++) {
			for (int gx = minX; gx <= maxX; gx++) {
				if (!bitmap.land(gx, gz) || planOf.containsKey(CoarseMask.pack(gx, gz))) {
					continue;
				}
				for (LandmassSource.Plan plan : source.locate(gx, gz)) {
					int index = plans.size();
					plans.add(plan);
					for (int i = 0; i < plan.coarseLand().size(); i++) {
						if (!planOf.containsKey(plan.coarseLand().node(i))) {
							planOf.put(plan.coarseLand().node(i), index);
						}
					}
				}
			}
		}
		String symbols = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
		try (PrintStream print = new PrintStream(Files.newOutputStream(out), true, "UTF-8")) {
			print.printf(Locale.ROOT, "survey preset=%s seed=%d quality=%s nodes x %d..%d z %d..%d (one character = one coarse node = 256 blocks); located in %.1f s, resolver runs %d (%.1f s), overlap nodes %d, escaped nodes %d%n",
				options.getOrDefault("preset", "default"), seed, preset.fluvialErosion().quality, minX, maxX, minZ, maxZ, (System.nanoTime() - begun) / 1e9,
				source.resolves(), source.resolveNanos() / 1e9, source.overlapNodes(), source.escapedNodes());
			for (ProvisionalLandmassSource.Variants variants : source.variants()) {
				print.printf(Locale.ROOT, "union: landmass %d,%d is the union of %d starts: its own start resolves %d coarse nodes, the union has %d%n",
					CoarseMask.unpackX(variants.start()) * 256, CoarseMask.unpackZ(variants.start()) * 256, variants.starts(), variants.ownNodes(), variants.unionNodes());
			}
			for (int i = 0; i < plans.size(); i++) {
				LandmassSource.Plan plan = plans.get(i);
				CoarseMask mask = plan.coarseLand();
				print.printf(Locale.ROOT, "landmass %c #%d start %d,%d nodes %d blocks x %d..%d z %d..%d%s%n", symbols.charAt(i % symbols.length()), i, plan.startBlockX(),
					plan.startBlockZ(), mask.size(), mask.minX() * 256, mask.maxX() * 256, mask.minZ() * 256, mask.maxZ() * 256,
					plan.refusal() == null ? "" : " REFUSED " + plan.refusal().kind() + ": " + plan.refusal().detail());
			}
			print.printf(Locale.ROOT, "map: first column is block x %d, first row is block z %d%n", minX * 256, minZ * 256);
			for (int gz = minZ; gz <= maxZ; gz++) {
				StringBuilder row = new StringBuilder();
				for (int gx = minX; gx <= maxX; gx++) {
					int plan = planOf.get(CoarseMask.pack(gx, gz));
					row.append(!bitmap.land(gx, gz) ? '.' : plan < 0 ? '#' : symbols.charAt(plan % symbols.length()));
				}
				print.printf(Locale.ROOT, "%7d %s%n", gz * 256, row);
			}
		}
		source.close();
		System.out.println("survey written to " + out + ", landmasses " + plans.size());
	}

	// ---- necks ---------------------------------------------------------------------------------------------------------------

	// Land that joins coarse components below the coarse grid. Coarse components are whole connected parts of the coarse land
	// (4-neighbour or 8-neighbour steps on the 256-block grid), found by flooding the bitmap; fine land is sampled inside the
	// region only, at several steps. A fine land component that holds nodes of two coarse components is a neck between them.
	static void necks(Map<String, String> options) throws IOException {
		Preset preset = preset(options);
		long seed = Long.parseLong(options.getOrDefault("seed", "0"));
		Path out = Path.of(options.get("out"));
		Files.createDirectories(out.getParent());
		int margin = number(options, "margin", 768);
		int minX = Math.floorDiv(number(options, "minX", 0) - margin, 256) * 256, minZ = Math.floorDiv(number(options, "minZ", 0) - margin, 256) * 256;
		int maxX = Math.ceilDiv(number(options, "maxX", 0) + margin, 256) * 256, maxZ = Math.ceilDiv(number(options, "maxZ", 0) + margin, 256) * 256;
		GeneratorContext plain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), (int) seed, 3, 0, 2, null);
		TerrainSurfaceSampler sampler = TerrainSurfaceSampler.heightmap(plain.generator.getHeightmap());
		CoarseLandBitmap.LandTest land = (x, z) -> {
			TerrainSurfaceSampler.Sample sample = new TerrainSurfaceSampler.Sample();
			sampler.sample(x, z, sample);
			return sample.land();
		};
		CoarseLandBitmap bitmap = new CoarseLandBitmap(land);
		try (PrintStream print = new PrintStream(Files.newOutputStream(out), true, "UTF-8")) {
			print.printf(Locale.ROOT, "necks preset=%s seed=%d region blocks x %d..%d z %d..%d (the window and %d blocks around it, to whole coarse cells)%n",
				options.getOrDefault("preset", "default"), seed, minX, maxX, minZ, maxZ, margin);
			int[] fineSteps = { 8, 16, 32, 64, 128 };
			boolean[][] fine = new boolean[fineSteps.length][];
			for (int s = 0; s < fineSteps.length; s++) {
				int step = fineSteps[s], width = (maxX - minX) / step + 1, height = (maxZ - minZ) / step + 1;
				fine[s] = new boolean[width * height];
				for (int j = 0; j < height; j++) {
					for (int i = 0; i < width; i++) {
						fine[s][j * width + i] = land.land(minX + i * step, minZ + j * step);
					}
				}
			}
			for (int coarseRule : new int[] { 4, 8 }) {
				// Whole coarse components of the coarse land nodes inside the region.
				Long2IntOpenHashMap componentOf = new Long2IntOpenHashMap();
				componentOf.defaultReturnValue(-1);
				List<Integer> sizes = new ArrayList<>();
				for (int gz = minZ / 256; gz <= maxZ / 256; gz++) {
					for (int gx = minX / 256; gx <= maxX / 256; gx++) {
						if (!bitmap.land(gx, gz) || componentOf.containsKey(CoarseMask.pack(gx, gz))) {
							continue;
						}
						int id = sizes.size(), size = 0;
						java.util.ArrayDeque<long[]> queue = new java.util.ArrayDeque<>();
						componentOf.put(CoarseMask.pack(gx, gz), id);
						queue.add(new long[] { gx, gz });
						while (!queue.isEmpty()) {
							long[] node = queue.removeFirst();
							size++;
							for (int dz = -1; dz <= 1; dz++) {
								for (int dx = -1; dx <= 1; dx++) {
									if (dx == 0 && dz == 0 || coarseRule == 4 && dx != 0 && dz != 0) {
										continue;
									}
									int x = (int) node[0] + dx, z = (int) node[1] + dz;
									if (bitmap.land(x, z) && !componentOf.containsKey(CoarseMask.pack(x, z))) {
										componentOf.put(CoarseMask.pack(x, z), id);
										queue.add(new long[] { x, z });
									}
								}
							}
						}
						sizes.add(size);
					}
				}
				int single = 0, small = 0, medium = 0, large = 0;
				for (int size : sizes) {
					single += size == 1 ? 1 : 0;
					small += size > 1 && size <= 5 ? 1 : 0;
					medium += size > 5 && size <= 50 ? 1 : 0;
					large += size > 50 ? 1 : 0;
				}
				print.printf(Locale.ROOT, "coarse components by %d-neighbour steps with a node in the region: %d (of 1 node %d, 2-5 nodes %d, 6-50 nodes %d, larger %d)%n",
					coarseRule, sizes.size(), single, small, medium, large);
				for (int s = 0; s < fineSteps.length; s++) {
					for (int fineRule : new int[] { 8, 4 }) {
						int step = fineSteps[s], width = (maxX - minX) / step + 1, height = (maxZ - minZ) / step + 1;
						int[] label = new int[width * height];
						Arrays.fill(label, -1);
						int labels = 0;
						int[] stack = new int[width * height];
						for (int start = 0; start < label.length; start++) {
							if (!fine[s][start] || label[start] >= 0) {
								continue;
							}
							int top = 0;
							stack[top++] = start;
							label[start] = labels;
							while (top > 0) {
								int at = stack[--top], x = at % width, z = at / width;
								for (int dz = -1; dz <= 1; dz++) {
									for (int dx = -1; dx <= 1; dx++) {
										if (dx == 0 && dz == 0 || fineRule == 4 && dx != 0 && dz != 0) {
											continue;
										}
										int nx = x + dx, nz = z + dz;
										if (nx < 0 || nz < 0 || nx >= width || nz >= height) {
											continue;
										}
										int next = nz * width + nx;
										if (fine[s][next] && label[next] < 0) {
											label[next] = labels;
											stack[top++] = next;
										}
									}
								}
							}
							labels++;
						}
						// Which coarse components each fine component holds.
						Map<Integer, java.util.TreeSet<Integer>> held = new HashMap<>();
						for (int gz = minZ / 256; gz <= maxZ / 256; gz++) {
							for (int gx = minX / 256; gx <= maxX / 256; gx++) {
								int component = componentOf.get(CoarseMask.pack(gx, gz));
								if (component < 0) {
									continue;
								}
								int at = ((gz * 256 - minZ) / step) * width + (gx * 256 - minX) / step;
								held.computeIfAbsent(label[at], key -> new java.util.TreeSet<>()).add(component);
							}
						}
						int joining = 0, necks = 0;
						List<String> groups = new ArrayList<>();
						for (java.util.TreeSet<Integer> components : held.values()) {
							if (components.size() < 2) {
								continue;
							}
							joining++;
							necks += components.size() - 1;
							StringBuilder text = new StringBuilder();
							for (int component : components) {
								text.append(text.length() == 0 ? "" : "+").append(sizes.get(component));
							}
							groups.add(text.toString());
						}
						long orphanSamples = 0;
						int orphans = 0, largestOrphan = 0;
						int[] count = new int[labels];
						for (int value : label) {
							if (value >= 0) {
								count[value]++;
							}
						}
						for (int id = 0; id < labels; id++) {
							if (!held.containsKey(id)) {
								orphans++;
								orphanSamples += count[id];
								largestOrphan = Math.max(largestOrphan, count[id]);
							}
						}
						groups.sort(null);
						print.printf(Locale.ROOT, "  land sampled every %d blocks, %d-neighbour: %d land components in the region; %d of them join coarse components, %d necks in all%s; land components without a coarse node %d (%d blocks in all, the largest %d blocks)%n",
							step, fineRule, labels, joining, necks, groups.isEmpty() ? "" : " (coarse nodes of the joined components: " + String.join(", ", groups) + ")", orphans,
							orphanSamples * step * step, (long) largestOrphan * step * step);
					}
				}
			}
		}
		plain.close();
		System.out.println("necks written to " + out);
	}

	// ---- data -----------------------------------------------------------------------------------------------------------

	static long digest(Cell cell) {
		long h = 0xcbf29ce484222325L;
		h = mix(h, Float.floatToRawIntBits(cell.height));
		h = mix(h, Float.floatToRawIntBits(cell.heightErosion));
		h = mix(h, Float.floatToRawIntBits(cell.sediment));
		h = mix(h, Float.floatToRawIntBits(cell.gradient));
		h = mix(h, Float.floatToRawIntBits(cell.regionMoisture));
		h = mix(h, Float.floatToRawIntBits(cell.regionTemperature));
		h = mix(h, Float.floatToRawIntBits(cell.continentId));
		h = mix(h, Float.floatToRawIntBits(cell.continentEdge));
		h = mix(h, Float.floatToRawIntBits(cell.continentDistance));
		h = mix(h, Float.floatToRawIntBits(cell.terrainRegionId));
		h = mix(h, Float.floatToRawIntBits(cell.terrainRegionEdge));
		h = mix(h, Float.floatToRawIntBits(cell.terrainRegionCenterX));
		h = mix(h, Float.floatToRawIntBits(cell.terrainRegionCenterZ));
		h = mix(h, Float.floatToRawIntBits(cell.biomeRegionId));
		h = mix(h, Float.floatToRawIntBits(cell.biomeRegionEdge));
		h = mix(h, Float.floatToRawIntBits(cell.macroBiomeId));
		h = mix(h, Float.floatToRawIntBits(cell.riverMask));
		h = mix(h, cell.continentX);
		h = mix(h, cell.continentZ);
		h = mix(h, cell.continentCellX);
		h = mix(h, cell.continentCellZ);
		h = mix(h, cell.erosionMask ? 1 : 0);
		h = mix(h, cell.terrain == null ? -1 : cell.terrain.getId());
		h = mix(h, cell.biome == null ? -1 : cell.biome.ordinal());
		h = mix(h, Float.floatToRawIntBits(cell.erosion));
		h = mix(h, Float.floatToRawIntBits(cell.weirdness));
		h = mix(h, Float.floatToRawIntBits(cell.temperature));
		h = mix(h, Float.floatToRawIntBits(cell.moisture));
		h = mix(h, cell.fakeWaterBiome == null ? -1 : cell.fakeWaterBiome.ordinal());
		h = mix(h, Float.floatToRawIntBits(cell.beachNoise));
		h = mix(h, cell.fluvialLandform);
		h = mix(h, Float.floatToRawIntBits(cell.fluvialWaterLevel));
		return h;
	}

	private static long mix(long h, int value) {
		h ^= value & 0xFFFFFFFFL;
		h *= 0x100000001b3L;
		return h ^ (h >>> 29);
	}

	static boolean marked(Cell cell) {
		return cell.riverMask < 1.0F || cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland();
	}

	/** What is kept of a run of cells: a digest of every field, and the fields a difference is classed by. */
	static final class Cells {
		static final byte OWNED = 1, EROSION_MASK = 2, MARKED = 4, RIVERS_OFF = 8;
		final long[] hash;
		final float[] height, riverMask;
		final short[] terrain;
		final byte[] landform, flags, owner;
		boolean intersects;

		Cells(int count) {
			this.hash = new long[count];
			this.height = new float[count];
			this.riverMask = new float[count];
			this.terrain = new short[count];
			this.landform = new byte[count];
			this.flags = new byte[count];
			this.owner = new byte[count];
		}

		void set(int i, Cell cell, byte owner) {
			this.hash[i] = digest(cell);
			this.height[i] = cell.height;
			this.riverMask[i] = cell.riverMask;
			this.terrain[i] = (short) (cell.terrain == null ? -1 : cell.terrain.getId());
			this.landform[i] = cell.fluvialLandform;
			this.flags[i] = (byte) ((owner != 0 ? OWNED : 0) | (cell.erosionMask ? EROSION_MASK : 0) | (marked(cell) ? MARKED : 0));
			this.owner[i] = owner;
		}

		String describe(int i, int units) {
			return String.format(Locale.ROOT, "height %.4f (%.2f blocks) riverMask %.4f terrain %d landform %d flags %d owner %s", this.height[i],
				this.height[i] * units, this.riverMask[i], this.terrain[i], this.landform[i], this.flags[i], startText(ownerOf(this.owner[i])));
		}
	}

	// Owners as small numbers, one table for every run of the process: 0 is no owner.
	private static final Long2IntOpenHashMap OWNER_INDEX = new Long2IntOpenHashMap();
	private static final List<Long> OWNER_STARTS = new ArrayList<>();

	static synchronized byte ownerIndex(long start) {
		if (start == LazyFluvialOverlay.NO_OWNER) {
			return 0;
		}
		int index = OWNER_INDEX.get(start);
		if (index == 0) {
			OWNER_STARTS.add(start);
			index = OWNER_STARTS.size();
			if (index > Byte.MAX_VALUE) {
				throw new IllegalStateException("More than 127 owners in one experiment");
			}
			OWNER_INDEX.put(start, index);
		}
		return (byte) index;
	}

	static synchronized long ownerOf(byte index) {
		return index == 0 ? LazyFluvialOverlay.NO_OWNER : OWNER_STARTS.get(index - 1);
	}

	static String startText(long start) {
		return start == LazyFluvialOverlay.NO_OWNER ? "none" : CoarseMask.unpackX(start) * 256 + "," + CoarseMask.unpackZ(start) * 256;
	}

	/** One run's output: world tiles, add-on tiles, points; and what it cost. */
	static final class Snapshot {
		final String label;
		Cells[] world, addon;
		Cells points;
		long[] itemNanos;
		long wallNanos;
		long peakHeap, peakPools;
		String[] itemThread;

		Snapshot(String label) {
			this.label = label;
		}
	}

	@FunctionalInterface
	interface Owners {
		long ownerStart(int blockX, int blockZ);
	}

	// ---- run -------------------------------------------------------------------------------------------------------------

	static final class Run {
		final Map<String, String> options;
		final String name;
		final Preset preset;
		final HolderGetter<Noise> noises;
		final long seed;
		final Path out;
		final int tileSize = 3, batchCount;
		final int tx0, tz0, tilesX, tilesZ;
		final int[][] tiles, addonTiles, points;
		final LocalSeaRules rules;
		final int concurrency, workers;
		final PrintStream report;
		int units;
		double seaLevel;
		int border;

		Run(Map<String, String> options) throws IOException {
			this.options = options;
			this.name = options.get("name");
			this.preset = preset(options);
			this.noises = TestContexts.noise(this.preset);
			this.seed = Long.parseLong(options.getOrDefault("seed", "0"));
			this.out = Path.of(options.get("out")).resolve(this.name);
			Files.createDirectories(this.out);
			this.batchCount = number(options, "batch", 6);
			this.tx0 = number(options, "tx0", 0);
			this.tz0 = number(options, "tz0", 0);
			this.tilesX = number(options, "tilesX", 8);
			this.tilesZ = number(options, "tilesZ", 8);
			this.rules = new LocalSeaRules(number(options, "ownClip", LocalSeaRules.PROVISIONAL.ownClip()), number(options, "D", LocalSeaRules.PROVISIONAL.suppression()));
			this.concurrency = number(options, "concurrency", 2);
			this.workers = number(options, "workers", Math.clamp(Runtime.getRuntime().availableProcessors() - 2, 1, 16));
			int pool = number(options, "pool", 0);
			if (pool > 0) {
				ThreadPools.configureWorldGenThreads(pool);
			}
			this.tiles = new int[this.tilesX * this.tilesZ][];
			List<int[]> addon = new ArrayList<>();
			for (int j = 0; j < this.tilesZ; j++) {
				for (int i = 0; i < this.tilesX; i++) {
					this.tiles[j * this.tilesX + i] = new int[] { this.tx0 + i, this.tz0 + j };
					if (((i + 2 * j) & 3) == 0) {
						addon.add(new int[] { this.tx0 + i, this.tz0 + j });
					}
				}
			}
			this.addonTiles = addon.toArray(int[][]::new);
			Random random = new Random(0x5eed0001L);
			this.points = new int[number(options, "points", 20000)][];
			for (int i = 0; i < this.points.length; i++) {
				this.points[i] = new int[] { this.minBlockX() + random.nextInt(this.tilesX << 7), this.minBlockZ() + random.nextInt(this.tilesZ << 7) };
			}
			this.report = new PrintStream(Files.newOutputStream(this.out.resolve("report.txt")), true, "UTF-8");
			Levels levels = new Levels(this.preset.world().properties.terrainScaler(), this.preset.world().properties.seaLevel);
			this.units = levels.worldHeight;
			this.seaLevel = levels.water * levels.worldHeight;
		}

		int minBlockX() {
			return this.tx0 << 7;
		}

		int minBlockZ() {
			return this.tz0 << 7;
		}

		int maxBlockX() {
			return ((this.tx0 + this.tilesX) << 7) - 1;
		}

		int maxBlockZ() {
			return ((this.tz0 + this.tilesZ) << 7) - 1;
		}

		void say(String format, Object... arguments) {
			String line = String.format(Locale.ROOT, format, arguments);
			System.out.println(line);
			this.report.println(line);
		}

		record Lazy(LazyFluvialOverlay overlay, ProvisionalLandmassSource source) {
		}

		Lazy lazyOverlay(String label) {
			ProvisionalLandmassSource source = new ProvisionalLandmassSource(this.preset, this.noises, this.seed, this.out.resolve("stores").resolve(label));
			// Landmasses are kept in memory; every computation has the same workers, whoever asked for it.
			Exploration exploration = Exploration.inMemory(this.concurrency).withPresetQuality(this.preset.fluvialErosion().quality).withWorkers(this.workers,
				this.workers, this.workers);
			return new Lazy(new LazyFluvialOverlay(source.bitmap(), source, this.rules, this.units, exploration), source);
		}

		void run() throws Exception {
			this.say("experiment %s: preset %s seed %d quality %s; window tiles %d,%d + %d x %d = blocks x %d..%d z %d..%d; tile size %d batch %d; RTF pool %d threads; rules ownClip %d D %d trigger %d; landmass concurrency %d workers %d; -Xmx %d MiB; processors %d",
				this.name, this.options.getOrDefault("preset", "default"), this.seed, this.preset.fluvialErosion().quality, this.tx0, this.tz0, this.tilesX, this.tilesZ,
				this.minBlockX(), this.maxBlockX(), this.minBlockZ(), this.maxBlockZ(), this.tileSize, this.batchCount, ThreadPools.WORLD_GEN.getCorePoolSize(),
				this.rules.ownClip(), this.rules.suppression(), this.rules.trigger(), this.concurrency, this.workers, Runtime.getRuntime().maxMemory() >> 20,
				Runtime.getRuntime().availableProcessors());
			this.say("items: %d world tiles, %d add-on tiles, %d points", this.tiles.length, this.addonTiles.length, this.points.length);
			this.border = (raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Erosion.requiredRadius(this.preset.filters()) + 15) / 16 << 4;

			// Eager: every landmass the window needs first, then the items in their natural order on one thread.
			Lazy eagerLazy = this.lazyOverlay("eager");
			LazyFluvialOverlay eagerOverlay = eagerLazy.overlay();
			long begun = System.nanoTime();
			eagerOverlay.resolve(this.minBlockX() - this.border, this.minBlockZ() - this.border, this.maxBlockX() + this.border, this.maxBlockZ() + this.border);
			this.say("eager: resolved the window in %.1f s", (System.nanoTime() - begun) / 1e9);
			this.landmassTable("eager", eagerOverlay);
			this.costs("eager", eagerLazy);
			Snapshot eager = this.collect("eager", eagerOverlay, eagerOverlay::ownerStart, false, identity(), 1);
			this.say("eager: items in %.1f s, peak heap %d MiB; tile-pool resolves %d", eager.wallNanos / 1e9, eager.peakHeap >> 20, eagerOverlay.stats().tilePoolResolves());
			this.latency("eager", eager);
			this.compareTileKinds("eager", eager);

			List<LazyFluvialOverlay.Landmass> computed = new ArrayList<>();
			for (LazyFluvialOverlay.Landmass landmass : eagerOverlay.landmasses()) {
				if (landmass.island() != null) {
					computed.add(landmass);
				}
			}
			computed.sort(Comparator.comparingLong(LazyFluvialOverlay.Landmass::start));

			if (!this.options.getOrDefault("reference", "true").equals("false")) {
				// The same rules stated directly over the same islands.
				FixedSetLocalRules direct = new FixedSetLocalRules(this.rules, this.units);
				for (LazyFluvialOverlay.Landmass landmass : computed) {
					direct.add(landmass.start(), landmass.coarseLand(), landmass.island());
				}
				Snapshot reference = this.collect("direct-rules", direct, direct::ownerStart, false, identity(), 8);
				this.diff("direct statement of the rules vs eager", eager, reference, 12);
			}

			// Today's fixed-set overlay over the same islands: the largest first, then by distance of its coarse land box.
			List<LazyFluvialOverlay.Landmass> todayOrder = todayOrder(computed);
			List<RealisticFluvialOverlay.Island> islands = todayOrder.stream().map(landmass -> landmass.island()).toList();
			RealisticFluvialOverlay todayOverlay = new RealisticFluvialOverlay(islands, this.units);
			Owners todayOwners = (x, z) -> {
				for (int i = 0; i < islands.size(); i++) {
					RealisticFluvialOverlay.Island island = islands.get(i);
					if (x >= island.minX() && x <= island.maxX() && z >= island.minZ() && z <= island.maxZ() && island.reader().owned(x, z)) {
						return todayOrder.get(i).start();
					}
				}
				return LazyFluvialOverlay.NO_OWNER;
			};
			Snapshot today = this.collect("today-fixed-set", todayOverlay, todayOwners, false, identity(), 8);
			Census census = this.census(eagerOverlay, todayOverlay, todayOwners, computed);
			this.todayDiff(eager, today, census);
			today = null;
			census = null;
			this.coarseLandOwned(computed);

			this.reach(computed);
			this.riverReach(computed, todayOwners);
			if (!this.options.getOrDefault("j1", "true").equals("false")) {
				this.startDependence(computed);
			}

			// Lazy: a fresh overlay per run, items shuffled, on 1, 4 and 16 requesting threads.
			Map<Long, String> eagerHashes = hashes(eagerOverlay);
			int orders = number(this.options, "orders", 5);
			long totalDifferences = 0;
			List<String> summary = new ArrayList<>();
			for (String threadsText : this.options.getOrDefault("threads", "1,4,16").split(",")) {
				int threads = Integer.parseInt(threadsText.trim());
				for (int order = 1; order <= orders; order++) {
					String label = "lazy-t" + threads + "-o" + order;
					Lazy made = this.lazyOverlay(label);
					LazyFluvialOverlay overlay = made.overlay();
					Snapshot lazy = this.collect(label, overlay, overlay::ownerStart, true, shuffled(1000L * threads + order), threads);
					long differences = this.diff(label + " vs eager", eager, lazy, 12);
					Map<Long, String> lazyHashes = hashes(overlay);
					if (!lazyHashes.equals(eagerHashes)) {
						differences++;
						this.say("%s: LANDMASS SET DIFFERS from eager: lazy %s eager %s", label, lazyHashes, eagerHashes);
					}
					totalDifferences += differences;
					this.say("%s: %.1f s, peak heap %d MiB, differences %d", label, lazy.wallNanos / 1e9, lazy.peakHeap >> 20, differences);
					this.costs(label, made);
					this.latency(label, lazy);
					summary.add(String.format(Locale.ROOT, "%-14s %2d threads  differences %d  wall %6.1f s  peak heap %5d MiB  most waiting %2d  on tile-pool threads: resolves %d waits %d",
						label, threads, differences, lazy.wallNanos / 1e9, lazy.peakHeap >> 20, overlay.stats().maxWaiting(), overlay.stats().tilePoolResolves(),
						overlay.stats().tilePoolWaits()));
					overlay.close();
				}
			}
			summary.forEach(line -> this.say("%s", line));
			this.say("TOTAL lazy differences over all runs: %d", totalDifferences);
			eagerOverlay.close();
			this.report.close();
		}

		int itemCount() {
			return this.tiles.length + this.addonTiles.length + this.points.length;
		}

		int[] identity() {
			int[] order = new int[this.itemCount()];
			for (int i = 0; i < order.length; i++) {
				order[i] = i;
			}
			return order;
		}

		int[] shuffled(long seed) {
			int[] order = this.identity();
			Random random = new Random(seed);
			for (int i = order.length - 1; i > 0; i--) {
				int j = random.nextInt(i + 1);
				int swap = order[i];
				order[i] = order[j];
				order[j] = swap;
			}
			return order;
		}

		static Map<Long, String> hashes(LazyFluvialOverlay overlay) {
			Map<Long, String> hashes = new TreeMap<>();
			for (LazyFluvialOverlay.Landmass landmass : overlay.landmasses()) {
				if (landmass.island() != null) {
					hashes.put(landmass.start(), landmass.kept().storedFormHash());
				} else if (landmass.refusal() != null && landmass.plan().refusal() == null) {
					hashes.put(landmass.start(), "REFUSED " + landmass.refusal().kind());
				}
			}
			return hashes;
		}

		static List<LazyFluvialOverlay.Landmass> todayOrder(List<LazyFluvialOverlay.Landmass> computed) {
			if (computed.isEmpty()) {
				return List.of();
			}
			LazyFluvialOverlay.Landmass first = computed.stream().max(Comparator.comparingInt(landmass -> landmass.coarseLand().size())).orElseThrow();
			List<LazyFluvialOverlay.Landmass> order = new ArrayList<>(computed);
			order.sort(Comparator.<LazyFluvialOverlay.Landmass>comparingLong(landmass -> landmass == first ? -1L : boxDistanceSq(first.coarseLand(), landmass.coarseLand()))
				.thenComparingLong(LazyFluvialOverlay.Landmass::start));
			return order;
		}

		static long boxDistanceSq(CoarseMask a, CoarseMask b) {
			long dx = Math.max(0, Math.max(a.minX() - b.maxX(), b.minX() - a.maxX()));
			long dz = Math.max(0, Math.max(a.minZ() - b.maxZ(), b.minZ() - a.maxZ()));
			return dx * dx + dz * dz;
		}

		void landmassTable(String label, LazyFluvialOverlay overlay) {
			List<LazyFluvialOverlay.Landmass> all = new ArrayList<>(overlay.landmasses());
			all.sort(Comparator.comparingLong(LazyFluvialOverlay.Landmass::start));
			int ready = 0, refused = 0, untouched = 0;
			for (LazyFluvialOverlay.Landmass landmass : all) {
				CoarseMask mask = landmass.coarseLand();
				RealisticFluvialOverlay.Island island = landmass.island();
				String state;
				if (island != null) {
					ready++;
					LandmassSource.Timing timing = landmass.timing() == null ? LandmassSource.Timing.NONE : landmass.timing();
					StoredForm.Header header = island.reader().header();
					state = String.format(Locale.ROOT, "READY spacing %.0f lattice %d x %d (%d nodes) origin %.0f,%.0f owned box %d,%d..%d,%d continents %d hash %s prepared in %d ms (sample %d, solve %d, write %d, verify %d); resident vectors %d KiB, raster tiles %d of %d, streams %d, lakes %d",
						header.spacing, header.width, header.height, (long) header.width * header.height, header.originX, header.originZ, island.minX(), island.minZ(),
						island.maxX(), island.maxZ(), island.riverContinents().length, landmass.kept().storedFormHash().substring(0, 16),
						timing.prepareMillis(), timing.sampleMillis(), timing.solveMillis(), timing.writeMillis(), timing.verifyMillis(),
						island.reader().vectors().bytes() >> 10,
						island.tiles() == null ? 0 : island.tiles().resident(), header.tilesX * header.tilesZ,
						island.reader().vectors().streamCount, island.reader().vectors().lakeCount);
				} else if (landmass.refusal() != null) {
					refused++;
					state = "REFUSED " + landmass.refusal().kind() + ": " + landmass.refusal().detail();
				} else {
					untouched++;
					state = "located only (not needed by the window)";
				}
				this.say("%s landmass start %s coarse nodes %d blocks x %d..%d z %d..%d: %s", label, startText(landmass.start()), mask.size(), mask.minX() * 256,
					mask.maxX() * 256, mask.minZ() * 256, mask.maxZ() * 256, state);
			}
			this.say("%s landmasses: %d computed, %d refused, %d located only", label, ready, refused, untouched);
		}

		void costs(String label, Lazy made) {
			LazyFluvialOverlay overlay = made.overlay();
			ProvisionalLandmassSource source = made.source();
			LazyOverlayStats stats = overlay.stats();
			this.say("%s provisional start rule: resolver runs %d (%.2f s), coarse nodes resolved again from a later start %d, nodes joined from outside the cluster %d",
				label, source.resolves(), source.resolveNanos() / 1e9, source.overlapNodes(), source.escapedNodes());
			for (ProvisionalLandmassSource.Variants variants : source.variants()) {
				this.say("%s landmass %s is the union of %d starts: its own start resolves %d coarse nodes, the union has %d", label, startText(variants.start()),
					variants.starts(), variants.ownNodes(), variants.unionNodes());
			}
			long locateNanos = 0;
			for (LazyOverlayStats.Located located : stats.located()) {
				locateNanos += located.nanos();
				this.say("%s locate at node %d,%d on %s: %.2f s, %d landmasses, %d coarse nodes", label, located.gridX(), located.gridZ(), located.thread(),
					located.nanos() / 1e9, located.landmasses(), located.coarseNodes());
			}
			for (LazyOverlayStats.Flight flight : stats.flights()) {
				this.say("%s flight %s: queued %.2f s, computed %.2f s, %s", label, startText(flight.landmass()), flight.queuedNanos() / 1e9, flight.computeNanos() / 1e9,
					flight.result());
			}
			Map<Long, long[]> perLandmass = new TreeMap<>();
			int pointWaits = 0;
			for (LazyOverlayStats.Wait wait : stats.waits()) {
				long[] entry = perLandmass.computeIfAbsent(wait.landmass(), key -> new long[4]);
				entry[0]++;
				entry[1] = Math.max(entry[1], wait.nanos());
				entry[2] += wait.nanos();
				if (wait.started()) {
					entry[3] = wait.nanos();
				}
				pointWaits += wait.point() ? 1 : 0;
			}
			for (Map.Entry<Long, long[]> entry : perLandmass.entrySet()) {
				long[] v = entry.getValue();
				this.say("%s waits for %s: %d threads waited, first toucher %.2f s, longest %.2f s, mean %.2f s", label, startText(entry.getKey()), v[0], v[3] / 1e9,
					v[1] / 1e9, v[2] / 1e9 / v[0]);
			}
			this.say("%s costs: locate total %.2f s; waits %d (%d began in a point query); most threads waiting at once %d (%d of them in intersects); most computations at once %d; cells resolved %d (%d by a point query); on RTF tile-pool threads: resolves %d, waits %d; contested decisions %d; bitmap pages %d (%.2f s)",
				label, locateNanos / 1e9, stats.waits().size(), pointWaits, stats.maxWaiting(), stats.maxWaitingInIntersects(), stats.maxComputing(), stats.cellsResolved(), stats.cellsResolvedByPoint(),
				stats.tilePoolResolves(), stats.tilePoolWaits(), stats.contestedBlocks(), overlay.bitmap().filledPages(), overlay.bitmap().fillNanos() / 1e9);
		}

		void latency(String label, Snapshot snapshot) {
			long[] sorted = snapshot.itemNanos.clone();
			Arrays.sort(sorted);
			int worst = 0;
			int slow = 0;
			for (int i = 0; i < snapshot.itemNanos.length; i++) {
				if (snapshot.itemNanos[i] > snapshot.itemNanos[worst]) {
					worst = i;
				}
				slow += snapshot.itemNanos[i] > 1_000_000_000L ? 1 : 0;
			}
			this.say("%s item latency: median %.1f ms, p99 %.1f ms, max %.2f s (%s on %s); items over 1 s: %d of %d", label, sorted[sorted.length / 2] / 1e6,
				sorted[(int) (sorted.length * 0.99)] / 1e6, sorted[sorted.length - 1] / 1e9, this.itemText(worst), snapshot.itemThread[worst], slow, sorted.length);
		}

		String itemText(int item) {
			if (item < this.tiles.length) {
				return "world tile " + this.tiles[item][0] + "," + this.tiles[item][1];
			}
			item -= this.tiles.length;
			if (item < this.addonTiles.length) {
				return "add-on tile " + this.addonTiles[item][0] + "," + this.addonTiles[item][1];
			}
			item -= this.addonTiles.length;
			return "point " + this.points[item][0] + "," + this.points[item][1];
		}

		// Runs every item through the overlay: world tiles and add-on tiles through TileCache and TileGenerator, points through the
		// uncached WorldLookup path of a context that never loads a tile.
		Snapshot collect(String label, FluvialOverlay overlay, Owners owners, boolean registry, int[] order, int threads) throws Exception {
			Snapshot snapshot = new Snapshot(label);
			GeneratorContext world = GeneratorContext.makeCached(this.preset, this.noises, (int) this.seed, this.tileSize, this.batchCount, true, overlay);
			GeneratorContext addon;
			FluvialOverlayRegistry.Registration registration = null;
			Object server = new Object();
			if (registry) {
				// As an add-on builds its context: no overlay argument, found through the registry of this process.
				registration = FluvialOverlayRegistry.global().register(overlay, this.seed, FluvialOverlayRegistry.OVERWORLD, this.preset, server);
				addon = GeneratorContext.makeBackground(this.preset, this.noises, (int) this.seed, this.tileSize, this.batchCount, true);
				if (addon.fluvialOverlay() != overlay) {
					throw new IllegalStateException("The add-on context did not get the registered overlay");
				}
			} else {
				addon = GeneratorContext.makeBackground(this.preset, this.noises, (int) this.seed, this.tileSize, this.batchCount, true, overlay);
			}
			GeneratorContext lookups = GeneratorContext.makeCached(this.preset, this.noises, (int) this.seed, this.tileSize, this.batchCount, false, overlay);
			this.units = world.levels.worldHeight;
			this.seaLevel = world.levels.water * world.levels.worldHeight;
			snapshot.world = new Cells[this.tiles.length];
			snapshot.addon = new Cells[this.addonTiles.length];
			snapshot.points = new Cells(this.points.length);
			snapshot.itemNanos = new long[order.length];
			snapshot.itemThread = new String[order.length];
			for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
				pool.resetPeakUsage();
			}
			AtomicLong peak = new AtomicLong();
			Thread meter = new Thread(() -> {
				Runtime vm = Runtime.getRuntime();
				while (!Thread.currentThread().isInterrupted()) {
					peak.accumulateAndGet(vm.totalMemory() - vm.freeMemory(), Math::max);
					try {
						Thread.sleep(20L);
					} catch (InterruptedException stop) {
						return;
					}
				}
			}, "lazy-experiment-heap");
			meter.setDaemon(true);
			meter.start();
			AtomicInteger next = new AtomicInteger();
			AtomicInteger ids = new AtomicInteger();
			ExecutorService workers = Executors.newFixedThreadPool(threads, task -> {
				Thread thread = new Thread(task, "c2me-like-worker-" + ids.incrementAndGet());
				thread.setDaemon(true);
				return thread;
			});
			long begun = System.nanoTime();
			List<Future<?>> futures = new ArrayList<>();
			for (int t = 0; t < threads; t++) {
				futures.add(workers.submit(() -> {
					Cell cell = new Cell(), base = new Cell();
					for (int at = next.getAndIncrement(); at < order.length; at = next.getAndIncrement()) {
						int item = order[at];
						long started = System.nanoTime();
						if (item < this.tiles.length) {
							snapshot.world[item] = this.tile(world, overlay, owners, this.tiles[item]);
						} else if (item < this.tiles.length + this.addonTiles.length) {
							snapshot.addon[item - this.tiles.length] = this.tile(addon, overlay, owners, this.addonTiles[item - this.tiles.length]);
						} else {
							int p = item - this.tiles.length - this.addonTiles.length;
							int x = this.points[p][0], z = this.points[p][1];
							lookups.lookup.applyCell(cell.reset(), x, z, false, true);
							byte owner = ownerIndex(owners.ownerStart(x, z));
							snapshot.points.set(p, cell, owner);
							// The overlay's own answer about RTF's rivers at this point, asked as the generator asks it.
							lookups.lookup.getHeightmap().applyTerrain(base.reset(), x, z);
							if (owner == 0 && overlay.suppressesLegacyRivers(base, x, z)) {
								snapshot.points.flags[p] |= Cells.RIVERS_OFF;
							}
						}
						snapshot.itemNanos[item] = System.nanoTime() - started;
						snapshot.itemThread[item] = Thread.currentThread().getName();
					}
					return null;
				}));
			}
			try {
				for (Future<?> future : futures) {
					future.get();
				}
			} finally {
				workers.shutdownNow();
				meter.interrupt();
				snapshot.wallNanos = System.nanoTime() - begun;
				long pools = 0;
				for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
					if (pool.getType() == MemoryType.HEAP) {
						pools += pool.getPeakUsage().getUsed();
					}
				}
				snapshot.peakHeap = peak.get();
				snapshot.peakPools = pools;
				if (registration != null) {
					FluvialOverlayRegistry.global().unregister(registration);
				}
				world.close();
				addon.close();
				lookups.close();
			}
			return snapshot;
		}

		Cells tile(GeneratorContext context, FluvialOverlay overlay, Owners owners, int[] position) {
			int chunkX = position[0] << this.tileSize, chunkZ = position[1] << this.tileSize;
			Tile tile = context.cache.provideAtChunk(chunkX, chunkZ);
			Size size = tile.getBlockSize();
			Cell[] backing = tile.getBacking();
			int originX = tile.getBlockX() - size.border(), originZ = tile.getBlockZ() - size.border();
			Cells cells = new Cells(size.total() * size.total());
			cells.intersects = overlay.intersects(originX, originZ, originX + size.total() - 1, originZ + size.total() - 1);
			long lastOwner = LazyFluvialOverlay.NO_OWNER;
			byte lastIndex = 0;
			for (int z = 0; z < size.total(); z++) {
				for (int x = 0; x < size.total(); x++) {
					long owner = owners.ownerStart(originX + x, originZ + z);
					if (owner != lastOwner) {
						lastOwner = owner;
						lastIndex = ownerIndex(owner);
					}
					cells.set(z * size.total() + x, backing[size.indexOf(x, z)], lastIndex);
				}
			}
			// As the chunk generator does when the last chunk of a tile is done: the cache forgets the tile.
			for (int dz = 0; dz < 1 << this.tileSize; dz++) {
				for (int dx = 0; dx < 1 << this.tileSize; dx++) {
					context.cache.dropAtChunk(chunkX + dx, chunkZ + dz);
				}
			}
			return cells;
		}

		void compareTileKinds(String label, Snapshot snapshot) {
			long different = 0;
			for (int a = 0; a < this.addonTiles.length; a++) {
				Cells addon = snapshot.addon[a];
				Cells world = snapshot.world[(this.addonTiles[a][1] - this.tz0) * this.tilesX + (this.addonTiles[a][0] - this.tx0)];
				for (int i = 0; i < addon.hash.length; i++) {
					different += addon.hash[i] != world.hash[i] || addon.owner[i] != world.owner[i] ? 1 : 0;
				}
			}
			this.say("%s: add-on tiles (background pool) against the world's tiles: %d cells differ", label, different);
		}

		// Cells of a run against the reference, each item against the same item; prints counts and the first examples.
		long diff(String label, Snapshot reference, Snapshot run, int examples) {
			long[] counts = new long[6];
			long cells = 0;
			List<String> shown = new ArrayList<>();
			for (int kind = 0; kind < 3; kind++) {
				Cells[] expected = kind == 0 ? reference.world : kind == 1 ? reference.addon : new Cells[] { reference.points };
				Cells[] actual = kind == 0 ? run.world : kind == 1 ? run.addon : new Cells[] { run.points };
				for (int t = 0; t < expected.length; t++) {
					Cells a = expected[t], b = actual[t];
					cells += a.hash.length;
					if (kind < 2 && a.intersects != b.intersects) {
						counts[5]++;
						if (shown.size() < examples) {
							shown.add(String.format(Locale.ROOT, "intersects differs on %s: reference %s run %s", kind == 0 ? this.itemText(t) : this.itemText(this.tiles.length + t),
								a.intersects, b.intersects));
						}
					}
					for (int i = 0; i < a.hash.length; i++) {
						if (a.hash[i] == b.hash[i] && a.owner[i] == b.owner[i] && a.flags[i] == b.flags[i]) {
							continue;
						}
						int type = a.owner[i] != b.owner[i] ? 0 : a.height[i] != b.height[i] ? 1 : a.riverMask[i] != b.riverMask[i] || a.terrain[i] != b.terrain[i] ? 2
							: a.landform[i] != b.landform[i] ? 3 : 4;
						counts[type]++;
						if (shown.size() < examples) {
							shown.add(String.format(Locale.ROOT, "%s at %s: reference [%s] run [%s]", new String[] { "owner", "height", "river", "landform", "other field or rivers-off answer" }[type],
								this.where(kind, t, i), a.describe(i, this.units), b.describe(i, this.units)));
						}
					}
				}
			}
			long total = counts[0] + counts[1] + counts[2] + counts[3] + counts[4] + counts[5];
			this.say("%s: %d cells compared; differences %d (owner %d, height %d, river mask or terrain %d, landform %d, another field or the answer about RTF's rivers %d, intersects %d)", label,
				cells, total, counts[0], counts[1], counts[2], counts[3], counts[4], counts[5]);
			shown.forEach(line -> this.say("  %s", line));
			return total;
		}

		String where(int kind, int item, int index) {
			if (kind == 2) {
				return "point " + this.points[index][0] + "," + this.points[index][1];
			}
			int[] tile = kind == 0 ? this.tiles[item] : this.addonTiles[item];
			int total = (1 << (this.tileSize + 4)) + 2 * this.border;
			int x = (tile[0] << 7) - this.border + index % total, z = (tile[1] << 7) - this.border + index / total;
			return (kind == 0 ? "world" : "add-on") + " tile " + tile[0] + "," + tile[1] + " block " + x + "," + z;
		}

		// ---- what the local rules change against today's overlay ------------------------------------------------------------

		/** Per block of the window and its tile border: whether the two rule sets decide it differently. */
		static final class Census {
			final int minX, minZ, width, height;
			final boolean[] differs;

			Census(int minX, int minZ, int width, int height) {
				this.minX = minX;
				this.minZ = minZ;
				this.width = width;
				this.height = height;
				this.differs = new boolean[width * height];
			}

			boolean decisionDiffers(int x, int z) {
				return this.differs[(z - this.minZ) * this.width + (x - this.minX)];
			}
		}

		static final int[] DISTANCES = { 256, 512, 768, 1024 };

		// Every block of the window and its tile border under today's fixed-set rules and under the local rules, same islands:
		// who owns it, whether RTF's rivers are off, and whether an RTF river is there to return.
		Census census(LazyFluvialOverlay eager, RealisticFluvialOverlay today, Owners todayOwners, List<LazyFluvialOverlay.Landmass> computed) throws Exception {
			int minX = this.minBlockX() - this.border, minZ = this.minBlockZ() - this.border;
			int width = (this.tilesX << 7) + 2 * this.border, height = (this.tilesZ << 7) + 2 * this.border;
			Census census = new Census(minX, minZ, width, height);
			GeneratorContext plain = GeneratorContext.makeUncached(this.preset, this.noises, (int) this.seed, 3, 0, 2, null);
			Heightmap heightmap = plain.generator.getHeightmap();
			int d = DISTANCES.length;
			// 0 blocks, 1 owned today, 2 owned new, 3 today only, 4 new only, 5 another landmass, 6 owned by two or more islands,
			// 7 off today, 8 overlay's own answer disagrees with the distance; then per distance: off, off today only, of those
			// marked, off new only.
			long[] totals = new long[9 + 4 * d];
			long[][] bands = new long[d][8];
			String[] examples = new String[4 + d];
			ExecutorService pool = Executors.newFixedThreadPool(8, task -> {
				Thread thread = new Thread(task, "lazy-experiment-census");
				thread.setDaemon(true);
				return thread;
			});
			List<Future<?>> futures = new ArrayList<>();
			AtomicInteger nextRow = new AtomicInteger();
			int configured = -1;
			for (int k = 0; k < d; k++) {
				configured = DISTANCES[k] == this.rules.suppression() ? k : configured;
			}
			int configuredIndex = configured;
			for (int t = 0; t < 8; t++) {
				futures.add(pool.submit(() -> {
					Cell base = new Cell(), river = new Cell();
					long[] mine = new long[totals.length];
					long[][] myBands = new long[d][8];
					for (int row = nextRow.getAndIncrement(); row < height; row = nextRow.getAndIncrement()) {
						int z = minZ + row;
						for (int column = 0; column < width; column++) {
							int x = minX + column;
							long ownerToday = todayOwners.ownerStart(x, z), ownerNew = eager.ownerStart(x, z);
							int i = row * width + column;
							mine[0]++;
							mine[1] += ownerToday != LazyFluvialOverlay.NO_OWNER ? 1 : 0;
							mine[2] += ownerNew != LazyFluvialOverlay.NO_OWNER ? 1 : 0;
							if (ownerToday != ownerNew) {
								census.differs[i] = true;
								int slot = ownerNew == LazyFluvialOverlay.NO_OWNER ? 3 : ownerToday == LazyFluvialOverlay.NO_OWNER ? 4 : 5;
								mine[slot]++;
								if (examples[slot - 3] == null) {
									note(examples, slot - 3, String.format(Locale.ROOT, "block %d,%d today %s new %s", x, z, startText(ownerToday), startText(ownerNew)));
								}
							}
							if (ownerToday != LazyFluvialOverlay.NO_OWNER) {
								int owners = 0;
								for (LazyFluvialOverlay.Landmass landmass : computed) {
									RealisticFluvialOverlay.Island island = landmass.island();
									owners += x >= island.minX() && x <= island.maxX() && z >= island.minZ() && z <= island.maxZ() && island.reader().owned(x, z) ? 1 : 0;
								}
								if (owners > 1) {
									mine[6]++;
									if (examples[3] == null) {
										note(examples, 3, String.format(Locale.ROOT, "block %d,%d today %s new %s", x, z, startText(ownerToday), startText(ownerNew)));
									}
								}
							}
							if (ownerToday != LazyFluvialOverlay.NO_OWNER && ownerNew != LazyFluvialOverlay.NO_OWNER) {
								continue;
							}
							heightmap.applyTerrain(base.reset(), x, z);
							if (base.height * (double) this.units >= this.seaLevel) {
								continue;
							}
							boolean suppressedToday = ownerToday == LazyFluvialOverlay.NO_OWNER && today.suppressesLegacyRivers(base, x, z);
							double distance = nearestWithKey(computed, RealisticFluvialOverlay.continentKey(base.continentX, base.continentZ), x, z);
							mine[7] += suppressedToday ? 1 : 0;
							if (!suppressedToday && distance > DISTANCES[d - 1]) {
								continue;
							}
							river.copyFrom(base);
							heightmap.applyRivers(river, x, z, heightmap.continent().getRivermap(river));
							boolean marked = marked(river);
							for (int k = 0; k < d; k++) {
								boolean suppressedNew = ownerNew == LazyFluvialOverlay.NO_OWNER && distance <= DISTANCES[k];
								mine[9 + 4 * k] += suppressedNew ? 1 : 0;
								if (suppressedToday && !suppressedNew) {
									mine[10 + 4 * k]++;
									if (marked) {
										mine[11 + 4 * k]++;
										myBands[k][band(distance)]++;
										if (examples[4 + k] == null) {
											note(examples, 4 + k, String.format(Locale.ROOT, "block %d,%d, base %.1f blocks, river mask %.3f, %.0f blocks from the coarse land", x, z,
												base.height * this.units, river.riverMask, distance));
										}
									}
								}
								mine[12 + 4 * k] += !suppressedToday && suppressedNew ? 1 : 0;
								if (k == configuredIndex) {
									census.differs[i] |= suppressedToday != suppressedNew;
									mine[8] += suppressedNew != (ownerNew == LazyFluvialOverlay.NO_OWNER && eager.suppressesLegacyRivers(base, x, z)) ? 1 : 0;
								}
							}
						}
					}
					synchronized (totals) {
						for (int k = 0; k < totals.length; k++) {
							totals[k] += mine[k];
						}
						for (int k = 0; k < d; k++) {
							for (int b = 0; b < 8; b++) {
								bands[k][b] += myBands[k][b];
							}
						}
					}
					return null;
				}));
			}
			for (Future<?> future : futures) {
				future.get();
			}
			pool.shutdownNow();
			plain.close();
			this.say("rules census over %d blocks (window and tile border), each block decided under today's fixed-set rules and under the local rules, same islands:", totals[0]);
			this.say("  owned today %d, owned under the local rules %d; owned by two or more islands %d (%s)", totals[1], totals[2], totals[6], example(examples, 3));
			this.say("  owner differs: owned today only %d (%s); owned under the local rules only %d (%s); another landmass %d (%s)", totals[3], example(examples, 0),
				totals[4], example(examples, 1), totals[5], example(examples, 2));
			this.say("  RTF's rivers off in unowned below-sea cells today: %d; the overlay's own answer against the distance at D=%d disagrees on %d cells", totals[7],
				this.rules.suppression(), totals[8]);
			for (int k = 0; k < d; k++) {
				this.say("  D=%d: off %d; off today only %d, of them carrying an RTF river mark %d (%s), by distance to the coarse land %s; off under the local rule only %d",
					DISTANCES[k], totals[9 + 4 * k], totals[10 + 4 * k], totals[11 + 4 * k], example(examples, 4 + k), bandText(bands[k]), totals[12 + 4 * k]);
			}
			return census;
		}

		static final String[] BANDS = { "0-128", "128-256", "256-384", "384-512", "512-768", "768-1024", "1024-2048", "over 2048" };

		static int band(double distance) {
			return distance < 128 ? 0 : distance < 256 ? 1 : distance < 384 ? 2 : distance < 512 ? 3 : distance < 768 ? 4 : distance < 1024 ? 5 : distance < 2048 ? 6 : 7;
		}

		static String bandText(long[] bands) {
			StringBuilder text = new StringBuilder();
			for (int i = 0; i < bands.length; i++) {
				text.append(i == 0 ? "" : ", ").append(BANDS[i]).append(": ").append(bands[i]);
			}
			return text.toString();
		}

		static double nearestWithKey(List<LazyFluvialOverlay.Landmass> computed, long key, int x, int z) {
			long best = Long.MAX_VALUE;
			for (LazyFluvialOverlay.Landmass landmass : computed) {
				boolean mine = false;
				for (long continent : landmass.island().riverContinents()) {
					mine |= continent == key;
				}
				if (mine) {
					best = Math.min(best, nearest(landmass.coarseLand(), x, z));
				}
			}
			return best == Long.MAX_VALUE ? Double.POSITIVE_INFINITY : Math.sqrt(best);
		}

		// Squared distance to the nearest node of the mask however far, searched in widening squares.
		static long nearest(CoarseMask mask, int x, int z) {
			for (int limit = 512; limit <= 1 << 22; limit <<= 1) {
				long found = mask.nearestSq(x, z, limit);
				if (found != Long.MAX_VALUE) {
					return found;
				}
			}
			return Long.MAX_VALUE;
		}

		static void note(String[] examples, int slot, String text) {
			if (examples[slot] == null) {
				synchronized (examples) {
					if (examples[slot] == null) {
						examples[slot] = text;
					}
				}
			}
		}

		static String example(String[] examples, int slot) {
			return examples[slot] == null ? "no example" : "for example " + examples[slot];
		}

		// Tiles under today's overlay against the eager run: a differing cell either sits where a rule decides differently, or it
		// only inherits the change through the tile filters.
		void todayDiff(Snapshot eager, Snapshot today, Census census) {
			long cells = 0, differ = 0, atDecision = 0, inherited = 0, inheritedOwned = 0;
			long valueAtDecision = 0, heightAtDecision = 0, overTenth = 0, overOne = 0;
			double largestInherited = 0, largestAtDecision = 0;
			String decisionExample = null, inheritedExample = null, largestExample = null;
			int total = (1 << (this.tileSize + 4)) + 2 * this.border;
			for (int t = 0; t < this.tiles.length; t++) {
				Cells a = eager.world[t], b = today.world[t];
				int originX = (this.tiles[t][0] << 7) - this.border, originZ = (this.tiles[t][1] << 7) - this.border;
				for (int i = 0; i < a.hash.length; i++) {
					cells++;
					if (a.hash[i] == b.hash[i] && a.owner[i] == b.owner[i]) {
						continue;
					}
					differ++;
					int x = originX + i % total, z = originZ + i / total;
					if (census.decisionDiffers(x, z)) {
						atDecision++;
						if (decisionExample == null) {
							decisionExample = String.format(Locale.ROOT, "block %d,%d: local rules [%s] today [%s]", x, z, a.describe(i, this.units), b.describe(i, this.units));
						}
						valueAtDecision += a.hash[i] != b.hash[i] ? 1 : 0;
						double change = Math.abs(a.height[i] - b.height[i]) * this.units;
						heightAtDecision += change > 0.0 ? 1 : 0;
						overTenth += change > 0.1 ? 1 : 0;
						overOne += change > 1.0 ? 1 : 0;
						if (change > largestAtDecision) {
							largestAtDecision = change;
							largestExample = String.format(Locale.ROOT, "block %d,%d: local rules [%s] today [%s]", x, z, a.describe(i, this.units), b.describe(i, this.units));
						}
					} else {
						inherited++;
						inheritedOwned += (a.flags[i] & Cells.OWNED) != 0 ? 1 : 0;
						double change = Math.abs(a.height[i] - b.height[i]) * this.units;
						if (change >= largestInherited) {
							largestInherited = change;
							inheritedExample = String.format(Locale.ROOT, "block %d,%d: local rules [%s] today [%s]", x, z, a.describe(i, this.units), b.describe(i, this.units));
						}
					}
				}
			}
			long pointsDiffer = 0;
			for (int i = 0; i < eager.points.hash.length; i++) {
				pointsDiffer += eager.points.hash[i] != today.points.hash[i] || eager.points.owner[i] != today.points.owner[i] ? 1 : 0;
			}
			this.say("today's fixed-set overlay vs the local rules (eager), same islands, world tiles: %d cells, %d differ; %d at a block the rules decide differently (%s); %d only through the tile filters, %d of those on owned cells, largest height change %.3f blocks (%s)",
				cells, differ, atDecision, decisionExample == null ? "no example" : decisionExample, inherited, inheritedOwned, largestInherited,
				inheritedExample == null ? "no example" : inheritedExample);
			this.say("  of the %d cells at a block the rules decide differently: %d differ in a cell field (the others only in who owns them); height differs on %d, by more than 0.1 block on %d, by more than 1 block on %d, at most %.3f blocks (%s)",
				atDecision, valueAtDecision, heightAtDecision, overTenth, overOne, largestAtDecision, largestExample == null ? "no example" : largestExample);
			this.say("today's fixed-set overlay vs the local rules (eager), uncached points: %d of %d differ", pointsDiffer, eager.points.hash.length);
		}

		// Coarse land nodes of a landmass whose block its island does not own: land the lattice's flood did not reach.
		void coarseLandOwned(List<LazyFluvialOverlay.Landmass> computed) {
			for (LazyFluvialOverlay.Landmass landmass : computed) {
				CoarseMask mask = landmass.coarseLand();
				RealisticFluvialOverlay.Island island = landmass.island();
				int unowned = 0;
				String example = "";
				for (int i = 0; i < mask.size(); i++) {
					int x = CoarseMask.unpackX(mask.node(i)) * 256, z = CoarseMask.unpackZ(mask.node(i)) * 256;
					if (!island.reader().owned(x, z)) {
						unowned++;
						example = " (for example " + x + "," + z + ")";
					}
				}
				this.say("coarse land of landmass %s: %d nodes, %d not owned by its island%s", startText(landmass.start()), mask.size(), unowned, example);
			}
		}

		// ---- reach of owned nodes from coarse land ---------------------------------------------------------------------------

		void reach(List<LazyFluvialOverlay.Landmass> computed) {
			for (LazyFluvialOverlay.Landmass landmass : computed) {
				RealisticFluvialOverlay.Island island = landmass.island();
				RasterTileCache tiles = island.tiles();
				if (tiles == null) {
					continue;
				}
				StoredForm.Header header = island.reader().header();
				CoarseMask mask = landmass.coarseLand();
				long[] land = new long[8], ring = new long[8];
				double landMax = 0, ringMax = 0;
				String landAt = "", ringAt = "";
				long landNodes = 0, ringNodes = 0, beyond = 0;
				for (int tz = 0; tz < header.tilesZ; tz++) {
					for (int tx = 0; tx < header.tilesX; tx++) {
						StoredForm.Tile tile = tiles.tile(tx, tz);
						if (tile == null) {
							continue;
						}
						for (int b = 0; b < StoredForm.TILE; b++) {
							for (int a = 0; a < StoredForm.TILE; a++) {
								int flags = tile.flags[(b + StoredForm.APRON_LO) * StoredForm.EDGE + a + StoredForm.APRON_LO];
								if ((flags & StoredForm.OWNED) == 0) {
									continue;
								}
								int x = (int) (header.originX + (tx * StoredForm.TILE + a) * header.spacing), z = (int) (header.originZ + (tz * StoredForm.TILE + b) * header.spacing);
								long nearest = nearest(mask, x, z);
								double distance = Math.sqrt(nearest);
								beyond += distance > this.rules.ownClip() ? 1 : 0;
								if ((flags & StoredForm.OCEAN) != 0) {
									ringNodes++;
									ring[band(distance)]++;
									if (distance > ringMax) {
										ringMax = distance;
										ringAt = x + "," + z;
									}
								} else {
									landNodes++;
									land[band(distance)]++;
									if (distance > landMax) {
										landMax = distance;
										landAt = x + "," + z;
									}
								}
							}
						}
					}
				}
				this.say("reach of owned nodes from coarse land, landmass %s (spacing %.0f, ring %d nodes = %.0f blocks): land nodes %d, farthest %.0f at %s, bands %s; ring nodes %d, farthest %.0f at %s, bands %s; owned nodes beyond the clip of %d: %d",
					startText(landmass.start()), header.spacing, 8, 8 * header.spacing, landNodes, landMax, landAt, bandText(land), ringNodes, ringMax, ringAt, bandText(ring),
					this.rules.ownClip(), beyond);
			}
		}

		// ---- reach of RTF's own rivers into the sea ---------------------------------------------------------------------------

		void riverReach(List<LazyFluvialOverlay.Landmass> computed, Owners owners) throws Exception {
			int step = number(this.options, "riverStep", 16);
			GeneratorContext plain = GeneratorContext.makeUncached(this.preset, this.noises, (int) this.seed, 3, 0, 2, null);
			Heightmap heightmap = plain.generator.getHeightmap();
			ExecutorService pool = Executors.newFixedThreadPool(8, task -> {
				Thread thread = new Thread(task, "lazy-experiment-rivers");
				thread.setDaemon(true);
				return thread;
			});
			for (LazyFluvialOverlay.Landmass landmass : computed) {
				RealisticFluvialOverlay.Island island = landmass.island();
				StoredForm.Header header = island.reader().header();
				long[] keys = island.riverContinents();
				CoarseMask mask = landmass.coarseLand();
				int minX = (int) header.originX, minZ = (int) header.originZ;
				int columns = (int) ((header.width - 1) * header.spacing) / step + 1, rows = (int) ((header.height - 1) * header.spacing) / step + 1;
				long[] sea = new long[8], rivers = new long[8];
				double[] farthest = new double[1];
				String[] farthestAt = { "" };
				AtomicInteger nextRow = new AtomicInteger();
				List<Future<?>> futures = new ArrayList<>();
				for (int t = 0; t < 8; t++) {
					futures.add(pool.submit(() -> {
						Cell cell = new Cell();
						long[] mySea = new long[8], myRivers = new long[8];
						double myFarthest = 0;
						String myAt = "";
						for (int row = nextRow.getAndIncrement(); row < rows; row = nextRow.getAndIncrement()) {
							int z = minZ + row * step;
							for (int column = 0; column < columns; column++) {
								int x = minX + column * step;
								heightmap.applyTerrain(cell.reset(), x, z);
								if (cell.height * (double) this.units >= header.seaLevel) {
									continue;
								}
								long key = RealisticFluvialOverlay.continentKey(cell.continentX, cell.continentZ);
								boolean mine = false;
								for (long continent : keys) {
									mine |= continent == key;
								}
								if (!mine || owners.ownerStart(x, z) != LazyFluvialOverlay.NO_OWNER) {
									continue;
								}
								long nearest = nearest(mask, x, z);
								double distance = nearest == Long.MAX_VALUE ? 1e9 : Math.sqrt(nearest);
								int band = band(distance);
								mySea[band]++;
								heightmap.applyRivers(cell, x, z, heightmap.continent().getRivermap(cell));
								if (marked(cell)) {
									myRivers[band]++;
									if (distance > myFarthest) {
										myFarthest = distance;
										myAt = x + "," + z;
									}
								}
							}
						}
						synchronized (sea) {
							for (int k = 0; k < 8; k++) {
								sea[k] += mySea[k];
								rivers[k] += myRivers[k];
							}
							if (myFarthest > farthest[0]) {
								farthest[0] = myFarthest;
								farthestAt[0] = myAt;
							}
						}
						return null;
					}));
				}
				for (Future<?> future : futures) {
					future.get();
				}
				this.say("RTF's own rivers in the unowned sea of landmass %s (its lattice rectangle, its %d continents, every %d blocks): sea cells by distance to its coarse land %s; of them with an RTF river mark %s; farthest mark %.0f blocks at %s",
					startText(landmass.start()), keys.length, step, bandText(sea), bandText(rivers), farthest[0], farthestAt[0]);
			}
			pool.shutdownNow();
			plain.close();
		}

		// ---- does today's resolver give the same coarse land from another start? -----------------------------------------------

		void startDependence(List<LazyFluvialOverlay.Landmass> computed) {
			GeneratorContext plain = GeneratorContext.makeUncached(this.preset, this.noises, (int) this.seed, 3, 0, 2, null);
			TerrainSurfaceSampler sampler = TerrainSurfaceSampler.heightmap(plain.generator.getHeightmap());
			IslandDomainResolver resolver = new IslandDomainResolver(IslandDomainResolver.Config.production(this.preset.fluvialErosion().quality.nodeBudget()));
			IslandDomainFingerprint fingerprint = IslandDomainFingerprint.from(this.preset);
			int starts = number(this.options, "j1starts", 6);
			for (LazyFluvialOverlay.Landmass landmass : computed) {
				CoarseMask mask = landmass.coarseLand();
				int same = 0, different = 0, failed = 0;
				String example = "";
				Random random = new Random(landmass.start());
				for (int k = 0; k < starts && mask.size() > 1; k++) {
					long node = k == 0 ? mask.node(mask.size() - 1) : mask.node(random.nextInt(mask.size()));
					try {
						long[] other = resolver.resolve(IslandDomainResolver.Request.create(this.seed, fingerprint, CoarseMask.unpackX(node) * 256, CoarseMask.unpackZ(node) * 256,
							sampler)).coarseLandMask();
						CoarseMask found = CoarseMask.of(other);
						int missing = 0, extra = 0;
						for (int i = 0; i < mask.size(); i++) {
							missing += found.contains(CoarseMask.unpackX(mask.node(i)), CoarseMask.unpackZ(mask.node(i))) ? 0 : 1;
						}
						for (int i = 0; i < found.size(); i++) {
							extra += mask.contains(CoarseMask.unpackX(found.node(i)), CoarseMask.unpackZ(found.node(i))) ? 0 : 1;
						}
						if (missing == 0 && extra == 0) {
							same++;
						} else {
							different++;
							example = String.format(Locale.ROOT, " (from %s: %d nodes missing, %d extra)", startText(node), missing, extra);
						}
					} catch (RuntimeException refused) {
						failed++;
						example = " (from " + startText(node) + ": " + refused.getMessage() + ")";
					}
				}
				this.say("start dependence of today's resolver, landmass %s (%d coarse nodes): %d other starts gave the same coarse land, %d another, %d a refusal%s",
					startText(landmass.start()), mask.size(), same, different, failed, example);
			}
			plain.close();
		}
	}
}
