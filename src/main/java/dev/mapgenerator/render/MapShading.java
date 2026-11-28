package dev.mapgenerator.render;

/**
 * Brightness rules ported from vanilla {@code MapItem#update} at map scale 1 (1 block = 1 pixel).
 * Brightness ids match {@code MapColor.Brightness}: 0 = LOW, 1 = NORMAL, 2 = HIGH.
 */
public final class MapShading {
	public static final int LOW = 0;
	public static final int NORMAL = 1;
	public static final int HIGH = 2;

	private MapShading() {
	}

	/**
	 * @param isWater     whether the surface color is {@code MapColor.WATER}
	 * @param height      surface Y of this column
	 * @param northHeight surface Y of the column directly north (z - 1); pass {@code height} if unknown
	 * @param waterDepth  fluid depth below the surface block
	 * @param x           world block X
	 * @param z           world block Z
	 */
	public static int brightness(boolean isWater, int height, int northHeight, int waterDepth, int x, int z) {
		int parity = (x + z) & 1;
		if (isWater) {
			double d = waterDepth * 0.1 + parity * 0.2;
			if (d < 0.5) {
				return HIGH;
			}
			return d > 0.9 ? LOW : NORMAL;
		}
		// vanilla: (h - prevH) * 4 / (scale + 4) + (parity - 0.5) * 0.4, with scale = 1
		double d = (height - northHeight) * 4.0 / 5.0 + (parity - 0.5) * 0.4;
		if (d > 0.6) {
			return HIGH;
		}
		return d < -0.6 ? LOW : NORMAL;
	}
}
