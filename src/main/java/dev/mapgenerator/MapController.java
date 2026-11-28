package dev.mapgenerator;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mapgenerator.area.MapArea;
import dev.mapgenerator.capture.ChunkSample;
import dev.mapgenerator.capture.ColumnSampler;
import dev.mapgenerator.config.ModConfig;
import dev.mapgenerator.export.ExportService;
import dev.mapgenerator.render.CoverageRenderer;
import dev.mapgenerator.render.Palette;
import dev.mapgenerator.session.MapSession;
import dev.mapgenerator.session.WorldIdentity;
import dev.mapgenerator.store.Coverage;
import dev.mapgenerator.web.EventBroadcaster;
import dev.mapgenerator.web.WebServer;
import java.nio.file.Path;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.material.MapColor;

/** Ties game events, the capture pipeline, the web server and exports together. */
public final class MapController implements MapSession.Listener {
	private static final MapController INSTANCE = new MapController();
	private static final int BACKFILL_RADIUS = 40;

	private ModConfig config;
	private Path rootDir;
	private Palette palette;
	private final EventBroadcaster events = new EventBroadcaster();
	private WebServer web;
	private ExportService export;
	private volatile MapSession session;
	private int tickCounter;
	private MapSession.PlayerPos lastSentPlayer;

	private MapController() {
	}

	public static MapController get() {
		return INSTANCE;
	}

	public void init() {
		config = ModConfig.load();
		rootDir = FabricLoader.getInstance().getGameDir().resolve("mapgenerator");
		export = new ExportService(rootDir.resolve("exports"), job -> events.broadcast("export", jobJson(job).toString()));
	}

	public ModConfig config() {
		return config;
	}

	public Palette palette() {
		return palette;
	}

	public EventBroadcaster events() {
		return events;
	}

	public MapSession session() {
		return session;
	}

	/** URL of the web viewer, or {@code null} if the server is not running. */
	public String webUrl() {
		return web != null && web.running() ? web.url() : null;
	}

	// ---- lifecycle -------------------------------------------------------------------------------------------

	public void onClientStarted() {
		palette = buildPalette();
		try {
			web = new WebServer(this);
			if (!web.start(config.port)) {
				MapGeneratorClient.LOGGER.error("MapGenerator web server could not bind to ports {}-{}", config.port, config.port + 10);
			}
		} catch (LinkageError e) {
			// the jdk.httpserver module is missing from this Java runtime
			web = null;
			MapGeneratorClient.LOGGER.error("MapGenerator web server is unavailable: the Java runtime lacks jdk.httpserver", e);
		}
	}

	public void onClientStopping() {
		closeSession();
		if (web != null) {
			web.stop();
		}
		events.shutdown();
		export.close();
	}

	public void onJoin(Minecraft client) {
		closeSession();
		WorldIdentity world = WorldIdentity.of(client);
		session = new MapSession(world, rootDir, config.maxCachedRegions, this);
		MapGeneratorClient.LOGGER.info("MapGenerator session started for {}", world.id());
		broadcastState();
		LocalPlayer player = client.player;
		if (player != null) {
			player.sendSystemMessage(Messages.welcome(webUrl(), session.area()));
		}
	}

	public void onDisconnect() {
		closeSession();
		broadcastState();
	}

	private void closeSession() {
		MapSession s = session;
		session = null;
		lastSentPlayer = null;
		if (s != null) {
			s.close();
			MapGeneratorClient.LOGGER.info("MapGenerator session closed for {}", s.world().id());
		}
	}

	// ---- capture ---------------------------------------------------------------------------------------------

	public void onChunkLoad(ClientLevel level, LevelChunk chunk) {
		MapSession s = session;
		if (s == null || chunk == null) {
			return;
		}
		ChunkPos pos = chunk.getPos();
		String dimension = dimensionId(level);
		if (s.wants(dimension, pos.x(), pos.z())) {
			s.submit(dimension, ColumnSampler.sample(level, chunk));
		}
	}

