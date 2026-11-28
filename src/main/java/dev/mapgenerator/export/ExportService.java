package dev.mapgenerator.export;

import dev.mapgenerator.area.MapArea;
import dev.mapgenerator.render.MapShading;
import dev.mapgenerator.render.Palette;
import dev.mapgenerator.render.PngWriter;
import dev.mapgenerator.store.MapRegion;
import dev.mapgenerator.store.RegionStore;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.zip.Deflater;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Writes the whole area to a PNG file, streaming one row at a time. One job runs at a time. */
public final class ExportService implements AutoCloseable {
	private static final Logger LOGGER = LoggerFactory.getLogger("mapgenerator");
	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

	public enum State { RUNNING, DONE, FAILED }

	public record Job(String id, State state, double progress, Path file, String error) {
		public Job with(State state, double progress, String error) {
			return new Job(id, state, progress, file, error);
		}
	}

	private final Path exportDir;
	private final Consumer<Job> listener;
	private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "MapGenerator-Export");
		t.setDaemon(true);
		return t;
	});
	private final AtomicReference<Job> current = new AtomicReference<>();

	public ExportService(Path exportDir, Consumer<Job> listener) {
		this.exportDir = exportDir;
		this.listener = listener;
	}

	public Job current() {
		return current.get();
	}

	public Job find(String id) {
		Job job = current.get();
		return job != null && job.id().equals(id) ? job : null;
	}

	/** Starts an export. Returns {@code null} if one is already running. */
	public synchronized Job start(RegionStore store, MapArea area, Palette palette, String worldId) {
		Job running = current.get();
		if (running != null && running.state() == State.RUNNING) {
			return null;
		}
		String name = sanitize(worldId) + "_" + sanitize(area.dimension()) + "_c" + area.centerX() + "_" + area.centerZ()
				+ "_r" + area.radius() + "_" + LocalDateTime.now().format(STAMP) + ".png";
		Job job = new Job(UUID.randomUUID().toString(), State.RUNNING, 0, exportDir.resolve(name), null);
		current.set(job);
		listener.accept(job);
		executor.execute(() -> run(job, store, area, palette));
		return job;
	}

	private void run(Job job, RegionStore store, MapArea area, Palette palette) {
		Path tmp = job.file().resolveSibling(job.file().getFileName() + ".part");
		try {
			Files.createDirectories(exportDir);
			try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(tmp), 1 << 16)) {
				writePng(out, store, area, palette, p -> update(job.with(State.RUNNING, p, null)));
			}
			Files.move(tmp, job.file(), StandardCopyOption.REPLACE_EXISTING);
			update(job.with(State.DONE, 1, null));
			LOGGER.info("Exported map to {}", job.file());
		} catch (Exception e) {
			LOGGER.error("Map export failed", e);
			try {
				Files.deleteIfExists(tmp);
			} catch (IOException ignored) {
				// best effort
			}
			update(job.with(State.FAILED, 0, String.valueOf(e.getMessage())));
		}
	}

	private void update(Job job) {
		Job prev = current.get();
		if (prev != null && prev.id().equals(job.id())) {
			current.set(job);
		}
		listener.accept(job);
	}

	/** Renders the area into {@code out}. Visible for tests. */
	public static void writePng(OutputStream out, RegionStore store, MapArea area, Palette palette, Consumer<Double> progress)
			throws IOException {
		int width = area.sizeBlocks();
		int minX = area.minBlockX();
		RowReader reader = new RowReader(store, minX, width);
		Row prev = new Row(width);
		Row cur = new Row(width);
		int[] pixels = new int[width];
		int waterId = palette.waterId();
		reader.read(area.minBlockZ() - 1, prev);

		try (PngWriter png = new PngWriter(nonClosing(out), width, width, Deflater.DEFAULT_COMPRESSION)) {
			int lastPct = -1;
			for (int i = 0; i < width; i++) {
				int z = area.minBlockZ() + i;
				reader.read(z, cur);
				for (int x = 0; x < width; x++) {
					int id = cur.colorIds[x];
					if (!cur.loaded[x] || id == 0) {
						pixels[x] = 0;
						continue;
					}
					int h = cur.heights[x];
					int nh = prev.loaded[x] ? prev.heights[x] : h;
					int b = MapShading.brightness(id == waterId, h, nh, cur.depths[x], minX + x, z);
					pixels[x] = palette.color(id, b);
				}
				png.writeRow(pixels);
				Row swap = prev;
				prev = cur;
				cur = swap;
				int pct = (int) ((i + 1) * 100L / width);
				if (pct != lastPct) {
					lastPct = pct;
					progress.accept(pct / 100.0);
				}
			}
			png.finish();
		}
	}

	private static final class Row {
		final int[] colorIds;
		final int[] heights;
		final int[] depths;
		final boolean[] loaded;

		Row(int width) {
			colorIds = new int[width];
			heights = new int[width];
			depths = new int[width];
			loaded = new boolean[width];
		}
	}

	/** Reads one block row across regions, keeping references to the current band of regions. */
	private static final class RowReader {
		private final RegionStore store;
		private final int minX;
		private final int width;
		private final int minRx;
		private int bandRz = Integer.MIN_VALUE;
		private MapRegion[] band;

		RowReader(RegionStore store, int minX, int width) {
			this.store = store;
			this.minX = minX;
			this.width = width;
			this.minRx = minX >> 9;
			this.band = new MapRegion[((minX + width - 1) >> 9) - minRx + 1];
		}

		void read(int z, Row row) {
			int rz = z >> 9;
			if (rz != bandRz) {
				bandRz = rz;
				for (int i = 0; i < band.length; i++) {
					band[i] = store.get(minRx + i, rz);
				}
			}
			int lz = z & 511;
			java.util.Arrays.fill(row.loaded, false);
			int x = 0;
			while (x < width) {
				int wx = minX + x;
				int rx = wx >> 9;
				int segEnd = Math.min(width, ((rx + 1) << 9) - minX);
				MapRegion region = band[rx - minRx];
				if (region != null) {
					region.lock().readLock().lock();
					try {
						for (int i = x; i < segEnd; i++) {
							int lx = (minX + i) & 511;
							if (region.hasColumn(lx, lz)) {
								row.loaded[i] = true;
								row.colorIds[i] = region.colorId(lx, lz);
								row.heights[i] = region.height(lx, lz);
								row.depths[i] = region.waterDepth(lx, lz);
							}
						}
					} finally {
						region.lock().readLock().unlock();
					}
				}
				x = segEnd;
			}
		}
	}

	static String sanitize(String s) {
		return s.replaceAll("[^A-Za-z0-9._-]", "_");
	}

	private static OutputStream nonClosing(OutputStream out) {
		return new java.io.FilterOutputStream(out) {
			@Override
			public void write(byte[] b, int off, int len) throws IOException {
				out.write(b, off, len);
			}

			@Override
			public void close() throws IOException {
				out.flush();
			}
		};
	}

	@Override
	public void close() {
		executor.shutdownNow();
	}
}
