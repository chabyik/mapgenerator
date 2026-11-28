package dev.mapgenerator;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.mapgenerator.render.PngWriter;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class PngWriterTest {
	@Test
	void roundTripsThroughImageIo() throws Exception {
		int w = 300, h = 7;
		int[] px = new int[w * h];
		for (int i = 0; i < px.length; i++) {
			px[i] = (i % 5 == 0) ? 0 : (0xFF000000 | (i * 2654435761L > 0 ? (int) (i * 2654435761L) & 0xFFFFFF : 0x123456));
		}
		byte[] png = PngWriter.encode(px, w, h, 6);
		BufferedImage img = ImageIO.read(new ByteArrayInputStream(png));
		assertEquals(w, img.getWidth());
		assertEquals(h, img.getHeight());
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				int expected = px[y * w + x];
				int actual = img.getRGB(x, y);
				if ((expected >>> 24) == 0) {
					assertEquals(0, actual >>> 24, "alpha at " + x + "," + y);
				} else {
					assertEquals(expected, actual, "pixel at " + x + "," + y);
				}
			}
		}
	}

	@Test
	void largeImageSpansManyIdatChunks() throws Exception {
		int w = 1024, h = 512;
		int[] px = new int[w * h];
		java.util.Random r = new java.util.Random(1);
		for (int i = 0; i < px.length; i++) {
			px[i] = 0xFF000000 | r.nextInt(0x1000000);
		}
		BufferedImage img = ImageIO.read(new ByteArrayInputStream(PngWriter.encode(px, w, h, 1)));
		assertEquals(px[w * h - 1], img.getRGB(w - 1, h - 1));
		assertEquals(px[12345], img.getRGB(12345 % w, 12345 / w));
	}
}
