package dev.mapgenerator.render;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/**
 * Streaming RGBA PNG encoder. Rows are written one at a time, so memory use is independent of image height.
 */
public final class PngWriter implements AutoCloseable {
	private static final byte[] SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
	private static final int IDAT_CHUNK_SIZE = 64 * 1024;

	private final OutputStream out;
	private final int width;
	private final int height;
	private final Deflater deflater;
	private final DeflaterOutputStream idat;
	private final byte[] rowBuffer;
	private int rowsWritten;
	private boolean finished;

	public PngWriter(OutputStream out, int width, int height, int compressionLevel) throws IOException {
		if (width <= 0 || height <= 0) {
			throw new IllegalArgumentException("invalid image size " + width + "x" + height);
		}
		this.out = out;
		this.width = width;
		this.height = height;
		this.rowBuffer = new byte[1 + width * 4];
		out.write(SIGNATURE);
		byte[] ihdr = new byte[13];
		putInt(ihdr, 0, width);
		putInt(ihdr, 4, height);
		ihdr[8] = 8; // bit depth
		ihdr[9] = 6; // color type RGBA
		ihdr[10] = 0; // compression
		ihdr[11] = 0; // filter
		ihdr[12] = 0; // interlace
		writeChunk(out, "IHDR", ihdr, ihdr.length);
		this.deflater = new Deflater(compressionLevel);
		this.idat = new DeflaterOutputStream(new IdatOutputStream(out), deflater, 64 * 1024);
	}

	/** Writes one row of {@code width} ARGB pixels. */
	public void writeRow(int[] argb) throws IOException {
		writeRow(argb, 0);
	}

	public void writeRow(int[] argb, int offset) throws IOException {
		if (rowsWritten >= height) {
			throw new IllegalStateException("all rows already written");
		}
		rowBuffer[0] = 0; // filter: none
		int p = 1;
		for (int i = 0; i < width; i++) {
			int c = argb[offset + i];
			rowBuffer[p++] = (byte) (c >>> 16);
			rowBuffer[p++] = (byte) (c >>> 8);
			rowBuffer[p++] = (byte) c;
			rowBuffer[p++] = (byte) (c >>> 24);
		}
		idat.write(rowBuffer);
		rowsWritten++;
	}

	public void finish() throws IOException {
		if (finished) {
			return;
		}
		if (rowsWritten != height) {
			throw new IllegalStateException("wrote " + rowsWritten + " of " + height + " rows");
		}
		idat.finish();
		idat.flush();
		writeChunk(out, "IEND", new byte[0], 0);
		out.flush();
		deflater.end();
		finished = true;
	}

	@Override
	public void close() throws IOException {
		if (!finished) {
			deflater.end();
		}
		out.close();
	}

	/** Encodes a whole image held in memory (used for tiles). */
	public static byte[] encode(int[] argb, int width, int height, int compressionLevel) {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(Math.max(1024, width * height / 2));
		try (PngWriter writer = new PngWriter(bytes, width, height, compressionLevel)) {
			for (int y = 0; y < height; y++) {
				writer.writeRow(argb, y * width);
			}
			writer.finish();
		} catch (IOException e) {
			throw new IllegalStateException("in-memory PNG encoding failed", e);
		}
		return bytes.toByteArray();
	}

	private static void writeChunk(OutputStream out, String type, byte[] data, int length) throws IOException {
		byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
		byte[] len = new byte[4];
		putInt(len, 0, length);
		out.write(len);
		out.write(typeBytes);
		out.write(data, 0, length);
		CRC32 crc = new CRC32();
		crc.update(typeBytes);
		crc.update(data, 0, length);
		byte[] crcBytes = new byte[4];
		putInt(crcBytes, 0, (int) crc.getValue());
		out.write(crcBytes);
	}

	private static void putInt(byte[] b, int off, int v) {
		b[off] = (byte) (v >>> 24);
		b[off + 1] = (byte) (v >>> 16);
		b[off + 2] = (byte) (v >>> 8);
		b[off + 3] = (byte) v;
	}

	/** Buffers compressed bytes and emits them as IDAT chunks. */
	private static final class IdatOutputStream extends OutputStream {
		private final OutputStream out;
		private final byte[] buffer = new byte[IDAT_CHUNK_SIZE];
		private int count;

		IdatOutputStream(OutputStream out) {
			this.out = out;
		}

		@Override
		public void write(int b) throws IOException {
			if (count == buffer.length) {
				flushChunk();
			}
			buffer[count++] = (byte) b;
		}

		@Override
		public void write(byte[] b, int off, int len) throws IOException {
			while (len > 0) {
				if (count == buffer.length) {
					flushChunk();
				}
				int n = Math.min(len, buffer.length - count);
				System.arraycopy(b, off, buffer, count, n);
				count += n;
				off += n;
				len -= n;
			}
		}

		@Override
		public void flush() throws IOException {
			flushChunk();
		}

		private void flushChunk() throws IOException {
			if (count > 0) {
				writeChunk(out, "IDAT", buffer, count);
				count = 0;
			}
		}

		@Override
		public void close() throws IOException {
			flushChunk();
		}
	}
}
