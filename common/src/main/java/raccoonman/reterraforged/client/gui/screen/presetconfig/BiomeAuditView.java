package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Phase;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Row;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Snapshot;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Status;

/**
 * What the page of the biome check lists: the biomes by their mods, those with problems first, and which of them the player wants to see. It
 * outlives the page, so that coming back from a place on the map finds the list as it was. Client thread.
 */
final class BiomeAuditView {
	/** With this many mods or fewer all of them are open at first. */
	private static final int FEW_MODS = 3;

	enum Filter {
		ALL(RTFTranslationKeys.GUI_AUDIT_FILTER_ALL),
		ISSUES(RTFTranslationKeys.GUI_AUDIT_FILTER_ISSUES),
		OVERWORLD(RTFTranslationKeys.GUI_AUDIT_FILTER_OVERWORLD),
		SUBSURFACE(RTFTranslationKeys.GUI_AUDIT_FILTER_SUBSURFACE),
		MODDED(RTFTranslationKeys.GUI_AUDIT_FILTER_MODDED),
		OTHER_DIMENSION(RTFTranslationKeys.GUI_AUDIT_FILTER_OTHER_DIMENSION);

		private final String key;

		Filter(String key) {
			this.key = key;
		}

		Component label() {
			return Component.translatable(this.key);
		}
	}

	/** A mod with its biomes, as places in the rows of the check. */
	static final class Mod {
		private final String id;
		private final String name;
		private Integer[] biomes;
		private int found, issues;

		private Mod(String id, String name) {
			this.id = id;
			this.name = name;
		}

		String name() {
			return this.name;
		}

		int found() {
			return this.found;
		}

		int issues() {
			return this.issues;
		}

		int size() {
			return this.biomes.length;
		}
	}

	/** One line of the list: a mod, or one of its biomes. */
	record Line(Mod mod, int biome) {
		static final int HEADING = -1;

		boolean heading() {
			return this.biome == HEADING;
		}
	}

	/** How many biomes there are, are found, never appear, and have not been found. */
	record Counts(int all, int found, int never, int missing) {
	}

	private final Function<ResourceKey<Biome>, String> names;
	private final Map<ResourceKey<Biome>, String> known = new HashMap<>();
	private List<Row> rows = List.of();
	private boolean over;
	private List<Mod> mods = new ArrayList<>();
	private Counts counts = new Counts(0, 0, 0, 0);
	/** By the mods the player has clicked, whether they are open. */
	private final Map<String, Boolean> opened = new HashMap<>();
	/** The mods the player has closed among those a search has opened. */
	private final Set<String> closed = new HashSet<>();
	/** As it was typed, and as it is compared. */
	private String typed = "", search = "";
	private Filter filter = Filter.ALL;
	/** How far the list is scrolled down. */
	double scroll;

	/** @param names gives the name of a biome in the language of the game */
	BiomeAuditView(Function<ResourceKey<Biome>, String> names) {
		this.names = names;
	}

	/**
	 * Takes the results as they are now; returns whether they are others than before. The order changes only with another check and at the end
	 * of one, so no row moves while the search goes on.
	 */
	boolean update(Snapshot snapshot) {
		if (snapshot.rows() == this.rows && over(snapshot.phase()) == this.over) return false;
		boolean other = snapshot.rows().size() != this.rows.size() || !this.rows.isEmpty() && snapshot.rows().getFirst().entry() != this.rows.getFirst().entry();
		boolean ended = this.over != over(snapshot.phase());
		this.rows = snapshot.rows();
		this.over = over(snapshot.phase());
		if (other) this.group();
		this.count();
		if (other || ended) this.sort();
		return true;
	}

	private static boolean over(Phase phase) {
		return phase == Phase.STOPPED || phase == Phase.FINISHED || phase == Phase.FAILED;
	}

	private void group() {
		Map<String, Mod> mods = new LinkedHashMap<>();
		Map<Mod, List<Integer>> biomes = new HashMap<>();
		for (int i = 0; i < this.rows.size(); i++) {
			var entry = this.rows.get(i).entry();
			Mod mod = mods.computeIfAbsent(entry.provider(), id -> new Mod(id, entry.modName()));
			biomes.computeIfAbsent(mod, ignored -> new ArrayList<>()).add(i);
		}
		biomes.forEach((mod, places) -> mod.biomes = places.toArray(Integer[]::new));
		this.mods = new ArrayList<>(mods.values());
	}

