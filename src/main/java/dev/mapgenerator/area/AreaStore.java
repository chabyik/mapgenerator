package dev.mapgenerator.area;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Persists the active area of a world as {@code area.json}. */
public final class AreaStore {
	private static final Logger LOGGER = LoggerFactory.getLogger("mapgenerator");
	private static final Gson GSON = new Gson();

	private AreaStore() {
	}

	public static MapArea load(Path worldDir) {
		Path file = worldDir.resolve("area.json");
		if (!Files.isRegularFile(file)) {
			return null;
		}
		try {
			return GSON.fromJson(Files.readString(file), MapArea.class);
		} catch (IOException | JsonParseException | IllegalArgumentException e) {
			LOGGER.warn("Ignoring invalid {}", file, e);
			return null;
		}
	}

	public static void save(Path worldDir, MapArea area) {
		Path file = worldDir.resolve("area.json");
		try {
			Files.createDirectories(worldDir);
			if (area == null) {
				Files.deleteIfExists(file);
			} else {
				Files.writeString(file, GSON.toJson(area));
			}
		} catch (IOException e) {
			LOGGER.warn("Could not write {}", file, e);
		}
	}
}
