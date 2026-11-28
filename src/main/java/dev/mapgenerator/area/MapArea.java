package dev.mapgenerator.area;

/**
 * Square mapping area: blocks {@code [centerX - radius, centerX + radius] x [centerZ - radius, centerZ + radius]}
 * in a single dimension. Bounds are inclusive on both ends.
 */
public record MapArea(String dimension, int centerX, int centerZ, int radius) {
	public static final int MAX_RADIUS = 100_000;
	public static final int LARGE_RADIUS_WARNING = 15_000;

	public MapArea {
		if (dimension == null || dimension.isBlank()) {
			throw new IllegalArgumentException("dimension is required");
		}
		if (radius < 1 || radius > MAX_RADIUS) {
			throw new IllegalArgumentException("radius must be between 1 and " + MAX_RADIUS);
		}
	}

	public int minBlockX() {
		return centerX - radius;
	}

	public int maxBlockX() {
		return centerX + radius;
	}

	public int minBlockZ() {
		return centerZ - radius;
	}

	public int maxBlockZ() {
		return centerZ + radius;
	}

	/** Image width/height in pixels at 1 block = 1 pixel. */
	public int sizeBlocks() {
		return radius * 2 + 1;
	}

	public int minChunkX() {
		return Math.floorDiv(minBlockX(), 16);
	}

	public int maxChunkX() {
		return Math.floorDiv(maxBlockX(), 16);
	}

	public int minChunkZ() {
		return Math.floorDiv(minBlockZ(), 16);
	}

	public int maxChunkZ() {
		return Math.floorDiv(maxBlockZ(), 16);
	}

	public int chunksX() {
		return maxChunkX() - minChunkX() + 1;
	}

	public int chunksZ() {
		return maxChunkZ() - minChunkZ() + 1;
	}

	public long totalChunks() {
		return (long) chunksX() * chunksZ();
	}

	public boolean containsChunk(int chunkX, int chunkZ) {
		return chunkX >= minChunkX() && chunkX <= maxChunkX() && chunkZ >= minChunkZ() && chunkZ <= maxChunkZ();
	}

	public int minRegionX() {
		return minChunkX() >> 5;
	}

	public int maxRegionX() {
		return maxChunkX() >> 5;
	}

	public int minRegionZ() {
		return minChunkZ() >> 5;
	}

	public int maxRegionZ() {
		return maxChunkZ() >> 5;
	}
}
