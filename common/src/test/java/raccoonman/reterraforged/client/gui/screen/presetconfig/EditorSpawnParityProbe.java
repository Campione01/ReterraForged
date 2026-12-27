package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationService;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;

/** Offline owner-preset regression; the optional existing store is opened read-only. */
public final class EditorSpawnParityProbe {
	private static final long SEED = 42;
	private static final BlockPos REPORTED = new BlockPos(24668, 0, 18354);
	private static final int POINTS = 240;

	private EditorSpawnParityProbe() {
	}

	public static void main(String[] args) throws Exception {
		if (args.length != 2 && args.length != 4) throw new IllegalArgumentException(
			"Usage: EditorSpawnParityProbe <owner-preset.json> <fresh-scratch-store> [<existing-store-root> <manifest-fingerprint>]");
		Path scratch = Path.of(args[1]).toAbsolutePath().normalize();
		if (scratch.getParent() == null || Files.exists(scratch, LinkOption.NOFOLLOW_LINKS)
			|| Files.getFileStore(scratch.getParent().toRealPath()).getUsableSpace() < (3L << 30)) {
			throw new IOException("Use a new task-owned store with at least 3 GiB free: " + scratch);
		}
		TestContexts.bootstrapMinecraft();
		Preset preset;
		try (var json = Files.newBufferedReader(Path.of(args[0]))) {
			preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(json)).getOrThrow();
		}
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.BALANCED;
		preset.fluvialErosion().maximumComputedIslands = 1;
		var service = new FluvialPreparationService(scratch, Math.clamp(Runtime.getRuntime().availableProcessors() - 2, 1, 16));
		var noises = TestContexts.noise(preset);
		var identity = FluvialRepository.Identity.of(preset, SEED);
		FluvialPreparationResult prepared;
		FluvialRepository.Opened opened;
		if (args.length == 4) {
			var key = new ArtifactKey(ArtifactKind.MANIFEST, WorldFluvialManifest.V3.SEMANTIC_VERSION, ArtifactFingerprint.parse(args[3]));
			opened = FluvialRepository.open(Path.of(args[2]), key, identity, 96);
			prepared = new FluvialPreparationResult(scratch.resolve("unused"), opened.manifest(), List.of(), 0);
		} else {
			prepared = service.prepare(new FluvialPreparationRequest(preset, noises, SEED), () -> false, progress -> {});
			opened = FluvialRepository.open(prepared.storeRoot(), prepared.manifestKey(), identity, 96);
		}
		var coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L);
		try (opened; var editor = new RealisticPreparation(scratch)) {
			var result = editor.new ServiceResult(service, prepared, opened, preset.copy(), noises);
			coordinator.updateDraft(true, RealisticPreparation.draft(preset, SEED));
			require(coordinator.start((draft, progress) -> new FluvialComputation.Job() {
				@Override public CompletableFuture<FluvialResult> completion() { return CompletableFuture.completedFuture(result); }
				@Override public void cancel() { }
			}), "could not hold the result");
			coordinator.frameShown(false, result.identity().contentHash());
			coordinator.frameShown(true, result.identity().contentHash());
			require(coordinator.state() == FluvialPreviewState.READY, "fixture did not establish READY");
			Preset selected = preset.copy();
			select(selected, REPORTED);
			var reported = RealisticPreparation.draft(selected, SEED);
			boolean held = result.acceptsSpawn(reported);
			coordinator.updateDraft(true, reported);
			System.out.printf("EDITOR_SPAWN_REPORTED x=%d z=%d stored_land=%s held=%s state=%s done=%s%n", REPORTED.getX(), REPORTED.getZ(),
				result.ownsAnchor(REPORTED.getX(), REPORTED.getZ()), held, coordinator.state(), coordinator.readyResult(reported) != null);
			require(!held && coordinator.state() == FluvialPreviewState.STALE && coordinator.readyResult(reported) == null,
				"held result or Done accepted the reported water point");
			try {
				service.prepare(new FluvialPreparationRequest(selected, TestContexts.noise(selected), SEED), () -> false, progress -> {});
				throw new AssertionError("Start accepted the reported water point");
			} catch (IOException failure) {
				var refusal = FluvialPreparationRefusedException.find(failure);
				if (refusal == null || refusal.kind() != FluvialPreparationRefusedException.Kind.SPAWN_NOT_ON_LAND) throw failure;
				System.out.println("EDITOR_SPAWN_REPORTED start=" + refusal.kind());
			}
			comparePoints(preset, selected, result, opened.overlay().islands().getFirst().reader());
			System.out.println("EDITOR_SPAWN_FIXTURE manifest=" + prepared.manifestKey().fingerprint()
				+ " stored_form=" + prepared.manifest().island(0).storedFormHash());
		} finally {
			coordinator.close();
		}
	}

	private static void comparePoints(Preset preset, Preset selected, RealisticPreparation.ServiceResult result, FluvialReader reader) {
		var points = nearWetPoints(reader);
		var fixed = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), (int) SEED, 3, 0, 2, null);
		var fresh = GeneratorContext.makeUncached(selected, TestContexts.noise(selected), (int) SEED, 3, 0, 2, null);
		try {
			var editorSampler = TerrainSurfaceSampler.heightmap(fixed.generator.getHeightmap());
			var serviceSampler = TerrainSurfaceSampler.heightmap(fresh.generator.getHeightmap());
			var draft = RealisticPreparation.draft(selected, SEED);
			var sample = new TerrainSurfaceSampler.Sample();
			int land = 0, waterOrSea = 0, inside = 0, disagreements = 0;
			for (BlockPos point : points) {
				int x = point.getX(), z = point.getZ();
				select(selected, point);
				serviceSampler.sample(x, z, sample);
				boolean expected = sample.land();
				if (expected) land++; else waterOrSea++;
				boolean storedLand = result.ownsAnchor(x, z);
				if (storedLand) inside++;
				boolean editorLand = RealisticPreparation.selectedSpawnLand(editorSampler, x, z);
				var chosen = new FluvialDraft(draft.seed(), draft.inputFingerprint(), draft.settingsFingerprint(), x, z,
					SpawnType.USER_SELECTED, draft.islands(), draft.policy(), draft.fastMode(), draft.rillsEnabled(),
					draft.timeBudgetSeconds(), draft.filterFingerprint());
				boolean accepted = result.acceptsSpawn(chosen);
				if (editorLand != expected || accepted != (expected && storedLand)) {
					if (disagreements++ < 10) System.out.printf("EDITOR_SPAWN_DIFF x=%d z=%d start_land=%s editor_land=%s held=%s stored=%s%n",
						x, z, expected, editorLand, accepted, storedLand);
				}
			}
			System.out.printf("EDITOR_SPAWN_PARITY points=%d start_land=%d start_non_land=%d stored_land=%d disagreements=%d%n",
				points.size(), land, waterOrSea, inside, disagreements);
			require(points.size() >= 200 && land > 0 && inside > 0 && disagreements == 0, "owner spawn parity failed");
		} finally {
			fresh.close();
			fixed.close();
		}
	}

	private static LinkedHashSet<BlockPos> nearWetPoints(FluvialReader reader) {
		var points = new LinkedHashSet<BlockPos>();
		var vectors = reader.vectors();
		var sample = new BlockSample();
		int stride = Math.max(1, vectors.x.length / 120);
		for (int vertex = 0; vertex < vectors.x.length && points.size() < POINTS; vertex += stride) {
			int x = Math.round(vectors.x[vertex]), z = Math.round(vectors.z[vertex]);
			reader.sample(x, z, reader.header().seaLevel, sample);
			if (sample.landform != BlockSample.CHANNEL && sample.landform != BlockSample.LAKE) continue;
			for (int offset : new int[] { 0, 4, 12, 25, 40 }) {
				for (int direction : new int[] { -1, 1 }) {
					points.add(new BlockPos(x + direction * offset, 0, z));
					points.add(new BlockPos(x, 0, z + direction * offset));
				}
			}
		}
		return points;
	}

	private static void select(Preset preset, BlockPos point) {
		var properties = preset.world().properties;
		properties.spawnType = SpawnType.USER_SELECTED;
		properties.spawnX = point.getX();
		properties.spawnZ = point.getZ();
	}

	private static void require(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
