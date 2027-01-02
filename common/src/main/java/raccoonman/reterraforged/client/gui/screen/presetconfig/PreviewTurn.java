package raccoonman.reterraforged.client.gui.screen.presetconfig;

/** Clockwise turns of the land. Column centres rotate about the middle of the square, between samples on an even grid. */
enum PreviewTurn {
	SOUTH(1, 0), EAST(0, 1), NORTH(-1, 0), WEST(0, -1);

	private static final PreviewTurn[] DIRECTIONS = values();
	final int cosine, sine;

	PreviewTurn(int cosine, int sine) {
		this.cosine = cosine;
		this.sine = sine;
	}

	PreviewTurn turn(int quarterSteps) {
		return DIRECTIONS[(this.ordinal() + quarterSteps) & 3];
	}

	/** Walk the picture from back to front, reading the unturned land. */
	int cell(int across, int depth, int size) {
		int x = axis(across, depth, this.cosine, this.sine, size);
		int z = axis(across, depth, -this.sine, this.cosine, size);
		return z * size + x;
	}

	PreviewPicking.Column column(FitIslandView.Projection projection, int x, int z, int size, int lift) {
		int across = axis(x, z, this.cosine, -this.sine, size);
		int depth = axis(x, z, this.sine, this.cosine, size);
		return PreviewPicking.column(projection, across - size / 2, depth - size / 2, lift);
	}

	private static int axis(int a, int b, int first, int second, int size) {
		return first * a + second * b + (first + second < 0 ? size - 1 : 0);
	}
}