	/** Captures chunks the client already holds; they will not fire a load event again. */
	private void backfill(MapSession s, ClientLevel level, LocalPlayer player, MapArea area) {
		ChunkPos center = player.chunkPosition();
		int minX = Math.max(area.minChunkX(), center.x() - BACKFILL_RADIUS);
		int maxX = Math.min(area.maxChunkX(), center.x() + BACKFILL_RADIUS);
		int minZ = Math.max(area.minChunkZ(), center.z() - BACKFILL_RADIUS);
		int maxZ = Math.min(area.maxChunkZ(), center.z() + BACKFILL_RADIUS);
		String dimension = dimensionId(level);
		for (int cz = minZ; cz <= maxZ; cz++) {
			for (int cx = minX; cx <= maxX; cx++) {
				LevelChunk chunk = level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
				if (chunk != null && !chunk.isEmpty()) {
					ChunkSample sample = ColumnSampler.sample(level, chunk);
					s.submit(dimension, sample);
				}
			}
		}
	}

	public void onTick(Minecraft client) {
		MapSession s = session;
		if (s == null || client.player == null || client.level == null || ++tickCounter % 5 != 0) {
			return;
		}
		LocalPlayer p = client.player;
		MapSession.PlayerPos pos = new MapSession.PlayerPos(dimensionId(client.level), p.getX(), p.getZ(), p.getYRot());
		s.updatePlayer(pos);
		MapSession.PlayerPos last = lastSentPlayer;
		if (last == null || !last.dimension().equals(pos.dimension()) || Math.abs(last.x() - pos.x()) > 0.5
				|| Math.abs(last.z() - pos.z()) > 0.5 || Math.abs(last.yaw() - pos.yaw()) > 5) {
			lastSentPlayer = pos;
			events.broadcast("player", playerJson(pos).toString());
		}
	}

	// ---- area ------------------------------------------------------------------------------------------------

	/** Sets the area. Must run on the client thread. A {@code null} center means the player's position. */
	public MapArea setArea(int radius, Integer centerX, Integer centerZ) {
		MapSession s = requireSession();
		Minecraft client = Minecraft.getInstance();
		LocalPlayer player = client.player;
		ClientLevel level = client.level;
		if (player == null || level == null) {
			throw new MapGenException("not_in_world", 409, "Join a world first");
		}
		if (radius < 1 || radius > MapArea.MAX_RADIUS) {
			throw new MapGenException("bad_radius", 400, "Radius must be between 1 and " + MapArea.MAX_RADIUS);
		}
		int cx = centerX != null ? centerX : player.blockPosition().getX();
		int cz = centerZ != null ? centerZ : player.blockPosition().getZ();
		if (Math.abs((long) cx) + radius > 30_000_000L || Math.abs((long) cz) + radius > 30_000_000L) {
			throw new MapGenException("out_of_world", 400, "Area extends beyond the world border");
		}
		MapArea area = new MapArea(dimensionId(level), cx, cz, radius);
		s.setArea(area);
		backfill(s, level, player, area);
		broadcastState();
		return area;
	}

	/** Must run on the client thread. */
	public void clearArea() {
		requireSession().setArea(null);
		broadcastState();
	}

	// ---- web-facing ------------------------------------------------------------------------------------------

	public byte[] tilePng(int rx, int rz, int lod) {
		MapSession s = session;
		return s == null ? null : s.tilePng(rx, rz, lod, palette);
	}

	public byte[] coveragePng() {
		MapSession s = session;
		Coverage c = s == null ? null : s.coverage();
		return c == null ? null : CoverageRenderer.png(c);
	}

	public ExportService.Job startExport() {
		MapSession s = requireSession();
		MapArea area = s.area();
		Coverage c = s.coverage();
		if (area == null || c == null) {
			throw new MapGenException("no_area", 409, "Set an area first");
		}
		if (!c.complete()) {
			throw new MapGenException("incomplete", 409, "Not every chunk in the area has been loaded yet");
		}
		s.flush();
		ExportService.Job job = export.start(s.store(area.dimension()), area, palette, s.world().id());
		if (job == null) {
			throw new MapGenException("export_running", 409, "An export is already running");
		}
		return job;
	}

	public ExportService.Job exportJob(String id) {
		return export.find(id);
	}

	private MapSession requireSession() {
		MapSession s = session;
		if (s == null) {
			throw new MapGenException("not_in_world", 409, "Join a world first");
		}
		return s;
	}

	// ---- session listener (worker thread) --------------------------------------------------------------------

