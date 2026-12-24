package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.network.hydrology.HydrologyAvailability;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Landmass;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;

/**
 * What the hydrology screen shows of one server view: the latest status page, its map and river tiles, and the connection's
 * availability. It only stores what the hook delivered; obsolete connections, sessions and sequences never reach it.
 */
final class HydrologyScreenModel {
	/** What the player may see: nothing yet, the totals only, or everything an operator sees. */
	enum Access { NONE, GUEST, OPERATOR }

	private HydrologyAvailability availability;
	private long sessionId;
	@Nullable
	private HydrologySnapshot snapshot;
	private final Map<HydrologyMapTile.Key, HydrologyMapTile> tiles = new HashMap<>();
	private final Map<HydrologyMapTile.Key, HydrologyRiverTile> rivers = new HashMap<>();
	// Bumped whenever a tile's picture changes: its geometry, its owners' states or its rivers.
	private final Map<HydrologyMapTile.Key, Integer> tileVersions = new HashMap<>();
	// The cursors of the pages before the current one; the current page starts after pageCursor.
	private final List<String> previousCursors = new ArrayList<>();
	@Nullable
	private String pageCursor;
	// Bumped with every status page and when the session is forgotten, so the lists rebuild only when their rows change.
	private int version;

	HydrologyScreenModel(HydrologyAvailability availability) {
		this.availability = Objects.requireNonNull(availability, "availability");
	}

	HydrologyAvailability availability() {
		return this.availability;
	}

	/** Takes the hook's current availability; losing the session forgets everything it showed. */
	void setAvailability(HydrologyAvailability availability) {
		if (availability == this.availability) {
			return;
		}
		this.availability = Objects.requireNonNull(availability, "availability");
		if (availability != HydrologyAvailability.AVAILABLE) {
			this.clear();
		}
	}

	/** Applies one update of the open view or of the connection. Control results are left to the caller. */
	void accept(HydrologyUpdate update) {
		switch (update.body()) {
			case HydrologyUpdate.Availability value -> this.setAvailability(value.availability());
			case HydrologySnapshot page -> {
				if (this.sessionId != 0 && this.sessionId != update.sessionId()) {
					this.clear();
				}
				this.sessionId = update.sessionId();
				this.snapshot = page;
				this.version++;
				for (HydrologyMapTile.States states : page.tileStates()) {
					this.refreshStates(states);
				}
				if (page.settings() == null) {
					// A guest, or an operator who lost the role: no geometry may stay on screen.
					this.tiles.clear();
					this.rivers.clear();
					this.tileVersions.clear();
				}
			}
			case HydrologyMapTile tile -> {
				this.tiles.put(tile.key(), tile);
				this.bump(tile.key());
			}
			case HydrologyRiverTile river -> {
				this.rivers.put(river.key(), river);
				this.bump(river.key());
			}
			case HydrologyUpdate.ControlResult ignored -> {
			}
		}
	}

	// A snapshot may carry newer owner states for a tile it does not resend; they apply to the same geometry only.
	private void refreshStates(HydrologyMapTile.States states) {
		HydrologyMapTile tile = this.tiles.get(states.key());
		if (tile == null || tile.geometryRevision() != states.geometryRevision() || tile.owners().size() != states.states().size()) {
			return;
		}
		List<HydrologyMapTile.Owner> owners = new ArrayList<>(tile.owners().size());
		boolean changed = false;
		for (int i = 0; i < tile.owners().size(); i++) {
			HydrologyMapTile.Owner owner = tile.owners().get(i);
			HydrologySnapshot.State state = states.states().get(i);
			changed |= owner.state() != state;
			owners.add(new HydrologyMapTile.Owner(owner.id(), state));
		}
		if (changed) {
			this.tiles.put(tile.key(), new HydrologyMapTile(tile.key(), tile.geometryRevision(), tile.ownershipComplete(), tile.samples(), owners));
			this.bump(tile.key());
		}
	}

	private void bump(HydrologyMapTile.Key key) {
		this.tileVersions.merge(key, 1, Integer::sum);
	}

	private void clear() {
		this.version++;
		this.sessionId = 0;
		this.snapshot = null;
		this.tiles.clear();
		this.rivers.clear();
		this.tileVersions.clear();
		this.previousCursors.clear();
		this.pageCursor = null;
	}

	/** Drops the tiles the map no longer shows, so a long session does not keep every tile it ever passed. */
	void retainTiles(Set<HydrologyMapTile.Key> visible) {
		this.tiles.keySet().retainAll(visible);
		this.rivers.keySet().retainAll(visible);
		this.tileVersions.keySet().retainAll(visible);
	}

	long sessionId() {
		return this.sessionId;
	}

	int version() {
		return this.version;
	}

	Access access() {
		if (this.availability != HydrologyAvailability.AVAILABLE || this.snapshot == null) {
			return Access.NONE;
		}
		return this.snapshot.settings() == null ? Access.GUEST : Access.OPERATOR;
	}

