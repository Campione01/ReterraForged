package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.Optional;

/** Explicit canonical identity namespaces; legacy descriptors are not classified from their spacing alone. */
public enum LandmassKind {
	COARSE(6, 256),
	FINE_ONLY(4, 16);

	private final int identityVersion;
	private final int spacing;

	LandmassKind(int identityVersion, int spacing) {
		this.identityVersion = identityVersion;
		this.spacing = spacing;
	}

	public int identityVersion() { return this.identityVersion; }
	public int spacing() { return this.spacing; }

	public static Optional<LandmassKind> fromIdentity(int version, int spacing) {
		for (LandmassKind kind : values()) {
			if (kind.identityVersion == version && kind.spacing == spacing) return Optional.of(kind);
		}
		return Optional.empty();
	}
}
