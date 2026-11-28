package dev.mapgenerator;

import static org.junit.jupiter.api.Assertions.*;

import dev.mapgenerator.area.MapArea;
import org.junit.jupiter.api.Test;

class MapAreaTest {
	@Test
	void originRadius1000() {
		MapArea a = new MapArea("minecraft:overworld", 0, 0, 1000);
		assertEquals(-1000, a.minBlockX());
		assertEquals(1000, a.maxBlockX());
		assertEquals(2001, a.sizeBlocks());
		assertEquals(-63, a.minChunkX()); // floorDiv(-1000, 16)
		assertEquals(62, a.maxChunkX()); // floorDiv(1000, 16)
		assertEquals(126, a.chunksX());
		assertEquals(126L * 126L, a.totalChunks());
	}

	@Test
	void negativeCenterUsesFloorDivision() {
		MapArea a = new MapArea("minecraft:overworld", -17, 5, 1);
		assertEquals(-18, a.minBlockX());
		assertEquals(-16, a.maxBlockX());
		assertEquals(-2, a.minChunkX());
		assertEquals(-1, a.maxChunkX());
		assertEquals(0, a.minChunkZ());
		assertEquals(0, a.maxChunkZ());
		assertTrue(a.containsChunk(-2, 0));
		assertFalse(a.containsChunk(0, 0));
		assertEquals(-1, a.minRegionX());
	}

	@Test
	void rejectsBadRadius() {
		assertThrows(IllegalArgumentException.class, () -> new MapArea("d", 0, 0, 0));
		assertThrows(IllegalArgumentException.class, () -> new MapArea("d", 0, 0, MapArea.MAX_RADIUS + 1));
	}
}
