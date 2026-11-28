package dev.mapgenerator.web;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import dev.mapgenerator.MapController;
import dev.mapgenerator.MapGenException;
import dev.mapgenerator.MapGeneratorClient;
import dev.mapgenerator.export.ExportService;
import dev.mapgenerator.render.TileRenderer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.client.Minecraft;

/** Routes requests for the web viewer and its JSON/PNG API. */
final class ApiHandler implements HttpHandler {
	private static final Pattern TILE = Pattern.compile("^/api/tile/(-?\\d{1,7})/(-?\\d{1,7})\\.png$");
	private static final Pattern EXPORT_FILE = Pattern.compile("^/api/export/([0-9a-f-]{36})/file$");
	private static final Map<String, String> STATIC = Map.of(
			"/", "index.html",
			"/index.html", "index.html",
			"/app.js", "app.js",
			"/style.css", "style.css");
	private static final Map<String, String> TYPES = Map.of(
			"html", "text/html; charset=utf-8",
			"js", "text/javascript; charset=utf-8",
			"css", "text/css; charset=utf-8");

	private final MapController controller;
	private final WebServer server;

	ApiHandler(MapController controller, WebServer server) {
		this.controller = controller;
		this.server = server;
	}

	@Override
	public void handle(HttpExchange ex) throws IOException {
		// Not try-with-resources: that would close the exchange before the catch blocks could send an error.
		try {
			if (!hostAllowed(ex)) {
				sendText(ex, 403, "Forbidden");
				return;
			}
			route(ex);
		} catch (MapGenException e) {
			trySendError(ex, e.httpStatus(), e.code(), e.getMessage());
		} catch (Exception e) {
			MapGeneratorClient.LOGGER.error("MapGenerator web request failed: {} {}", ex.getRequestMethod(), ex.getRequestURI(), e);
			trySendError(ex, 500, "internal", String.valueOf(e.getMessage()));
		} finally {
			ex.close();
		}
	}

	/** Sends an error unless a response was already started (e.g. the client disconnected mid-download). */
	private static void trySendError(HttpExchange ex, int status, String code, String message) {
		if (ex.getResponseCode() != -1) {
			return;
		}
		try {
			sendError(ex, status, code, message);
		} catch (IOException ignored) {
			// client is gone
		}
	}

	private void route(HttpExchange ex) throws Exception {
		String method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
		String path = ex.getRequestURI().getPath();

		if (method.equals("GET") && STATIC.containsKey(path)) {
			serveStatic(ex, STATIC.get(path));
			return;
		}
		if (method.equals("GET") && path.equals("/api/state")) {
			sendJson(ex, 200, controller.stateJson());
			return;
		}
		if (method.equals("GET") && path.equals("/api/events")) {
			controller.events().serve(ex, controller.stateJson().toString());
			return;
		}
		Matcher tile = TILE.matcher(path);
		if (method.equals("GET") && tile.matches()) {
			int lod = Math.clamp(queryInt(ex, "lod", 0), 0, TileRenderer.MAX_LOD);
			byte[] png = controller.tilePng(Integer.parseInt(tile.group(1)), Integer.parseInt(tile.group(2)), lod);
			if (png == null) {
				sendText(ex, 404, "no data");
			} else {
				sendBytes(ex, 200, "image/png", png);
			}
			return;
		}
		if (method.equals("GET") && path.equals("/api/coverage.png")) {
			byte[] png = controller.coveragePng();
			if (png == null) {
				sendText(ex, 404, "no area");
			} else {
				sendBytes(ex, 200, "image/png", png);
			}
			return;
		}
		if (path.equals("/api/area") && method.equals("POST")) {
			requireSameOrigin(ex, true);
			JsonObject body = readJson(ex);
			int radius = intField(body, "radius", true);
			Integer cx = optionalInt(body, "centerX");
			Integer cz = optionalInt(body, "centerZ");
			onClientThread(() -> controller.setArea(radius, cx, cz));
			sendJson(ex, 200, controller.stateJson());
			return;
		}
		if (path.equals("/api/area") && method.equals("DELETE")) {
			requireSameOrigin(ex, false);
			onClientThread(() -> {
				controller.clearArea();
				return null;
			});
			sendJson(ex, 200, controller.stateJson());
			return;
		}
		if (path.equals("/api/export") && method.equals("POST")) {
			requireSameOrigin(ex, true);
			ExportService.Job job = controller.startExport();
			JsonObject json = new JsonObject();
			json.addProperty("id", job.id());
			sendJson(ex, 202, json);
			return;
		}
		Matcher exportFile = EXPORT_FILE.matcher(path);
		if (method.equals("GET") && exportFile.matches()) {
			ExportService.Job job = controller.exportJob(exportFile.group(1));
			if (job == null || job.state() != ExportService.State.DONE || !Files.isRegularFile(job.file())) {
				sendText(ex, 404, "export not found");
				return;
			}
			sendFile(ex, job.file());
			return;
		}
		sendText(ex, 404, "Not found");
	}

	// ---- security ----------------------------------------------------------------------------------------------

	/** Rejects requests whose Host header is not this loopback server (DNS rebinding protection). */
	private boolean hostAllowed(HttpExchange ex) {
		String host = ex.getRequestHeaders().getFirst("Host");
		if (host == null) {
			return false;
		}
		host = host.toLowerCase(Locale.ROOT);
		int port = server.port();
		return host.equals("127.0.0.1:" + port) || host.equals("localhost:" + port);
	}