	private void count() {
		int found = 0, never = 0, missing = 0;
		for (Mod mod : this.mods) {
			mod.found = mod.issues = 0;
			for (int place : mod.biomes) {
				Status status = this.rows.get(place).status();
				if (status == Status.FOUND) mod.found++;
				if (status == Status.EXCLUDED) never++;
				if (status == Status.UNSEEN || status == Status.TIMED_OUT) missing++;
				if (this.issue(status)) mod.issues++;
			}
			found += mod.found;
		}
		this.counts = new Counts(this.rows.size(), found, never, missing);
	}

	private void sort() {
		Comparator<Integer> biomes = Comparator.comparing((Integer place) -> !this.issue(this.rows.get(place).status())).thenComparing(this::name, String.CASE_INSENSITIVE_ORDER);
		for (Mod mod : this.mods) Arrays.sort(mod.biomes, biomes);
		this.mods.sort(Comparator.comparingInt(Mod::issues).reversed().thenComparing(Mod::name, String.CASE_INSENSITIVE_ORDER));
	}

	/** A biome that has not been found is none as long as it is still being looked for. */
	private boolean issue(Status status) {
		return switch (status) {
			case EXCLUDED, UNKNOWN, TIMED_OUT -> true;
			case UNSEEN -> this.over;
			case FOUND, OTHER_DIMENSION -> false;
		};
	}

	Counts counts() {
		return this.counts;
	}

	/** Of the biomes that can be found, how many are: from 0 to 1. */
	double foundShare() {
		long sought = this.rows.stream().filter(row -> row.status() != Status.EXCLUDED && row.status() != Status.OTHER_DIMENSION).count();
		return sought == 0 ? 0.0D : this.counts.found() / (double) sought;
	}

	Row row(int biome) {
		return this.rows.get(biome);
	}

	String name(int biome) {
		return this.known.computeIfAbsent(this.rows.get(biome).entry().id(), this.names);
	}

	String typed() {
		return this.typed;
	}

	void search(String text) {
		this.typed = text;
		this.search = text.strip().toLowerCase(Locale.ROOT);
		this.closed.clear();
	}

	Filter filter() {
		return this.filter;
	}

	void filter(Filter filter) {
		this.filter = filter;
		this.closed.clear();
	}

	// What is looked for is to be seen without opening each mod.
	private boolean opensAll() {
		return !this.search.isEmpty() || this.filter == Filter.ISSUES;
	}

	boolean open(Mod mod) {
		return this.opensAll() ? !this.closed.contains(mod.id) : this.opened.getOrDefault(mod.id, this.mods.size() <= FEW_MODS);
	}

	void openOrClose(Mod mod) {
		if (!this.opensAll()) this.opened.put(mod.id, !this.open(mod));
		else if (!this.closed.remove(mod.id)) this.closed.add(mod.id);
	}

	/** The lines of the list from top to bottom. A mod without a biome to show has none. */
	List<Line> lines() {
		List<Line> lines = new ArrayList<>();
		for (Mod mod : this.mods) {
			boolean named = mod.name.toLowerCase(Locale.ROOT).contains(this.search);
			List<Line> biomes = new ArrayList<>();
			for (int place : mod.biomes) {
				if (this.passes(this.rows.get(place)) && (named || this.matches(place))) biomes.add(new Line(mod, place));
			}
			if (biomes.isEmpty()) continue;
			lines.add(new Line(mod, Line.HEADING));
			if (this.open(mod)) lines.addAll(biomes);
		}
		return lines;
	}

	private boolean matches(int biome) {
		return this.name(biome).toLowerCase(Locale.ROOT).contains(this.search) || this.rows.get(biome).entry().id().location().toString().contains(this.search);
	}

	private boolean passes(Row row) {
		return switch (this.filter) {
			case ALL -> true;
			case ISSUES -> this.issue(row.status());
			case OVERWORLD -> row.status() != Status.OTHER_DIMENSION;
			case SUBSURFACE -> row.entry().subsurface();
			case MODDED -> !row.entry().provider().equals(ResourceLocation.DEFAULT_NAMESPACE);
			case OTHER_DIMENSION -> row.status() == Status.OTHER_DIMENSION;
		};
	}
}
