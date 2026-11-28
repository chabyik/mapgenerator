package dev.mapgenerator.store;

import dev.mapgenerator.capture.ChunkSample;
import java.util.BitSet;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * 32x32 chunks (512x512 columns) of captured surface data. Column index = {@code localZ * 512 + localX}.
 * Reads take {@link #lock()}'s read lock; writes happen only through {@link RegionStore#write}.
 */
public final class MapRegion {
	public static final int CHUNKS = 32;
	public static final int SIZE = CHUNKS * 16;
	public static final int COLUMNS = SIZE * SIZE;

	final int rx;
	final int rz;
	final byte[] colorIds;
	final short[] heights;
	final byte[] waterDepth;
	final BitSet chunkMask;
	private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
	private volatile long version;
	boolean dirty;

	MapRegion(int rx, int rz) {
		this(rx, rz, new byte[COLUMNS], new short[COLUMNS], new byte[COLUMNS], new BitSet(CHUNKS * CHUNKS));
	}

	MapRegion(int rx, int rz, byte[] colorIds, short[] heights, byte[] waterDepth, BitSet chunkMask) {
		this.rx = rx;
		this.rz = rz;
		this.colorIds = colorIds;
		this.heights = heights;
		this.waterDepth = waterDepth;
		this.chunkMask = chunkMask;
	}

	public int rx() {
		return rx;
	}

	public int rz() {
		return rz;
	}

	public ReentrantReadWriteLock lock() {
		return lock;
	}

	public long version() {
		return version;
	}

	/** Caller must hold the read lock. */
	public boolean hasChunk(int localChunkX, int localChunkZ) {
		return chunkMask.get(localChunkZ * CHUNKS + localChunkX);
	}

	/** Caller must hold the read lock. */
	public boolean hasColumn(int lx, int lz) {
		return chunkMask.get((lz >> 4) * CHUNKS + (lx >> 4));
	}

	/** Caller must hold the read lock. */
	public int colorId(int lx, int lz) {
		return colorIds[lz * SIZE + lx] & 0xFF;
	}

	/** Caller must hold the read lock. */
	public int height(int lx, int lz) {
		return heights[lz * SIZE + lx];
	}

	/** Caller must hold the read lock. */
	public int waterDepth(int lx, int lz) {
		return waterDepth[lz * SIZE + lx] & 0xFF;
	}

	/** Caller must hold the read lock. */
	public int chunkCount() {
		return chunkMask.cardinality();
	}

	/** Copies the chunk mask. Caller must hold the read lock. */
	public BitSet chunkMaskCopy() {
		return (BitSet) chunkMask.clone();
	}

	/** Caller must hold the write lock. */
	void put(ChunkSample sample) {
		int lcx = sample.chunkX() & (CHUNKS - 1);
		int lcz = sample.chunkZ() & (CHUNKS - 1);
		int baseX = lcx * 16;
		int baseZ = lcz * 16;
		for (int z = 0; z < 16; z++) {
			int dst = (baseZ + z) * SIZE + baseX;
			int src = z * 16;
			System.arraycopy(sample.colorIds(), src, colorIds, dst, 16);
			System.arraycopy(sample.heights(), src, heights, dst, 16);
			System.arraycopy(sample.waterDepth(), src, waterDepth, dst, 16);
		}
		chunkMask.set(lcz * CHUNKS + lcx);
		dirty = true;
		version++;
	}
}
