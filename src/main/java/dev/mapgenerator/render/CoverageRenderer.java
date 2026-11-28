package dev.mapgenerator.render;

import dev.mapgenerator.store.Coverage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.BitSet;

/** 1 pixel per chunk of the area: transparent if captured, translucent red if still missing. */
public final class CoverageRenderer {
	private static final int MISSING = 0xA0FF3B30;

	private CoverageRenderer() {
	}

	public static byte[] png(Coverage coverage) {
		BitSet bits = coverage.snapshot();
		int w = coverage.chunksX();
		int h = coverage.chunksZ();
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(1024);
		try (PngWriter png = new PngWriter(bytes, w, h, 6)) {
			int[] row = new int[w];
			for (int z = 0; z < h; z++) {
				int base = z * w;
				for (int x = 0; x < w; x++) {
					row[x] = bits.get(base + x) ? 0 : MISSING;
				}
				png.writeRow(row);
			}
			png.finish();
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
		return bytes.toByteArray();
	}
}
