package dev.mapgenerator.web;

import com.sun.net.httpserver.HttpServer;
import dev.mapgenerator.MapController;
import dev.mapgenerator.MapGeneratorClient;
import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Embedded HTTP server bound to the loopback interface only. */
public final class WebServer {
	private static final String HOST = "127.0.0.1";

	private final MapController controller;
	private HttpServer server;
	private ExecutorService executor;
	private int port = -1;

	public WebServer(MapController controller) {
		this.controller = controller;
	}

	/** Binds to {@code preferredPort} or one of the next 10 ports. */
	public boolean start(int preferredPort) {
		InetAddress loopback;
		try {
			loopback = InetAddress.getByName(HOST);
		} catch (IOException e) {
			return false;
		}
		for (int p = preferredPort; p <= preferredPort + 10; p++) {
			try {
				server = HttpServer.create(new InetSocketAddress(loopback, p), 0);
				port = p;
				break;
			} catch (BindException e) {
				// port busy, try the next one
			} catch (IOException e) {
				MapGeneratorClient.LOGGER.error("MapGenerator web server failed to start", e);
				return false;
			}
		}
		if (server == null) {
			return false;
		}
		executor = Executors.newVirtualThreadPerTaskExecutor();
		server.setExecutor(executor);
		server.createContext("/", new ApiHandler(controller, this));
		server.start();
		MapGeneratorClient.LOGGER.info("MapGenerator web viewer running at {}", url());
		return true;
	}

	public boolean running() {
		return server != null;
	}

	public int port() {
		return port;
	}

	public String url() {
		return "http://" + HOST + ":" + port + "/";
	}

	public void stop() {
		if (server != null) {
			server.stop(0);
			server = null;
		}
		if (executor != null) {
			executor.shutdownNow();
		}
	}
}
