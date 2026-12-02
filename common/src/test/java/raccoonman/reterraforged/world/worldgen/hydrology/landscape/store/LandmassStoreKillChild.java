package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The writer the kill tests kill: a JVM of its own that opens a world store and commits a fixed sequence of landmasses, skipping
 * those already committed (as a restarted game would). With a target step and landmass it stops inside that commit at that step,
 * says so on its output and waits to be killed. It reads solved landmasses from a folder, so it needs no solver and little heap.
 * <p>
 * Arguments: store root, folder of solved landmasses, number of landmasses, {@code adopt} or {@code commit} (what to do with files
 * an earlier writer left without an entry), and optionally the step and the index of the landmass to stop in.
 */
public final class LandmassStoreKillChild {
	private LandmassStoreKillChild() {
	}

	/** Landmass {@code index} of the sequence: one of the solved terrains under the index's own id. */
	static List<PreparedLandmass> sequence(Map<Integer, PreparedLandmass> solved, int count) {
		List<PreparedLandmass> terrains = List.copyOf(solved.values());
		List<PreparedLandmass> landmasses = new ArrayList<>();
		for (int index = 0; index < count; index++) {
			landmasses.add(StoreLandmasses.at(terrains.get(index % terrains.size()), index));
		}
		return landmasses;
	}

	public static void main(String[] args) throws Exception {
		Path root = Path.of(args[0]);
		List<PreparedLandmass> landmasses = sequence(StoreLandmasses.load(Path.of(args[1])), Integer.parseInt(args[2]));
		boolean adopt = args[3].equals("adopt"), repair = args[3].equals("repair");
		LandmassStore store = LandmassStore.open(root, StoreLandmasses.identity(), message -> System.out.println("WARN " + message));
		if (args.length > 4) {
			String target = StoreLandmasses.domainId(Integer.parseInt(args[5]));
			if (args[4].startsWith("REPAIR_")) {
				LandmassStore.RepairStep step = LandmassStore.RepairStep.valueOf(args[4].substring("REPAIR_".length()));
				store.repairProbe((reached, id) -> {
					if (reached == step && id.equals(target)) waitToBeKilled("REPAIR_" + reached, id);
				});
			} else {
				LandmassStore.Step step = LandmassStore.Step.valueOf(args[4]);
				store.probe((reached, id) -> {
					if (reached == step && id.equals(target)) waitToBeKilled(reached.name(), id);
				});
			}
		}
		System.out.println("READY");
		System.out.flush();
		for (PreparedLandmass landmass : landmasses) {
			String id = landmass.details().domainId();
			LandmassStore.Lookup found = store.lookup(id);
			if (repair && found.state() == LandmassStore.State.DAMAGED) {
				found = store.prepareRecompute(id, found.failure());
				System.out.println("RESET " + id);
			}
			switch (found.state()) {
				case COMMITTED -> {
				}
				case ORPHANED -> {
					boolean adopted = false;
					if (adopt) {
						try {
							store.adopt(landmass.details());
							adopted = true;
							System.out.println("ADOPTED " + id);
						} catch (StoredLandmassException incomplete) {
							// A raster whose vectors were never written cannot be adopted; the same computation completes it.
							if (incomplete.reason() != StoredLandmassException.Reason.CORRUPT) {
								throw incomplete;
							}
						}
					}
					if (!adopted) {
						LandmassStore.Committed committed = store.commit(landmass);
						System.out.println("COMMITTED " + id + (committed.rasterWritten() ? " raster-written" : " raster-found"));
					}
				}
				case ABSENT -> {
					store.commit(landmass);
					System.out.println("COMMITTED " + id + " raster-written");
				}
				case DAMAGED -> throw found.failure();
			}
			System.out.flush();
		}
		System.out.println("DONE");
		System.out.flush();
	}

	private static void waitToBeKilled(String step, String id) {
		System.out.println("AT " + step + " " + id);
		System.out.flush();
		try {
			Thread.sleep(120_000);
		} catch (InterruptedException interrupted) {
		}
		Runtime.getRuntime().halt(3);
	}
}
