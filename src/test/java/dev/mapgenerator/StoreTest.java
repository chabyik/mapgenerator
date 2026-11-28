package dev.mapgenerator;

import static org.junit.jupiter.api.Assertions.*;

import dev.mapgenerator.area.MapArea;
import dev.mapgenerator.capture.ChunkSample;
import dev.mapgenerator.export.ExportService;
import dev.mapgenerator.render.Palette;
import dev.mapgenerator.render.TileRenderer;
import dev.mapgenerator.store.Coverage;
import dev.mapgenerator.store.MapRegion;
import dev.mapgenerator.store.RegionFile;
import dev.mapgenerator.store.RegionStore;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.BitSet;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StoreTest {
	@TempDir
	Path dir;

	static ChunkSample sample(int cx, int cz, int colorId, int height) {
		ChunkSample s = ChunkSample.empty(cx, cz);
		for (int i = 0; i < 256; i++) {
			s.colorIds()[i] = (byte) colorId;
			s.heights()[i] = (short) height;
			s.waterDepth()[i] = (byte) 3;
		}
		return s;
	}

	static Palette palette() {
		int[] argb = new int[256];
		for (int id = 0; id < 64; id++) {
			for (int b = 0; b < 4; b++) {
				argb[id * 4 + b] = 0xFF000000 | (id << 16) | (b << 8) | 0x7F;
			}
		}
		return new Palette(argb, 12);
	}

	@Test
	void regionSurvivesFlushAndReload() {
		try (RegionStore store = new RegionStore(dir, 4)) {
			store.write(sample(-1, -1, 7, -50));
			store.write(sample(5, 3, 12, 300));
		}
		RegionStore reopened = new RegionStore(dir, 4);
		MapRegion r = reopened.get(-1, -1);
		assertNotNull(r);
		assertTrue(r.hasChunk(31, 31));
		assertEquals(7, r.colorId(511, 511));
		assertEquals(-50, r.height(500, 500));
		assertEquals(3, r.waterDepth(500, 500));
		MapRegion r0 = reopened.get(0, 0);
		assertEquals(12, r0.colorId(5 * 16, 3 * 16));
		assertEquals(300, r0.height(5 * 16 + 15, 3 * 16 + 15));
		assertNull(reopened.get(10, 10));
		BitSet mask = reopened.mask(0, 0);
		assertEquals(1, mask.cardinality());
		assertTrue(mask.get(3 * 32 + 5));
	}

	@Test
	void evictionPersistsDirtyRegions() throws Exception {
		RegionStore store = new RegionStore(dir, 4);
		for (int i = 0; i < 10; i++) {
			store.write(sample(i * 32, 0, 1, 64));
		}
		// early regions were evicted and must already be on disk
		assertTrue(RegionFile.readMask(RegionFile.path(dir, 0, 0)).get(0));
		assertEquals(1, store.get(0, 0).colorId(0, 0));
	}

	@Test
	void coverageCountsAndFindsNearestMissing() {
		MapArea area = new MapArea("d", 0, 0, 40); // chunks -3..2 => 6x6
		Coverage c = new Coverage(area);
		assertEquals(36, c.total());
		assertTrue(c.mark(0, 0));
		assertFalse(c.mark(0, 0));
		assertFalse(c.mark(100, 100));
		assertEquals(1, c.loadedCount());
		assertArrayEquals(new int[]{0, -1}, c.nearestMissing(0, 0)); // closest by Euclidean distance in the first ring
		BitSet mask = new BitSet();
		for (int i = 0; i < 1024; i++) {
			mask.set(i);
		}
		c.markRegion(-1, -1, mask);
		c.markRegion(0, -1, mask);
		c.markRegion(-1, 0, mask);
		c.markRegion(0, 0, mask);
		assertTrue(c.complete());
		assertNull(c.nearestMissing(0, 0));
	}

	@Test
	void exportProducesAreaSizedImage() throws Exception {
		MapArea area = new MapArea("d", -10, 20, 30); // 61x61 px, chunks -3..1 x -1..3
		RegionStore store = new RegionStore(dir, 8);
		for (int cx = area.minChunkX(); cx <= area.maxChunkX(); cx++) {
			for (int cz = area.minChunkZ(); cz <= area.maxChunkZ(); cz++) {
				store.write(sample(cx, cz, cx == -1 ? 12 : 5, 64));
			}
		}
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ExportService.writePng(out, store, area, palette(), p -> { });
		BufferedImage img = ImageIO.read(new ByteArrayInputStream(out.toByteArray()));
		assertEquals(61, img.getWidth());
		assertEquals(61, img.getHeight());
		// block (-40, -10) is at pixel (0, 0): chunk -3 -> color 5, flat -> NORMAL(1); first row has no loaded north -> flat
		assertEquals(0xFF000000 | (5 << 16) | (1 << 8) | 0x7F, img.getRGB(0, 0));
		// block (-16, -4) (chunk -1) is water with even parity: depth 3 -> 0.3 -> HIGH(2)
		assertEquals(0xFF000000 | (12 << 16) | (2 << 8) | 0x7F, img.getRGB(-16 - area.minBlockX(), -4 - area.minBlockZ()));
		// block (-16, -5) has odd parity: 0.3 + 0.2 = 0.5 -> NORMAL(1)
		assertEquals(0xFF000000 | (12 << 16) | (1 << 8) | 0x7F, img.getRGB(-16 - area.minBlockX(), -5 - area.minBlockZ()));
	}

	@Test
	void tileRendererMarksMissingChunksTransparent() {
		RegionStore store = new RegionStore(dir, 8);
		store.write(sample(0, 0, 5, 64));
		int[] tile = TileRenderer.render(store, 0, 0, 0, palette());
		assertNotNull(tile);
		assertNotEquals(0, tile[0]);
		assertEquals(0, tile[16]); // chunk (1,0) not loaded
		int[] lod3 = TileRenderer.render(store, 0, 0, 3, palette());
		assertEquals(64 * 64, lod3.length);
		assertNotEquals(0, lod3[0]);
		assertEquals(0, lod3[2]);
		assertNull(TileRenderer.render(store, 3, 3, 0, palette()));
	}
}