	/** State-changing requests must come from our own page (browsers always send Origin on these). */
	private void requireSameOrigin(HttpExchange ex, boolean requireJson) {
		String origin = ex.getRequestHeaders().getFirst("Origin");
		int port = server.port();
		if (origin != null && !origin.equals("http://127.0.0.1:" + port) && !origin.equals("http://localhost:" + port)) {
			throw new MapGenException("forbidden", 403, "Cross-origin request rejected");
		}
		if (requireJson) {
			String type = ex.getRequestHeaders().getFirst("Content-Type");
			if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("application/json")) {
				throw new MapGenException("bad_request", 415, "Content-Type must be application/json");
			}
		}
	}

	// ---- helpers -----------------------------------------------------------------------------------------------

	private interface ClientTask<T> {
		T run();
	}

	private static <T> T onClientThread(ClientTask<T> task) throws Exception {
		try {
			return Minecraft.getInstance().submit(task::run).get(10, TimeUnit.SECONDS);
		} catch (ExecutionException e) {
			Throwable cause = e.getCause();
			if (cause instanceof MapGenException mge) {
				throw mge;
			}
			throw new IllegalStateException(cause);
		} catch (TimeoutException e) {
			throw new MapGenException("timeout", 503, "The game did not respond in time");
		}
	}

	private static JsonObject readJson(HttpExchange ex) throws IOException {
		byte[] body;
		try (InputStream in = ex.getRequestBody()) {
			body = in.readNBytes(64 * 1024);
		}
		try {
			JsonElement el = JsonParser.parseString(new String(body, StandardCharsets.UTF_8));
			if (!el.isJsonObject()) {
				throw new MapGenException("bad_request", 400, "Expected a JSON object");
			}
			return el.getAsJsonObject();
		} catch (JsonParseException e) {
			throw new MapGenException("bad_request", 400, "Invalid JSON");
		}
	}

	private static int intField(JsonObject body, String name, boolean required) {
		Integer v = optionalInt(body, name);
		if (v == null && required) {
			throw new MapGenException("bad_request", 400, "Missing field: " + name);
		}
		return v == null ? 0 : v;
	}

	private static Integer optionalInt(JsonObject body, String name) {
		JsonElement el = body.get(name);
		if (el == null || el.isJsonNull()) {
			return null;
		}
		if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString() && el.getAsString().isBlank()) {
			return null;
		}
		try {
			double d = el.getAsDouble();
			if (d != Math.rint(d) || Math.abs(d) > Integer.MAX_VALUE) {
				throw new NumberFormatException();
			}
			return (int) d;
		} catch (RuntimeException e) {
			throw new MapGenException("bad_request", 400, "Field must be an integer: " + name);
		}
	}

	private static int queryInt(HttpExchange ex, String name, int def) {
		String q = ex.getRequestURI().getRawQuery();
		if (q == null) {
			return def;
		}
		for (String part : q.split("&")) {
			int eq = part.indexOf('=');
			if (eq > 0 && part.substring(0, eq).equals(name)) {
				try {
					return Integer.parseInt(part.substring(eq + 1));
				} catch (NumberFormatException e) {
					return def;
				}
			}
		}
		return def;
	}

	private static void serveStatic(HttpExchange ex, String name) throws IOException {
		Optional<Path> file = FabricLoader.getInstance().getModContainer(MapGeneratorClient.MOD_ID)
				.flatMap((ModContainer c) -> c.findPath("assets/mapgenerator/web/" + name));
		if (file.isEmpty()) {
			sendText(ex, 404, "Not found");
			return;
		}
		String ext = name.substring(name.lastIndexOf('.') + 1);
		ex.getResponseHeaders().set("Cache-Control", "no-cache");
		sendBytes(ex, 200, TYPES.getOrDefault(ext, "application/octet-stream"), Files.readAllBytes(file.get()));
	}

	private static void sendFile(HttpExchange ex, Path file) throws IOException {
		String name = file.getFileName().toString().replace("\"", "");
		ex.getResponseHeaders().set("Content-Type", "image/png");
		ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + name + "\"");
		ex.sendResponseHeaders(200, Files.size(file));
		try (OutputStream out = ex.getResponseBody()) {
			Files.copy(file, out);
		}
	}

	private static void sendJson(HttpExchange ex, int status, JsonElement json) throws IOException {
		sendBytes(ex, status, "application/json; charset=utf-8", json.toString().getBytes(StandardCharsets.UTF_8));
	}

	private static void sendError(HttpExchange ex, int status, String code, String message) throws IOException {
		JsonObject json = new JsonObject();
		json.addProperty("error", code);
		json.addProperty("message", message);
		sendJson(ex, status, json);
	}

	private static void sendText(HttpExchange ex, int status, String text) throws IOException {
		sendBytes(ex, status, "text/plain; charset=utf-8", text.getBytes(StandardCharsets.UTF_8));
	}

	private static void sendBytes(HttpExchange ex, int status, String type, byte[] bytes) throws IOException {
		ex.getResponseHeaders().set("Content-Type", type);
		ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
		if (!ex.getResponseHeaders().containsKey("Cache-Control")) {
			ex.getResponseHeaders().set("Cache-Control", "no-store");
		}
		ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
		if (bytes.length > 0) {
			try (OutputStream out = ex.getResponseBody()) {
				out.write(bytes);
			}
		}
	}
}
