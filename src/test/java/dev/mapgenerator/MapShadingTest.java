package dev.mapgenerator;

import static dev.mapgenerator.render.MapShading.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class MapShadingTest {
	@Test
	void landFollowsVanillaThresholds() {
		// flat: d = +-0.2 -> NORMAL on both parities
		assertEquals(NORMAL, brightness(false, 64, 64, 0, 0, 0));
		assertEquals(NORMAL, brightness(false, 64, 64, 0, 1, 0));
		// one block higher than north: 0.8 - 0.2 evaluates to 0.6000000000000001 in doubles (> 0.6), as in vanilla
		assertEquals(HIGH, brightness(false, 65, 64, 0, 0, 0));
		assertEquals(HIGH, brightness(false, 65, 64, 0, 1, 0));
		// one block lower: -1.0 (even) and -0.6000000000000001 (odd) are both LOW, as in vanilla
		assertEquals(LOW, brightness(false, 63, 64, 0, 0, 0));
		assertEquals(LOW, brightness(false, 63, 64, 0, 1, 0));
		// two blocks of difference is always outside the NORMAL band
		assertEquals(HIGH, brightness(false, 66, 64, 0, 0, 0));
	}

	@Test
	void waterUsesDepth() {
		assertEquals(HIGH, brightness(true, 62, 0, 1, 0, 0)); // 0.1
		assertEquals(HIGH, brightness(true, 62, 0, 2, 1, 0)); // 0.2 + 0.2 = 0.4
		assertEquals(NORMAL, brightness(true, 62, 0, 5, 0, 0)); // 0.5
		assertEquals(LOW, brightness(true, 62, 0, 10, 0, 0)); // 1.0
	}
}
