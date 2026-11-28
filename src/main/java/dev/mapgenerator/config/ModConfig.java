package dev.mapgenerator.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** {@code config/mapgenerator.json}. */
public final class ModConfig {
	private static final Logger LOGGER = LoggerFactory.getLogger("mapgenerator");
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	/** Preferred web server port; the next 10 ports are tried if it is busy. */
	public int port = 8188;
	public boolean hud = true;
	public int maxCachedRegions = 64;

	private transient Path file;

	public static ModConfig load() {
		Path file = FabricLoader.getInstance().getConfigDir().resolve("mapgenerator.json");
		ModConfig config = new ModConfig();
		if (Files.isRegularFile(file)) {
			try {
				ModConfig read = GSON.fromJson(Files.readString(file), ModConfig.class);
				if (read != null) {
					config = read;
				}
			} catch (IOException | JsonParseException e) {
				LOGGER.warn("Could not read {}; using defaults", file, e);
			}
		}
		config.file = file;
		config.port = Math.clamp(config.port, 1024, 65_000);
		config.maxCachedRegions = Math.clamp(config.maxCachedRegions, 8, 1024);
		config.save();
		return config;
	}

	public void save() {
		try {
			Files.createDirectories(file.getParent());
			Files.writeString(file, GSON.toJson(this));
		} catch (IOException e) {
			LOGGER.warn("Could not write {}", file, e);
		}
	}
}
