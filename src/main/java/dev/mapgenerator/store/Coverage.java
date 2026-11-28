package dev.mapgenerator.store;

import dev.mapgenerator.area.MapArea;
import java.util.BitSet;

/** Tracks which chunks inside the area have been captured. Thread-safe. */
public final class Coverage {
	private final MapArea area;
	private final int minCx;
	private final int minCz;
	private final int chunksX;
	private final int chunksZ;
	private final BitSet loaded;
	private volatile int loadedCount;

	public Coverage(MapArea area) {
		this.area = area;
		this.minCx = area.minChunkX();
		this.minCz = area.minChunkZ();
		this.chunksX = area.chunksX();
		this.chunksZ = area.chunksZ();
		this.loaded = new BitSet(Math.toIntExact(area.totalChunks()));
	}

	public MapArea area() {
		return area;
	}

	public long total() {
		return area.totalChunks();
	}

	public int loadedCount() {
		return loadedCount;
	}

	public boolean complete() {
		return loadedCount == total();
	}

	/** @return true if this chunk was not loaded before */
	public synchronized boolean mark(int cx, int cz) {
		if (!area.containsChunk(cx, cz)) {
			return false;
		}
		int idx = (cz - minCz) * chunksX + (cx - minCx);
		if (loaded.get(idx)) {
			return false;
		}
		loaded.set(idx);
		loadedCount++;
		return true;
	}

	/** Marks every chunk set in a region's chunk mask that lies inside the area. */
	public synchronized void markRegion(int rx, int rz, BitSet regionMask) {
		for (int i = regionMask.nextSetBit(0); i >= 0; i = regionMask.nextSetBit(i + 1)) {
			int cx = (rx << 5) + (i & 31);
			int cz = (rz << 5) + (i >> 5);
			mark(cx, cz);
		}
	}

	public synchronized boolean isLoaded(int cx, int cz) {
		if (!area.containsChunk(cx, cz)) {
			return false;
		}
		return loaded.get((cz - minCz) * chunksX + (cx - minCx));
	}

	public int chunksX() {
		return chunksX;
	}

	public int chunksZ() {
		return chunksZ;
	}

	public synchronized BitSet snapshot() {
		return (BitSet) loaded.clone();
	}

	/**
	 * Nearest missing chunk to the given chunk by ring (Chebyshev) search, preferring the closest
	 * Euclidean candidate within the first ring that has one.
	 *
	 * @return {@code {cx, cz}} or {@code null} if every chunk is loaded
	 */
	public synchronized int[] nearestMissing(int fromCx, int fromCz) {
		if (loadedCount == total()) {
			return null;
		}
		int maxCx = minCx + chunksX - 1;
		int maxCz = minCz + chunksZ - 1;
		int startX = Math.clamp(fromCx, minCx, maxCx);
		int startZ = Math.clamp(fromCz, minCz, maxCz);
		int maxRing = Math.max(Math.max(startX - minCx, maxCx - startX), Math.max(startZ - minCz, maxCz - startZ));
		for (int d = 0; d <= maxRing; d++) {
			int[] best = null;
			long bestDist = Long.MAX_VALUE;
			for (int dz = -d; dz <= d; dz++) {
				int cz = startZ + dz;
				if (cz < minCz || cz > maxCz) {
					continue;
				}
				boolean edgeRow = dz == -d || dz == d;
				int step = edgeRow ? 1 : 2 * d;
				for (int dx = -d; dx <= d; dx += Math.max(step, 1)) {
					int cx = startX + dx;
					if (cx < minCx || cx > maxCx) {
						continue;
					}
					if (!loaded.get((cz - minCz) * chunksX + (cx - minCx))) {
						long ddx = cx - fromCx;
						long ddz = cz - fromCz;
						long dist = ddx * ddx + ddz * ddz;
						if (dist < bestDist) {
							bestDist = dist;
							best = new int[]{cx, cz};
						}
					}
				}
			}
			if (best != null) {
				return best;
			}
		}
		return null;
	}
}
