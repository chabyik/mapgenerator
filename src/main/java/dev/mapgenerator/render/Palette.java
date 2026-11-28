package dev.mapgenerator.render;

/**
 * Maps a packed map color ({@code colorId * 4 + brightness}) to ARGB. Color id 0 (NONE) is transparent.
 */
public final class Palette {
	private final int[] argb;
	private final int waterId;

	public Palette(int[] argbByPackedId, int waterId) {
		if (argbByPackedId.length != 256) {
			throw new IllegalArgumentException("palette needs 256 entries");
		}
		this.argb = argbByPackedId.clone();
		for (int b = 0; b < 4; b++) {
			this.argb[b] = 0;
		}
		this.waterId = waterId;
	}

	public int waterId() {
		return waterId;
	}

	public int color(int colorId, int brightness) {
		return argb[((colorId & 0x3F) << 2) | (brightness & 3)];
	}
}