	@Nullable
	HydrologySnapshot.Activity activity() {
		return this.snapshot == null ? null : this.snapshot.activity();
	}

	@Nullable
	HydrologySnapshot.Settings settings() {
		return this.snapshot == null ? null : this.snapshot.settings();
	}

	List<Landmass> rows() {
		return this.snapshot == null ? List.of() : this.snapshot.entries();
	}

	List<HydrologySnapshot.Pending> pending() {
		return this.snapshot == null ? List.of() : this.snapshot.pending();
	}

	List<HydrologySnapshot.PreparationNeighbor> preparationNeighbors() {
		return this.snapshot == null ? List.of() : this.snapshot.preparationNeighbors();
	}

	/** A neighbour's creation row by id, or null. */
	@Nullable
	HydrologySnapshot.PreparationNeighbor preparationNeighbor(@Nullable String id) {
		if (id == null) {
			return null;
		}
		for (HydrologySnapshot.PreparationNeighbor neighbor : this.preparationNeighbors()) {
			if (neighbor.id().equals(id)) {
				return neighbor;
			}
		}
		return null;
	}

	boolean fixedSet() {
		return this.snapshot != null && this.snapshot.fixedSet();
	}

	boolean neighborDiscoveryComplete() {
		return this.snapshot == null || this.snapshot.neighborDiscoveryComplete();
	}

	boolean indexComplete() {
		return this.snapshot == null || this.snapshot.indexComplete();
	}

	@Nullable
	Landmass row(@Nullable String id) {
		if (id == null) {
			return null;
		}
		for (Landmass row : this.rows()) {
			if (row.id().equals(id)) {
				return row;
			}
		}
		return null;
	}

	@Nullable
	HydrologyMapTile tile(HydrologyMapTile.Key key) {
		return this.tiles.get(key);
	}

	@Nullable
	HydrologyRiverTile river(HydrologyMapTile.Key key) {
		return this.rivers.get(key);
	}

	int tileVersion(HydrologyMapTile.Key key) {
		return this.tileVersions.getOrDefault(key, 0);
	}

	/** A landmass as the map knows it, by id: what the screen can say of one that is not on the current page. */
	@Nullable
	HydrologyMapTile.Owner owner(@Nullable String id) {
		if (id == null) {
			return null;
		}
		for (HydrologyMapTile tile : this.tiles.values()) {
			for (HydrologyMapTile.Owner owner : tile.owners()) {
				if (owner.id().equals(id)) {
					return owner;
				}
			}
		}
		return null;
	}

	/** The owner of a map sample, or null for unknown ground, sea and land without a known owner. */
	@Nullable
	HydrologyMapTile.Owner ownerAt(int blockX, int blockZ) {
		HydrologyMapTile.Key key = HydrologyMapView.tileAt(blockX, blockZ);
		HydrologyMapTile tile = this.tiles.get(key);
		if (tile == null) {
			return null;
		}
		int sample = tile.sampleAt(HydrologyMapView.sampleIndex(blockX - key.originX()), HydrologyMapView.sampleIndex(blockZ - key.originZ()));
		return sample >= HydrologyMapTile.FIRST_OWNER ? tile.owners().get(sample - HydrologyMapTile.FIRST_OWNER) : null;
	}

	/** The map sample at a block: one of the reserved values, or an owner index plus FIRST_OWNER; UNKNOWN without a tile. */
	int sampleAt(int blockX, int blockZ) {
		HydrologyMapTile.Key key = HydrologyMapView.tileAt(blockX, blockZ);
		HydrologyMapTile tile = this.tiles.get(key);
		if (tile == null) {
			return HydrologyMapTile.UNKNOWN;
		}
		return tile.sampleAt(HydrologyMapView.sampleIndex(blockX - key.originX()), HydrologyMapView.sampleIndex(blockZ - key.originZ()));
	}

	// Pages: the server answers a page after a cursor; going back replays the cursor of the page before.

	@Nullable
	String pageCursor() {
		return this.pageCursor;
	}

	int pageNumber() {
		return this.previousCursors.size() + 1;
	}

	@Nullable
	String nextPageCursor() {
		return this.snapshot == null ? null : this.snapshot.nextAfter();
	}

	boolean hasPreviousPage() {
		return !this.previousCursors.isEmpty();
	}

	/** Moves to the page after the current one and returns its cursor, or null when there is none. */
	@Nullable
	String turnToNextPage() {
		String next = this.nextPageCursor();
		if (next == null) {
			return null;
		}
		this.previousCursors.add(this.pageCursor == null ? "" : this.pageCursor);
		this.pageCursor = next;
		return next;
	}

	/** Moves to the page before the current one and returns its cursor; the first page has none. */
	@Nullable
	String turnToPreviousPage() {
		if (this.previousCursors.isEmpty()) {
			return null;
		}
		String previous = this.previousCursors.remove(this.previousCursors.size() - 1);
		this.pageCursor = previous.isEmpty() ? null : previous;
		return this.pageCursor;
	}
}
