package dev.mapgenerator.store;

import dev.mapgenerator.capture.ChunkSample;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Region data for one world dimension. Keeps an LRU of regions in memory and persists dirty ones to disk.
 * All structural access and every write go through this object's monitor, so a region can never be evicted
 * while a write to it is in progress. Readers get a region reference and then read under its read lock.
 */
public final class RegionStore implements AutoCloseable {
	private static final Logger LOGGER = LoggerFactory.getLogger("mapgenerator");

	private final Path dir;
	private final int maxCached;
	private final LinkedHashMap<Long, MapRegion> cache = new LinkedHashMap<>(64, 0.75f, true);

	public RegionStore(Path dir, int maxCached) {
		this.dir = dir;
		this.maxCached = Math.max(4, maxCached);
	}

	public Path dir() {
		return dir;
	}

	private static long key(int rx, int rz) {
		return ((long) rx << 32) | (rz & 0xFFFFFFFFL);
	}

	/** Returns the region, loading it from disk if needed, or {@code null} if it has no data. */
	public synchronized MapRegion get(int rx, int rz) {
		long key = key(rx, rz);
		MapRegion region = cache.get(key);
		if (region != null) {
			return region;
		}
		Path file = RegionFile.path(dir, rx, rz);
		if (!Files.isRegularFile(file)) {
			return null;
		}
		try {
			region = RegionFile.read(file);
		} catch (IOException e) {
			LOGGER.error("Failed to read region {}; it will be rebuilt from new chunk data", file, e);
			quarantine(file);
			return null;
		}
		insert(key, region);
		return region;
	}

	/** Stores a chunk sample and returns the region it went into. */
	public synchronized MapRegion write(ChunkSample sample) {
		int rx = sample.chunkX() >> 5;
		int rz = sample.chunkZ() >> 5;
		MapRegion region = get(rx, rz);
		if (region == null) {
			region = new MapRegion(rx, rz);
			insert(key(rx, rz), region);
		}
		region.lock().writeLock().lock();
		try {
			region.put(sample);
		} finally {
			region.lock().writeLock().unlock();
		}
		return region;
	}

	/** Chunk mask of a region without loading its full data, or {@code null} if the region has no data. */
	public synchronized BitSet mask(int rx, int rz) {
		MapRegion region = cache.get(key(rx, rz));
		if (region != null) {
			region.lock().readLock().lock();
			try {
				return region.chunkMaskCopy();
			} finally {
				region.lock().readLock().unlock();
			}
		}
		Path file = RegionFile.path(dir, rx, rz);
		if (!Files.isRegularFile(file)) {
			return null;
		}
		try {
			return RegionFile.readMask(file);
		} catch (IOException e) {
			LOGGER.error("Failed to read region mask {}", file, e);
			return null;
		}
	}

	public synchronized int flushDirty() {
		int written = 0;
		for (MapRegion region : new ArrayList<>(cache.values())) {
			if (region.dirty && save(region)) {
				written++;
			}
		}
		return written;
	}

	@Override
	public synchronized void close() {
		flushDirty();
		cache.clear();
	}

	private void insert(long key, MapRegion region) {
		cache.put(key, region);
		if (cache.size() <= maxCached) {
			return;
		}
		List<Long> evict = new ArrayList<>();
		Iterator<Map.Entry<Long, MapRegion>> it = cache.entrySet().iterator();
		int excess = cache.size() - maxCached;
		while (it.hasNext() && evict.size() < excess) {
			Map.Entry<Long, MapRegion> entry = it.next();
			if (entry.getKey() != key) {
				evict.add(entry.getKey());
			}
		}
		for (Long k : evict) {
			MapRegion old = cache.get(k);
			if (old.dirty && !save(old)) {
				continue; // keep it in memory rather than lose data
			}
			cache.remove(k);
		}
	}

	private boolean save(MapRegion region) {
		region.lock().readLock().lock();
		try {
			RegionFile.write(RegionFile.path(dir, region.rx, region.rz), region);
			region.dirty = false;
			return true;
		} catch (IOException e) {
			LOGGER.error("Failed to save region {},{} in {}", region.rx, region.rz, dir, e);
			return false;
		} finally {
			region.lock().readLock().unlock();
		}
	}

	private static void quarantine(Path file) {
		try {
			Files.move(file, file.resolveSibling(file.getFileName() + ".corrupt-" + System.currentTimeMillis()));
		} catch (IOException ignored) {
			// best effort
		}
	}
}
