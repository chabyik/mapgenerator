package dev.mapgenerator.session;

import dev.mapgenerator.area.AreaStore;
import dev.mapgenerator.area.MapArea;
import dev.mapgenerator.capture.ChunkSample;
import dev.mapgenerator.render.Palette;
import dev.mapgenerator.render.PngWriter;
import dev.mapgenerator.render.TileRenderer;
import dev.mapgenerator.store.Coverage;
import dev.mapgenerator.store.MapRegion;
import dev.mapgenerator.store.RegionStore;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * State for one connection to a world. Chunk samples are applied on a single worker thread; HTTP threads only
 * read. Listeners are notified from the worker thread.
 */
public final class MapSession implements AutoCloseable {
	private static final Logger LOGGER = LoggerFactory.getLogger("mapgenerator");

	public interface Listener {
		/** Batched tile changes ({rx, rz, v}) plus current coverage; called at most every 250 ms. */
		void onUpdate(MapSession session, List<long[]> tiles);

		/** Area or coverage was rebuilt. */
		void onStateChanged(MapSession session);
	}

	public record PlayerPos(String dimension, double x, double z, float yaw) {
	}

	private record TileKey(String dimension, int rx, int rz, int lod) {
	}

	private record CachedTile(long version, long northVersion, byte[] png) {
	}

