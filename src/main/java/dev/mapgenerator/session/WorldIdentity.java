package dev.mapgenerator.session;

import java.nio.file.Path;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Stable identifier for the world being mapped: the save folder in singleplayer, the server address in
 * multiplayer, or the realm name on Realms.
 */
public record WorldIdentity(String id, String label, boolean singleplayer) {
	public static WorldIdentity of(Minecraft client) {
		IntegratedServer server = client.getSingleplayerServer();
		if (server != null) {
			Path root = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
			String folder = root.getFileName() != null ? root.getFileName().toString() : "world";
			return new WorldIdentity("sp_" + sanitize(folder), folder, true);
		}
		ServerData data = client.getCurrentServer();
		if (data != null) {
			if (data.isRealm()) {
				return new WorldIdentity("realms_" + sanitize(data.name), data.name, false);
			}
			return new WorldIdentity("mp_" + sanitize(data.ip), data.ip, false);
		}
		return new WorldIdentity("unknown", "unknown", false);
	}

	public static String sanitize(String s) {
		String cleaned = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "_");
		cleaned = cleaned.replaceAll("^[.]+", "_");
		return cleaned.isEmpty() ? "_" : cleaned;
	}
}
