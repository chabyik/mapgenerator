package dev.mapgenerator.web;

import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Server-Sent Events fan-out. Each connected browser gets its own bounded queue. */
public final class EventBroadcaster {
	private static final String PING = ": ping\n\n";

	private static final class Client {
		final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>(2048);
		volatile boolean dead;
	}

	private final Set<Client> clients = ConcurrentHashMap.newKeySet();
	private volatile boolean running = true;

	public void broadcast(String event, String data) {
		if (clients.isEmpty()) {
			return;
		}
		String msg = "event: " + event + "\ndata: " + data + "\n\n";
		for (Client c : clients) {
			if (!c.queue.offer(msg)) {
				c.dead = true; // too slow to keep up; it will reconnect and resync from /api/state
			}
		}
	}

	/** Blocks for the lifetime of the connection. */
	public void serve(HttpExchange exchange, String initialState) throws IOException {
		exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
		exchange.getResponseHeaders().set("Cache-Control", "no-store");
		exchange.sendResponseHeaders(200, 0);
		Client client = new Client();
		clients.add(client);
		try (OutputStream out = exchange.getResponseBody()) {
			write(out, "retry: 2000\nevent: state\ndata: " + initialState + "\n\n");
			while (running && !client.dead) {
				String msg = client.queue.poll(15, TimeUnit.SECONDS);
				write(out, msg == null ? PING : msg);
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (IOException e) {
			// browser went away
		} finally {
			clients.remove(client);
		}
	}

	private static void write(OutputStream out, String s) throws IOException {
		out.write(s.getBytes(StandardCharsets.UTF_8));
		out.flush();
	}

	public void shutdown() {
		running = false;
		for (Client c : clients) {
			c.dead = true;
			c.queue.offer(PING);
		}
	}
}
