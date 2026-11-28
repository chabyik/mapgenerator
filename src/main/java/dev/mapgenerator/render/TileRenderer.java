package dev.mapgenerator.render;

import dev.mapgenerator.store.MapRegion;
import dev.mapgenerator.store.RegionStore;

/** Renders one region (512x512 blocks) to ARGB pixels, optionally downsampled. */
public final class TileRenderer {
	public static final int MAX_LOD = 3;

	private TileRenderer() {
	}

	/** @return ARGB pixels of size {@code (512 >> lod)^2}, or {@code null} if the region has no data */
	public static int[] render(RegionStore store, int rx, int rz, int lod, Palette palette) {
		MapRegion region = store.get(rx, rz);
		if (region == null) {
			return null;
		}
		final int size = MapRegion.SIZE;

		// Copy the bottom row of the region to the north so the top row can be shaded.
		int[] northHeights = new int[size];
		boolean[] northLoaded = new boolean[size];
		MapRegion north = store.get(rx, rz - 1);
		if (north != null) {
			north.lock().readLock().lock();
			try {
				for (int lx = 0; lx < size; lx++) {
					if (north.hasColumn(lx, size - 1)) {
						northLoaded[lx] = true;
						northHeights[lx] = north.height(lx, size - 1);
					}
				}
			} finally {
				north.lock().readLock().unlock();
			}
		}

		int[] full = new int[size * size];
		int waterId = palette.waterId();
		region.lock().readLock().lock();
		try {
			for (int lz = 0; lz < size; lz++) {
				for (int lx = 0; lx < size; lx++) {
					if (!region.hasColumn(lx, lz)) {
						continue;
					}
					int id = region.colorId(lx, lz);
					if (id == 0) {
						continue;
					}
					int h = region.height(lx, lz);
					int nh;
					if (lz > 0) {
						nh = region.hasColumn(lx, lz - 1) ? region.height(lx, lz - 1) : h;
					} else {
						nh = northLoaded[lx] ? northHeights[lx] : h;
					}
					int b = MapShading.brightness(id == waterId, h, nh, region.waterDepth(lx, lz), lx, lz);
					full[lz * size + lx] = palette.color(id, b);
				}
			}
		} finally {
			region.lock().readLock().unlock();
		}
		return lod <= 0 ? full : downsample(full, size, Math.min(lod, MAX_LOD));
	}

	/** Averages {@code 2^lod x 2^lod} blocks of non-transparent pixels. */
	static int[] downsample(int[] src, int size, int lod) {
		int f = 1 << lod;
		int out = size / f;
		int[] dst = new int[out * out];
		for (int oz = 0; oz < out; oz++) {
			for (int ox = 0; ox < out; ox++) {
				int r = 0, g = 0, b = 0, n = 0;
				for (int dz = 0; dz < f; dz++) {
					int row = (oz * f + dz) * size + ox * f;
					for (int dx = 0; dx < f; dx++) {
						int c = src[row + dx];
						if ((c >>> 24) != 0) {
							r += (c >> 16) & 0xFF;
							g += (c >> 8) & 0xFF;
							b += c & 0xFF;
							n++;
						}
					}
				}
				if (n > 0) {
					dst[oz * out + ox] = 0xFF000000 | ((r / n) << 16) | ((g / n) << 8) | (b / n);
				}
			}
		}
		return dst;
	}
}
