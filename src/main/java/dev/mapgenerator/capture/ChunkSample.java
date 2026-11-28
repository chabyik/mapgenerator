package dev.mapgenerator.capture;

/**
 * Per-column surface data for one chunk, indexed by {@code localZ * 16 + localX}.
 *
 * @param colorIds   {@code MapColor.id} of the surface block (0 = none / transparent)
 * @param heights    Y of the surface block
 * @param waterDepth number of fluid blocks below the surface block (unsigned, capped at 255)
 */
public record ChunkSample(int chunkX, int chunkZ, byte[] colorIds, short[] heights, byte[] waterDepth) {
	public static final int COLUMNS = 256;

	public ChunkSample {
		if (colorIds.length != COLUMNS || heights.length != COLUMNS || waterDepth.length != COLUMNS) {
			throw new IllegalArgumentException("ChunkSample arrays must have 256 entries");
		}
	}

	public static ChunkSample empty(int chunkX, int chunkZ) {
		return new ChunkSample(chunkX, chunkZ, new byte[COLUMNS], new short[COLUMNS], new byte[COLUMNS]);
	}
}
