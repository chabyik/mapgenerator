package dev.mapgenerator.store;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.BitSet;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * On-disk region format: header (magic, format, rx, rz, 128-byte chunk mask) followed by a Deflate stream of
 * color ids, heights and water depths. The mask is uncompressed so coverage can be read cheaply.
 */
public final class RegionFile {
	private static final int MAGIC = 0x4D475231; // "MGR1"
	private static final int FORMAT = 1;
	private static final int MASK_BYTES = MapRegion.CHUNKS * MapRegion.CHUNKS / 8;

	private RegionFile() {
	}

	public static Path path(Path dir, int rx, int rz) {
		return dir.resolve("r." + rx + "." + rz + ".mgr");
	}

	public static void write(Path file, MapRegion region) throws IOException {
		Files.createDirectories(file.getParent());
		Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
		try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
			out.writeInt(MAGIC);
			out.writeInt(FORMAT);
			out.writeInt(region.rx);
			out.writeInt(region.rz);
			out.write(toFixedBytes(region.chunkMask));
			Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION);
			try {
				DataOutputStream body = new DataOutputStream(new DeflaterOutputStream(nonClosing(out), deflater, 64 * 1024));
				body.write(region.colorIds);
				byte[] heightBytes = new byte[MapRegion.COLUMNS * 2];
				for (int i = 0; i < MapRegion.COLUMNS; i++) {
					short h = region.heights[i];
					heightBytes[i * 2] = (byte) (h >>> 8);
					heightBytes[i * 2 + 1] = (byte) h;
				}
				body.write(heightBytes);
				body.write(region.waterDepth);
				body.close();
			} finally {
				deflater.end();
			}
		}
		try {
			Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	public static MapRegion read(Path file) throws IOException {
		try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
			int[] header = readHeader(in, file);
			byte[] mask = new byte[MASK_BYTES];
			in.readFully(mask);
			Inflater inflater = new Inflater();
			try {
				DataInputStream body = new DataInputStream(new InflaterInputStream(in, inflater, 64 * 1024));
				byte[] colorIds = new byte[MapRegion.COLUMNS];
				body.readFully(colorIds);
				byte[] heightBytes = new byte[MapRegion.COLUMNS * 2];
				body.readFully(heightBytes);
				short[] heights = new short[MapRegion.COLUMNS];
				for (int i = 0; i < MapRegion.COLUMNS; i++) {
					heights[i] = (short) (((heightBytes[i * 2] & 0xFF) << 8) | (heightBytes[i * 2 + 1] & 0xFF));
				}
				byte[] depth = new byte[MapRegion.COLUMNS];
				body.readFully(depth);
				return new MapRegion(header[0], header[1], colorIds, heights, depth, BitSet.valueOf(mask));
			} finally {
				inflater.end();
			}
		}
	}

	/** Reads only the chunk mask (fast path for coverage). */
	public static BitSet readMask(Path file) throws IOException {
		try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file), 256))) {
			readHeader(in, file);
			byte[] mask = new byte[MASK_BYTES];
			in.readFully(mask);
			return BitSet.valueOf(mask);
		}
	}

	private static int[] readHeader(DataInputStream in, Path file) throws IOException {
		if (in.readInt() != MAGIC) {
			throw new IOException("not a MapGenerator region file: " + file);
		}
		int format = in.readInt();
		if (format != FORMAT) {
			throw new IOException("unsupported region format " + format + ": " + file);
		}
		return new int[]{in.readInt(), in.readInt()};
	}

	private static byte[] toFixedBytes(BitSet mask) {
		byte[] fixed = new byte[MASK_BYTES];
		byte[] raw = mask.toByteArray();
		System.arraycopy(raw, 0, fixed, 0, Math.min(raw.length, MASK_BYTES));
		return fixed;
	}

	private static OutputStream nonClosing(OutputStream out) {
		return new OutputStream() {
			@Override
			public void write(int b) throws IOException {
				out.write(b);
			}

			@Override
			public void write(byte[] b, int off, int len) throws IOException {
				out.write(b, off, len);
			}

			@Override
			public void flush() throws IOException {
				out.flush();
			}

			@Override
			public void close() throws IOException {
				out.flush();
			}
		};
	}
}
