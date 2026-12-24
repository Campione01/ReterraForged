package raccoonman.reterraforged.world.worldgen.structure.locate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.datafixers.util.Pair;

import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.network.chat.Component;
import net.minecraft.server.commands.LocateCommand;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.test.othermod.OtherMod;
import raccoonman.reterraforged.test.othermod.OtherMod.Search;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.LocateSearches;

/** The program of {@link StructureLocateCommandTest}. Its thread is the server thread, and the commands are typed on the server's console. */
public final class StructureLocateCommandProbe {
	/** Near all three villages: the search of the game itself needs new terrain at every place it looks at. */
	private static final BlockPos ORIGIN = new BlockPos(60000, 64, 61500);
	/** Of the command, in steps of a placement's spacing. */
	private static final int RADIUS = 100;
	private static final String TEXTS = "reterraforged.command.locate.";

	private final StructureLocateWorld world;
	private final Console server = StructureLocateWorld.allocate(Console.class);
	private final CommandDispatcher<CommandSourceStack> commands = new CommandDispatcher<>();

	private StructureLocateCommandProbe(StructureLocateWorld world) throws Exception {
		this.world = world;
		this.server.thread = Thread.currentThread();
		this.server.lines = new ArrayList<>();
		world.server = this.server;
		world.bindRandomState();
		LocateCommand.register(this.commands, CommandBuildContext.simple(world.registries, FeatureFlags.DEFAULT_FLAGS));
	}

	public static void main(String[] args) throws Exception {
		// The search for treasure maps needs more of a level than there is here.
		System.setProperty("reterraforged.asyncLocate", "false");
		try (var world = new StructureLocateWorld(Path.of("world"))) {
			new StructureLocateCommandProbe(world).run();
		}
	}

	private void run() throws Exception {
		var wanted = this.world.structure(BuiltinStructures.VILLAGE_PLAINS);
		var savanna = this.world.structure(BuiltinStructures.VILLAGE_SAVANNA);
		var farther = this.world.structure(BuiltinStructures.VILLAGE_DESERT);
		var set = new StructureSet(Stream.of(wanted, savanna, farther).map(StructureSet::entry).toList(),
			new RandomSpreadStructurePlacement(6, 2, RandomSpreadType.LINEAR, 101));
		var atOnce = this.console().withCallback((success, result) -> { });
		for (boolean decided : new boolean[] {false, true}) {
			this.world.use(set);
			this.world.hydrology.decided = decided;
			// As the constructor of a level does.
			this.world.level.getChunkSource().getGeneratorState().ensureStructuresGenerated();
			var plainsPlace = this.findAsTheGame(wanted);
			var savannaPlace = this.findAsTheGame(savanna);
			assertNotEquals(plainsPlace, savannaPlace);
			this.assertTells(plainsPlace, this.locate(wanted));

			OtherMod.SWAPPED.put(wanted, savanna);
			this.assertTells(savannaPlace, this.locate(wanted));
			if (!decided) this.assertIncomplete(wanted, atOnce);
			OtherMod.SWAPPED.clear();

			var first = new Search(savanna, ORIGIN, RADIUS);
			OtherMod.SEARCHED.put(wanted, List.of(first, new Search(farther, ORIGIN, RADIUS)));
			this.assertTells(this.findAsTheGame(savanna, farther), this.locate(wanted));
			// Small enough to end by itself. One that runs into its time limit uses up the command's time too, which the command notices anyway.
			OtherMod.SEARCHED.put(wanted, List.of(new Search(savanna, ORIGIN, 1)));
			if (!decided) this.assertIncomplete(wanted, atOnce);
			// What the second search ends must not begin again with the third.
			OtherMod.SEARCHED.put(wanted, List.of(first, new Search(farther, ORIGIN.east(), RADIUS), first));
			this.world.searchedByTheGame.set(0);
			this.assertIncomplete(wanted, this.console());
			assertEquals(0, this.world.searchedByTheGame.get(), "nothing is searched on the server thread");
			OtherMod.SEARCHED.clear();
		}
		LocateSearches.of(this.server).close();
		assertEquals(Set.of(), this.world.tickets);
	}

	private static String command(Holder<Structure> structure) {
		return "locate structure " + structure.getRegisteredName();
	}

	private CommandSourceStack console() {
		return new CommandSourceStack(this.server, Vec3.atLowerCornerOf(ORIGIN), Vec2.ZERO, this.world.level, 4, "Server", Component.literal("Server"),
			this.server, null);
	}

	/** Types the command and lets the server tick until it has told the answer. */
	private List<String> locate(Holder<Structure> structure) throws Exception {
		this.server.lines.clear();
		this.world.searchedByTheGame.set(0);
		this.commands.execute(command(structure), this.console());
		if (this.server.lines.equals(List.of(TEXTS + "searching"))) {
			this.server.lines.clear();
			TestDeadlines.await(() -> {
				LocateSearches.of(this.server).tick();
				return !this.server.lines.isEmpty();
			}, 60, TimeUnit.SECONDS, "the answer arrives in a later tick");
		}
		assertEquals(0, this.world.searchedByTheGame.get(), "nothing is searched on the server thread");
		return List.copyOf(this.server.lines);
	}

	private void assertIncomplete(Holder<Structure> structure, CommandSourceStack source) {
		var failure = assertThrows(CommandSyntaxException.class, () -> this.commands.execute(command(structure), source));
		assertEquals(TEXTS + "incomplete", failure.getRawMessage().getString());
	}

	private void assertTells(Pair<BlockPos, Holder<Structure>> place, List<String> lines) {
		BlockPos at = place.getFirst();
		assertTrue(lines.getFirst().contains("[" + at.getX() + ", ~, " + at.getZ() + "]"), () -> place + " is not in " + lines);
		assertEquals(this.world.hydrology.decided ? List.of() : List.of(TEXTS + "structure.unsettled"), lines.subList(1, lines.size()));
	}

	/** The search of the game itself. On another thread than the server's it has no time limit. */
	@SafeVarargs
	private Pair<BlockPos, Holder<Structure>> findAsTheGame(Holder<Structure>... wanted) throws Exception {
		return TestDeadlines.get(CompletableFuture.supplyAsync(() -> {
			try (var search = HydrologySearch.openStructureLocate(this.world.level, this.world.hydrology, () -> false);
					var land = this.world.hydrology.decided ? null : HydrologySearch.readLand()) {
				return this.world.generator.findNearestMapStructure(this.world.level, HolderSet.direct(wanted), ORIGIN, RADIUS, false);
			}
		}), 60, TimeUnit.SECONDS);
	}

	/** As much of a server as its console and its searches need. */
	private static final class Console extends DedicatedServer {
		Thread thread;
		List<String> lines;

		private Console() { super(null, null, null, null, null, null, null, null); }
		@Override public Thread getRunningThread() { return this.thread; }
		@Override public void sendSystemMessage(Component message) { this.lines.add(message.getString()); }
	}
}
