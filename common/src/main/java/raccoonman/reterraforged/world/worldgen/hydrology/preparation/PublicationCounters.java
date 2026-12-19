package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.LinkedHashMap;
import java.util.Map;

import com.google.gson.Gson;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;

/** Coordinator-owned counters. Tile workers return their own CPU time with the generated height page. */
final class PublicationCounters {
	private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
	private static final com.sun.management.OperatingSystemMXBean PROCESS =
		ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean p ? p : null;

	/** The owner adds each demand to the handoff baseline and concurrent part capacity. */
	interface GrantObserver {
		void mandatoryPublicationGrant(long peak, String stage);
	}

	static final class Phase {
		long consumedTiles;
		long requests, hits, sparseHits, finiteHits, misses, generated, pageAllocations, distinctTiles, uncertified, candidates;
		double wallSeconds, cpuSeconds, coordinatorCpuSeconds, generationCpuSeconds, generationWallSeconds;
	}

	private final Map<String, Phase> stages = new LinkedHashMap<>();
	private long startWall, startCpu, startCoordinator;
	Phase phase;
	BlockFacts.MaterialIo materialIo;
	private String stage;
	long acceptedGrantPeak, refusedGrantPeak, mandatoryGrantPeak;
	String acceptedGrantStage, refusedGrantStage, mandatoryGrantStage;
	int workers, distinctTiles;
	long reservedBytes, storedColumns, replayBytes, dryBufferBytes, dryPagePeakBytes, dryIndexBytes;
	long firstRendererBytes, firstRendererGrant, permanentPageBytes, mandatoryPeak, refusedGrant;
	long surveyLimit, replayLimit, replayPeakBytes, profileBatches, lookupLoads;
	boolean incompleteDistinctCount, batchedProfiles, replayDenied, replayWalk;

	static long cpu() { return THREADS.isCurrentThreadCpuTimeSupported() ? THREADS.getCurrentThreadCpuTime() : 0; }
	String name() { return this.stage; }
	private static long process() { return PROCESS == null ? 0 : PROCESS.getProcessCpuTime(); }

	void stage(String name) {
		long wall = System.nanoTime(), cpu = process(), coordinator = cpu();
		if (this.phase != null) {
			this.phase.wallSeconds += (wall - this.startWall) / 1e9;
			this.phase.cpuSeconds += (cpu - this.startCpu) / 1e9;
			this.phase.coordinatorCpuSeconds += (coordinator - this.startCoordinator) / 1e9;
		}
		this.stage = name;
		this.phase = name == null ? null : this.stages.computeIfAbsent(name, ignored -> new Phase());
		this.startWall = wall;
		this.startCpu = cpu;
		this.startCoordinator = coordinator;
	}

	void mandatoryGrant(long grant, boolean accepted, PublicationMemory memory) {
		// reservedBytes still includes all earlier grants, including optional lanes.
		long total = this.reservedBytes + grant;
		if (accepted && total > this.acceptedGrantPeak) {
			this.acceptedGrantPeak = total;
			this.acceptedGrantStage = this.stage;
		} else if (!accepted && total > this.refusedGrantPeak) {
			this.refusedGrantPeak = total;
			this.refusedGrantStage = this.stage;
		}
		if (total > this.mandatoryGrantPeak) {
			this.mandatoryGrantPeak = total;
			this.mandatoryGrantStage = this.stage;
		}
		// A smaller or repeated grant can still set the island peak when other parts grow.
		if (memory instanceof GrantObserver observer) observer.mandatoryPublicationGrant(total, this.stage);
	}

	String json() {
		long requests = 0, hits = 0, generated = 0, misses = 0, pageAllocations = 0;
		double wall = 0, cpu = 0, coordinator = 0, tileCpu = 0, tileWall = 0;
		for (var entry : this.stages.values()) {
			requests += entry.requests;
			hits += entry.hits;
			misses += entry.misses;
			generated += entry.generated;
			pageAllocations += entry.pageAllocations;
			wall += entry.wallSeconds;
			cpu += entry.cpuSeconds;
			coordinator += entry.coordinatorCpuSeconds;
			tileCpu += entry.generationCpuSeconds;
			tileWall += entry.generationWallSeconds;
		}
		if (this.phase != null) {
			wall += (System.nanoTime() - this.startWall) / 1e9;
			cpu += (process() - this.startCpu) / 1e9;
			coordinator += (cpu() - this.startCoordinator) / 1e9;
		}
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("wallSeconds", wall);
		data.put("cpuSeconds", cpu);
		data.put("coordinatorCpuSeconds", coordinator);
		data.put("generationCpuSeconds", tileCpu);
		data.put("generationWallSeconds", tileWall);
		data.put("workers", this.workers);
		if (this.materialIo != null) data.put("materialIo", this.materialIo);
		data.put("requests", requests);
		data.put("hits", hits);
		data.put("misses", misses);
		data.put("generated", generated);
		data.put("pageAllocations", pageAllocations);
		data.put("distinctTiles", this.distinctTiles);
		data.put("incompleteDistinctCount", this.incompleteDistinctCount);
		data.put("reservedBytes", this.reservedBytes);
		data.put("surveyLimit", this.surveyLimit);
		data.put("batchedProfiles", this.batchedProfiles);
		data.put("profileBatches", this.profileBatches);
		data.put("lookupLoads", this.lookupLoads);
		data.put("firstRendererBytes", this.firstRendererBytes);
		data.put("firstRendererGrant", this.firstRendererGrant);
		data.put("permanentPageBytes", this.permanentPageBytes);
		data.put("mandatoryPeak", this.mandatoryPeak);
		data.put("mandatoryGrantPeak", this.mandatoryGrantPeak);
		data.put("mandatoryGrantStage", this.mandatoryGrantStage);
		data.put("acceptedGrantPeak", this.acceptedGrantPeak);
		data.put("acceptedGrantStage", this.acceptedGrantStage);
		data.put("refusedGrantPeak", this.refusedGrantPeak);
		data.put("refusedGrantStage", this.refusedGrantStage);
		data.put("refusedGrant", this.refusedGrant);
		data.put("storedColumns", this.storedColumns);
		data.put("replayBytes", this.replayBytes);
		data.put("replayLimit", this.replayLimit);
		data.put("replayPeakBytes", this.replayPeakBytes);
		data.put("replayDenied", this.replayDenied);
		data.put("replayWalk", this.replayWalk);
		data.put("dryBufferBytes", this.dryBufferBytes);
		data.put("dryPagePeakBytes", this.dryPagePeakBytes);
		data.put("dryIndexBytes", this.dryIndexBytes);
		data.put("stages", this.stages);
		return new Gson().toJson(data);
	}
}
