package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.util.List;
import org.junit.jupiter.api.Test;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyUpdateV1;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.StopReason;

class M2DispatchStatusTest {
	@Test
	void savedNeighborReasonsProjectDeferredAndBudgetRefusals() throws Exception {
		var domain = new IslandDomainFingerprint("c".repeat(64));
		var identity = new PreparationDispatchFile.Identity(ArtifactFingerprint.hashUtf8("m2-binding"), 42, domain,
			FluvialWorldPolicy.FOLLOWS_EXPLORATION, List.of("a".repeat(32)), 3 << 20);
		String deferredId = raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId.create(42, domain, 256, 0, 6).value();
		String refusedId = raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId.create(42, domain, 512, 0, 6).value();
		var island = new FluvialPreparationDispatch.DeferredIsland(deferredId, 256, 0,
			raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality.DRAFT);
		var refusal = new FluvialPreparationDispatch.BudgetRefusal(refusedId, 512, 0);
		var dispatch = new FluvialPreparationDispatch(3, 1, 0, StopReason.DEFERRED_TO_EXPLORATION, List.of(island), false, List.of(refusal));
		var decoded = PreparationDispatchFile.read(new ByteArrayInputStream(PreparationDispatchFile.encode(dispatch, identity)), identity).dispatch();
		assertEquals(dispatch, decoded);
		var rows = raccoonman.reterraforged.server.hydrology.WorldHydrology.preparationNeighbors(decoded, ignored -> false);
		assertEquals(List.of(HydrologySnapshot.NeighborReason.EXPLORATION, HydrologySnapshot.NeighborReason.NODE_BUDGET),
			rows.stream().map(HydrologySnapshot.PreparationNeighbor::reason).toList());
		assertEquals(List.of(rows.getLast()), raccoonman.reterraforged.server.hydrology.WorldHydrology.preparationNeighbors(decoded, deferredId::equals));
		var timed = new FluvialPreparationDispatch(2, 1, 1, StopReason.TIME_BUDGET_EXHAUSTED, List.of(island));
		var row = raccoonman.reterraforged.server.hydrology.WorldHydrology.preparationNeighbors(timed, ignored -> false).getFirst();
		assertEquals(HydrologySnapshot.NeighborState.REFUSED, row.state());
		assertEquals(HydrologySnapshot.NeighborReason.TIME_BUDGET, row.reason());
	}

	// A neighbour that failed certification is saved with the dispatch and listed with its own reason; a dispatch without one is still
	// written in the format older worlds have.
	@Test
	void savedUncertifiedNeighborsKeepTheirReasonAndOldFilesStayUnchanged() throws Exception {
		var domain = new IslandDomainFingerprint("c".repeat(64));
		var identity = new PreparationDispatchFile.Identity(ArtifactFingerprint.hashUtf8("m2-binding"), 42, domain,
			FluvialWorldPolicy.FOLLOWS_EXPLORATION, List.of("a".repeat(32)), 3 << 20);
		String budgetId = raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId.create(42, domain, 512, 0, 6).value();
		String uncertifiedId = raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId.create(42, domain, 768, 0, 6).value();
		var budget = new FluvialPreparationDispatch.BudgetRefusal(budgetId, 512, 0);
		var uncertified = new FluvialPreparationDispatch.BudgetRefusal(uncertifiedId, 768, 0, true);
		var plain = new FluvialPreparationDispatch(3, 1, 0, StopReason.COMPLETED, List.of(), true, List.of(budget));
		byte[] old = PreparationDispatchFile.encode(plain, identity);
		assertEquals(3, java.nio.ByteBuffer.wrap(old).getInt(4), "no uncertified neighbor, no new format");
		var mixed = new FluvialPreparationDispatch(4, 1, 0, StopReason.COMPLETED, List.of(), true, List.of(budget, uncertified));
		byte[] saved = PreparationDispatchFile.encode(mixed, identity);
		assertEquals(4, java.nio.ByteBuffer.wrap(saved).getInt(4));
		var decoded = PreparationDispatchFile.read(new ByteArrayInputStream(saved), identity).dispatch();
		assertEquals(mixed, decoded);
		assertEquals(plain, PreparationDispatchFile.read(new ByteArrayInputStream(old), identity).dispatch());
		var rows = raccoonman.reterraforged.server.hydrology.WorldHydrology.preparationNeighbors(decoded, ignored -> false);
		assertEquals(List.of(HydrologySnapshot.NeighborReason.NODE_BUDGET, HydrologySnapshot.NeighborReason.ADAPTIVE_SUPPORT_UNCERTIFIED),
			rows.stream().map(HydrologySnapshot.PreparationNeighbor::reason).toList());
		assertEquals(HydrologySnapshot.NeighborState.REFUSED, rows.getLast().state());
		assertEquals(uncertifiedId, rows.getLast().id());
	}

	@Test
	void persistedDispatchAndClientSnapshotRetainBothDiscoveryStates() throws Exception {
		var identity = new PreparationDispatchFile.Identity(ArtifactFingerprint.hashUtf8("m2-binding"), 42,
			new IslandDomainFingerprint("c".repeat(64)), FluvialWorldPolicy.PRECOMPUTED_SET_ONLY,
			List.of("a".repeat(32)), 3 << 20);
		for (boolean complete : new boolean[] {false, true}) {
			var dispatch = new FluvialPreparationDispatch(3, 1, 0, StopReason.COMPLETED, List.of(), complete);
			byte[] encoded = PreparationDispatchFile.encode(dispatch, identity);
			var decoded = PreparationDispatchFile.read(new ByteArrayInputStream(encoded), identity).dispatch();
			assertEquals(complete, decoded.neighborDiscoveryComplete());
			assertEquals(dispatch, decoded);
			var activity = new HydrologySnapshot.Activity(false, false, 0, 0, 0, 0, 0, 0, 1, 1, 0, 0);
			var snapshot = new HydrologySnapshot(activity, null, List.of(), null, true, List.of(), List.of(), decoded.neighborDiscoveryComplete());
			var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
			try {
				HydrologyUpdateV1.CODEC.encode(buffer, new HydrologyUpdateV1(new HydrologyUpdate(1, 1, 1, snapshot)));
				var received = (HydrologySnapshot) HydrologyUpdateV1.CODEC.decode(buffer).update().body();
				assertTrue(received.indexComplete());
				assertEquals(complete, received.neighborDiscoveryComplete());
			} finally {
				buffer.release();
			}
		}
	}
}