	private final WorldIdentity world;
	private final Path worldDir;
	private final int maxCachedRegions;
	private final Listener listener;
	private final ScheduledExecutorService worker;
	private final Map<String, RegionStore> stores = new ConcurrentHashMap<>();
	private final Set<Long> pendingTiles = new LinkedHashSet<>(); // worker thread only
	private final AtomicLong tileCounter = new AtomicLong();
	private final Map<TileKey, CachedTile> tileCache = new LinkedHashMap<>(64, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<TileKey, CachedTile> eldest) {
			return size() > 384;
		}
	};

	private volatile MapArea area;
	private volatile Coverage coverage;
	private volatile PlayerPos player;
	private volatile int[] nearestMissing;
	private volatile boolean closed;

	public MapSession(WorldIdentity world, Path rootDir, int maxCachedRegions, Listener listener) {
		this.world = world;
		this.worldDir = rootDir.resolve("worlds").resolve(world.id());
		this.maxCachedRegions = maxCachedRegions;
		this.listener = listener;
		this.worker = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread t = new Thread(r, "MapGenerator-Worker");
			t.setDaemon(true);
			return t;
		});
		worker.scheduleWithFixedDelay(guard(this::publishUpdates), 250, 250, TimeUnit.MILLISECONDS);
		worker.scheduleWithFixedDelay(guard(this::updateNearestMissing), 1, 1, TimeUnit.SECONDS);
		worker.scheduleWithFixedDelay(guard(this::flush), 30, 30, TimeUnit.SECONDS);

		MapArea saved = AreaStore.load(worldDir);
		if (saved != null) {
			this.area = saved;
			worker.execute(guard(() -> rebuildCoverage(saved)));
		}
	}

	private Runnable guard(Runnable task) {
		return () -> {
			try {
				task.run();
			} catch (Throwable t) {
				LOGGER.error("MapGenerator worker task failed", t);
			}
		};
	}

	public WorldIdentity world() {
		return world;
	}

	public MapArea area() {
		return area;
	}

	public Coverage coverage() {
		return coverage;
	}

	public PlayerPos player() {
		return player;
	}

	public int[] nearestMissing() {
		return nearestMissing;
	}

	public RegionStore store(String dimension) {
		return stores.computeIfAbsent(dimension,
				d -> new RegionStore(worldDir.resolve(WorldIdentity.sanitize(d)).resolve("regions"), maxCachedRegions));
	}

	/** Whether a chunk in this dimension should be captured right now. */
	public boolean wants(String dimension, int chunkX, int chunkZ) {
		MapArea a = area;
		return !closed && a != null && a.dimension().equals(dimension) && a.containsChunk(chunkX, chunkZ);
	}

	public void submit(String dimension, ChunkSample sample) {
		execute(() -> apply(dimension, sample));
	}

	/**
	 * Runs a task on the worker. The session can be closed from the network thread at any moment (disconnect),
	 * so a task that arrives after shutdown is dropped instead of throwing on the caller's thread.
	 */
	private void execute(Runnable task) {
		if (closed) {
			return;
		}
		try {
			worker.execute(guard(task));
		} catch (RejectedExecutionException e) {
			// session closed concurrently
		}
	}

	private void apply(String dimension, ChunkSample sample) {
		MapArea a = area;
		if (a == null || !a.dimension().equals(dimension) || !a.containsChunk(sample.chunkX(), sample.chunkZ())) {
			return;
		}
		store(dimension).write(sample);
		Coverage c = coverage;
		if (c != null && c.area().equals(a)) {
			c.mark(sample.chunkX(), sample.chunkZ());
		}
		int rx = sample.chunkX() >> 5;
		int rz = sample.chunkZ() >> 5;
		pendingTiles.add(pack(rx, rz));
		if ((sample.chunkZ() & 31) == 31) {
			pendingTiles.add(pack(rx, rz + 1)); // the region to the south shades its top row from this one
		}
	}

	public void setArea(MapArea newArea) {
		this.area = newArea;
		execute(() -> {
			AreaStore.save(worldDir, newArea);
			if (newArea == null) {
				coverage = null;
				nearestMissing = null;
				listener.onStateChanged(this);
			} else {
				rebuildCoverage(newArea);
			}
		});
	}

	private void rebuildCoverage(MapArea a) {
		Coverage c = new Coverage(a);
		RegionStore store = store(a.dimension());
		for (int rz = a.minRegionZ(); rz <= a.maxRegionZ(); rz++) {
			for (int rx = a.minRegionX(); rx <= a.maxRegionX(); rx++) {
				BitSet mask = store.mask(rx, rz);
				if (mask != null) {
					c.markRegion(rx, rz, mask);
				}
			}
		}
		if (area == a) {
			coverage = c;
			updateNearestMissing();
			listener.onStateChanged(this);
		}
	}

	public void updatePlayer(PlayerPos pos) {
		this.player = pos;
	}

	private void updateNearestMissing() {
		Coverage c = coverage;
		PlayerPos p = player;
		if (c == null || p == null || !p.dimension().equals(c.area().dimension())) {
			nearestMissing = null;
			return;
		}
		nearestMissing = c.nearestMissing(Math.floorDiv((int) Math.floor(p.x()), 16), Math.floorDiv((int) Math.floor(p.z()), 16));
	}

	private void publishUpdates() {
		if (pendingTiles.isEmpty()) {
			return;
		}
		List<long[]> tiles = new ArrayList<>(pendingTiles.size());
		for (long key : pendingTiles) {
			tiles.add(new long[]{(int) (key >> 32), (int) key, tileCounter.incrementAndGet()});
		}
		pendingTiles.clear();
		listener.onUpdate(this, tiles);
	}

	/** Encoded PNG of a region tile in the area's dimension, or {@code null} if it has no data. */
	public byte[] tilePng(int rx, int rz, int lod, Palette palette) {
		MapArea a = area;
		if (a == null) {
			return null;
		}
		RegionStore store = store(a.dimension());
		MapRegion region = store.get(rx, rz);
		if (region == null) {
			return null;
		}
		MapRegion north = store.get(rx, rz - 1);
		long version = region.version();
		long northVersion = north == null ? -1 : north.version();
		TileKey key = new TileKey(a.dimension(), rx, rz, lod);
		synchronized (tileCache) {
			CachedTile cached = tileCache.get(key);
			if (cached != null && cached.version() == version && cached.northVersion() == northVersion) {
				return cached.png();
			}
		}
		int[] argb = TileRenderer.render(store, rx, rz, lod, palette);
		if (argb == null) {
			return null;
		}
		int size = MapRegion.SIZE >> lod;
		byte[] png = PngWriter.encode(argb, size, size, 1);
		synchronized (tileCache) {
			tileCache.put(key, new CachedTile(version, northVersion, png));
		}
		return png;
	}

	public void flush() {
		for (RegionStore store : stores.values()) {
			store.flushDirty();
		}
	}

	@Override
	public void close() {
		if (closed) {
			return;
		}
		closed = true;
		worker.execute(guard(() -> {
			for (RegionStore store : stores.values()) {
				store.close();
			}
		}));
		worker.shutdown();
		try {
			if (!worker.awaitTermination(15, TimeUnit.SECONDS)) {
				LOGGER.warn("MapGenerator worker did not finish saving in time");
				worker.shutdownNow();
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private static long pack(int rx, int rz) {
		return ((long) rx << 32) | (rz & 0xFFFFFFFFL);
	}
}