	@Override
	public void onUpdate(MapSession s, List<long[]> tiles) {
		if (s != session) {
			return;
		}
		JsonObject json = new JsonObject();
		JsonArray arr = new JsonArray();
		for (long[] t : tiles) {
			JsonArray tile = new JsonArray();
			tile.add(t[0]);
			tile.add(t[1]);
			tile.add(t[2]);
			arr.add(tile);
		}
		json.add("tiles", arr);
		json.add("progress", progressJson(s));
		events.broadcast("update", json.toString());
	}

	@Override
	public void onStateChanged(MapSession s) {
		if (s == session) {
			broadcastState();
		}
	}

	public void broadcastState() {
		events.broadcast("state", stateJson().toString());
	}

	// ---- JSON ------------------------------------------------------------------------------------------------

	public JsonObject stateJson() {
		JsonObject json = new JsonObject();
		MapSession s = session;
		json.addProperty("connected", s != null);
		json.addProperty("url", webUrl());
		if (s != null) {
			JsonObject world = new JsonObject();
			world.addProperty("id", s.world().id());
			world.addProperty("label", s.world().label());
			world.addProperty("singleplayer", s.world().singleplayer());
			json.add("world", world);
			MapSession.PlayerPos p = s.player();
			if (p != null) {
				json.add("player", playerJson(p));
			}
			MapArea area = s.area();
			if (area != null) {
				json.add("area", areaJson(area));
			}
			json.add("progress", progressJson(s));
		}
		ExportService.Job job = export.current();
		if (job != null) {
			json.add("export", jobJson(job));
		}
		return json;
	}

	private static JsonObject areaJson(MapArea a) {
		JsonObject json = new JsonObject();
		json.addProperty("dimension", a.dimension());
		json.addProperty("centerX", a.centerX());
		json.addProperty("centerZ", a.centerZ());
		json.addProperty("radius", a.radius());
		json.addProperty("minX", a.minBlockX());
		json.addProperty("maxX", a.maxBlockX());
		json.addProperty("minZ", a.minBlockZ());
		json.addProperty("maxZ", a.maxBlockZ());
		json.addProperty("minChunkX", a.minChunkX());
		json.addProperty("maxChunkX", a.maxChunkX());
		json.addProperty("minChunkZ", a.minChunkZ());
		json.addProperty("maxChunkZ", a.maxChunkZ());
		json.addProperty("size", a.sizeBlocks());
		return json;
	}

	private static JsonObject progressJson(MapSession s) {
		JsonObject json = new JsonObject();
		Coverage c = s.coverage();
		MapArea area = s.area();
		boolean ready = c != null && area != null && c.area().equals(area);
		json.addProperty("loaded", ready ? c.loadedCount() : 0);
		json.addProperty("total", area != null ? area.totalChunks() : 0);
		json.addProperty("ready", ready);
		json.addProperty("complete", ready && c.complete());
		int[] nearest = s.nearestMissing();
		if (ready && !c.complete() && nearest != null) {
			JsonArray n = new JsonArray();
			n.add(nearest[0]);
			n.add(nearest[1]);
			json.add("nearestMissing", n);
		}
		return json;
	}

	private static JsonObject playerJson(MapSession.PlayerPos p) {
		JsonObject json = new JsonObject();
		json.addProperty("dimension", p.dimension());
		json.addProperty("x", Math.round(p.x() * 10) / 10.0);
		json.addProperty("z", Math.round(p.z() * 10) / 10.0);
		json.addProperty("yaw", Math.round(p.yaw()));
		return json;
	}

	private static JsonObject jobJson(ExportService.Job job) {
		JsonObject json = new JsonObject();
		json.addProperty("id", job.id());
		json.addProperty("state", job.state().name().toLowerCase(java.util.Locale.ROOT));
		json.addProperty("progress", job.progress());
		json.addProperty("file", job.file().toAbsolutePath().toString());
		json.addProperty("fileName", job.file().getFileName().toString());
		if (job.error() != null) {
			json.addProperty("error", job.error());
		}
		return json;
	}

	// ---- helpers ---------------------------------------------------------------------------------------------

	public static String dimensionId(Level level) {
		return level.dimension().identifier().toString();
	}

	private static Palette buildPalette() {
		int[] argb = new int[256];
		for (int i = 0; i < 256; i++) {
			try {
				argb[i] = MapColor.getColorFromPackedId(i);
			} catch (RuntimeException e) {
				argb[i] = 0;
			}
		}
		return new Palette(argb, MapColor.WATER.id);
	}

	static Component text(String key, Object... args) {
		return Component.translatable(key, args);
	}
}
