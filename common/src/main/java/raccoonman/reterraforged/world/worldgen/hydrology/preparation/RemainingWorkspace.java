package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.IslandPeak.Phase;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PhaseReservation.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PhaseReservation.Part;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkKey;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RillPlanArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipStore;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationColumns;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4LakePlacement;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** Phase totals for one producer's own immutable artifacts. No codec bound for a
 * different or untrusted file is derived from these native counts. */
record RemainingWorkspace(long retained, long serialize, long verify, long publish) {
	private static final ArtifactLimits LIMITS = ArtifactLimits.PREVIEW;

	/** Only for a dressed resident table with a known union. Before that point
	 * the full writer envelope stays in the forecast. The old pages transfer
	 * to the product; neither finish nor settled releases their capacity. */
	record PageMerge(long material, long added) {
		long retained() { return Math.addExact(material, added); }
		long duringMerge(long otherLive) { return Math.addExact(retained(), otherLive); }
	}

	static PageMerge pageMerge(long material, int materialRows, int unionRows) {
		if (material <= 0) throw new IllegalArgumentException("Missing resident material");
		return new PageMerge(material, PublicationColumns.pageMergeBytes(materialRows, unionRows));
	}

	/** Earlier members and readers remain charged across the write, verification
	 * and manifest. This product already owns the material pages after settled(). */
	List<PhaseReservation> publication(WorkKey owner, long headroom, long metadata, long resident, List<Part> previous) {
		var common = new ArrayList<>(previous);
		common.add(PhaseReservation.capacity(owner, Kind.INPUT, "member", 0, metadata));
		var publishWindow = output(owner, Phase.PUBLISH, headroom, common, publish);
		common.add(PhaseReservation.capacity(owner, Kind.PRODUCT, "frozen", 0, retained));
		common.add(PhaseReservation.capacity(owner, Kind.INPUT, "resident", 0, resident));
		return List.of(output(owner, Phase.SERIALIZE, headroom, common, serialize),
			output(owner, Phase.VERIFY, headroom, common, verify), publishWindow);
	}

	private static PhaseReservation output(WorkKey owner, Phase phase, long headroom, List<Part> held, long extra) {
		var parts = new ArrayList<>(held);
		parts.add(PhaseReservation.capacity(owner, Kind.OUTPUT, "publication", 0, extra));
		return new PhaseReservation(owner, phase, headroom, parts, 0, 0, 0);
	}

	static long frozen(StoredForm form, boolean graphLive) {
		return Math.addExact(immutableColumns(form, graphLive), captureBytes(form));
	}

	static long immutableColumns(StoredForm form, boolean graphLive) {
		long raster = RasterContainer.actualRasterColumnsBytes(form);
		long vector = ChannelVectors.actualVectorBytes(form.vectors);
		long facts = AdaptiveFacts.actualRetainedBytes(form.adaptiveFacts(), graphLive);
		return Math.addExact(Math.addExact(raster, vector), facts);
	}

	static long captureBytes(StoredForm form) {
		return form.captures == null ? 0 : 16 * StoredFormFiles.arrayBytes(4L * form.captures.size());
	}

	static long readWorkspace(StoredForm form) {
		return Math.addExact(FluvialReader.publicationReaderBytes(form), FluvialReader.publicationPointBytes(form));
	}

	static long rillUpper(PreparationLattice grid) {
		return RillPlanner.aprioriPlanningBytes(grid.nodes(), grid.spacing(), false);
	}

	/** Ownership and diagnostics live until the canonical source hands the product to the store. */
	static long preparationBytes(LandmassPreparation.Computed computed) {
		long bitmap = StoredFormFiles.arrayBytes(8L * Math.ceilDiv(computed.lattice().nodes(), Long.SIZE))
			+ StoredFormFiles.arrayBytes(8L * Math.ceilDiv(computed.stored().tiles.length, Long.SIZE));
		long observations = computed.coreResult().statistics != null && computed.coreResult().statistics.get("q4Admissions") instanceof List<?> receipts
			? Q4LakePlacement.actualCertificatesBytes(receipts) : 0;
		return Math.addExact(bitmap, observations);
	}

	static long productBytes(LandmassPreparation.Computed computed) {
		var rills = computed.rills();
		long plan = rills == null ? 0 : RillPlan.actualResultBytes(rills.columns().size());
		return Math.addExact(frozen(computed.stored(), false), plan);
	}

	static RemainingWorkspace of(LandmassPreparation.Computed computed, int workers) {
		var form = computed.stored();
		var rills = computed.rills();
		long held = Math.addExact(productBytes(computed), preparationBytes(computed));
		long read = StoredFormFiles.actualVerificationBytes(form, LIMITS);
		long write = Math.max(RasterContainer.actualWriteBytes(form, workers, LIMITS), read);
		long rillCodec = rills == null ? 0 : RillPlanArtifact.actualCodecBytes(rills.columns().size(), rills.hasSpecialRoles());
		long geometry = 0;
		for (var owner : computed.geometryArtifacts()) geometry = Math.max(geometry,
			GeodesicOwnershipStore.actualGeometryWorkspaceBytes(owner));
		long stream = StoredFormFiles.aprioriEnvelopeBytes(LIMITS);
		long serialize = Math.max(geometry, Math.max(write, Math.addExact(stream, rillCodec)));
		long verify = Math.max(geometry, read);
		int max = WorldFluvialManifest.V3.MAXIMUM_ISLANDS;
		return new RemainingWorkspace(held, serialize, verify, ReadyLeases.publishBytes(max, max));
	}
}
