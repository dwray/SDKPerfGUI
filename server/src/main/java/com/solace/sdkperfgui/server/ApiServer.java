package com.solace.sdkperfgui.server;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.solace.sdkperfgui.server.ClientManager.InvalidRequest;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * JSON API for the web interface. It starts processes, so it listens on this machine only, and every
 * request needs the token issued for this session: other websites open in the browser do not have it.
 */
final class ApiServer {
	private static final long EVENT_INTERVAL_MS = 500;
	private static final Map<String, String> TYPES = Map.of(
			"html", "text/html; charset=utf-8", "js", "text/javascript; charset=utf-8",
			"css", "text/css; charset=utf-8", "svg", "image/svg+xml", "ttf", "font/ttf", "woff2", "font/woff2", "webp", "image/webp");

	private final ObjectMapper json = new ObjectMapper();
	private final ClientManager manager;
	private final HttpServer http;
	private final QueueDepths depths;
	private final ExecutorService threads = Executors.newCachedThreadPool(r -> {
		Thread t = new Thread(r, "http");
		t.setDaemon(true);
		return t;
	});
	private final String token;
	/** Cookies are shared between ports, so the name keeps two running copies apart. */
	private final String cookie;
	private final Runnable onQuit;

	ApiServer(ClientManager manager, int port, Runnable onQuit) throws IOException {
		this.manager = manager;
		depths = new QueueDepths(manager::depthsRequest);
		this.onQuit = onQuit;
		byte[] random = new byte[24];
		new SecureRandom().nextBytes(random);
		token = HexFormat.of().formatHex(random);
		http = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 0);
		cookie = "sdkperfgui-" + port();
		http.setExecutor(threads);
		http.createContext("/", this::handle);
	}

	void start() {
		http.start();
	}

	void stop() {
		http.stop(0);
		threads.shutdownNow();
	}

	int port() {
		return http.getAddress().getPort();
	}

	/** Opening this in a browser starts the session. */
	String url() {
		return "http://127.0.0.1:" + port() + "/?token=" + token;
	}

	private void handle(HttpExchange x) throws IOException {
		try (x) {
			String path = x.getRequestURI().getPath();
			// the Host check defeats DNS rebinding
			if (!("127.0.0.1:" + port()).equals(x.getRequestHeaders().getFirst("Host"))) {
				send(x, 403, Map.of("error", "Forbidden"));
			} else if (path.equals("/") && matches(param(x, "token"))) {
				x.getResponseHeaders().add("Set-Cookie", cookie + "=" + token + "; HttpOnly; SameSite=Strict; Path=/");
				// not a redirect: browsers would withhold the strict cookie if the link was on another site's page
				byte[] page = "<!DOCTYPE html><meta http-equiv=\"refresh\" content=\"0;url=/\">".getBytes(StandardCharsets.UTF_8);
				x.getResponseHeaders().add("Content-Type", TYPES.get("html"));
				x.getResponseHeaders().add("Cache-Control", "no-store");
				x.sendResponseHeaders(200, page.length);
				x.getResponseBody().write(page);
			} else if (!authorised(x)) {
				send(x, 403, Map.of("error", "Open SDKPerf GUI from its own link."));
			} else {
				route(x, path);
			}
		}
	}

	private record Demo(String name, List<ClientConfig> clients) {
	}

	private void route(HttpExchange x, String path) throws IOException {
		try {
			if (path.equals("/api/events")) {
				events(x);
				return;
			}
			if (!path.startsWith("/api/")) {
				file(x, path.equals("/") ? "index.html" : path.substring(1));
				return;
			}
			Object result = dispatch(x, x.getRequestMethod() + " " + path);
			send(x, 200, result == null ? Map.of() : result);
			if (path.equals("/api/quit")) {
				onQuit.run();
			}
		} catch (NoSuchElementException e) {
			send(x, 404, Map.of("error", String.valueOf(e.getMessage())));
		} catch (InvalidRequest e) {
			send(x, 400, Map.of("error", e.getMessage()));
		} catch (JsonProcessingException | NumberFormatException e) {
			send(x, 400, Map.of("error", "That request was not understood."));
		} catch (IOException | RuntimeException e) {
			e.printStackTrace();
			send(x, 500, Map.of("error", String.valueOf(e.getMessage())));
		}
	}

	private Object dispatch(HttpExchange x, String request) throws IOException {
		switch (request) {
		case "GET /api/scenario":
			return manager.scenario();
		case "PUT /api/scenario":
			manager.load(body(x, Scenario.class));
			return manager.scenario();
		case "PUT /api/defaults":
			manager.setDefaults(body(x, Settings.class));
			return manager.scenario().defaults;
		case "POST /api/clients": {
			ClientConfig c = body(x, ClientConfig.class);
			return manager.add(c.name, c.settings);
		}
		case "POST /api/command": {
			ClientConfig c = body(x, ClientConfig.class);
			return manager.command(c.id, c.settings);
		}
		case "DELETE /api/clients":
			manager.removeAll();
			return null;
		case "PUT /api/demo": {
			Demo demo = body(x, Demo.class);
			manager.setDemo(demo.name, demo.clients);
			return manager.scenario();
		}
		case "POST /api/demo/keep":
			manager.keepDemo();
			return manager.scenario();
		case "GET /api/status":
			return manager.statuses();
		case "POST /api/start":
			return Map.of("problems", manager.startAll());
		case "POST /api/queues/retry":
			manager.retryLeftoverQueues();
			return null;
		case "POST /api/queues/ignore":
			manager.ignoreLeftoverQueues();
			return null;
		case "POST /api/quit":
			return null;
		case "POST /api/stop":
			manager.stopAll();
			return null;
		default:
			return dispatchClient(x, request);
		}
	}

	private Object dispatchClient(HttpExchange x, String request) throws IOException {
		String[] parts = request.split("/");
		if (parts.length < 4 || parts.length > 5 || !parts[1].equals("api") || !parts[2].equals("clients")) {
			throw new NoSuchElementException("Not found.");
		}
		String id = parts[3];
		switch (parts[0].trim() + (parts.length == 5 ? " " + parts[4] : "")) {
		case "PUT": {
			ClientConfig c = body(x, ClientConfig.class);
			return manager.update(id, c.name, c.settings);
		}
		case "DELETE":
			manager.remove(id);
			return null;
		case "POST duplicate":
			return manager.duplicate(id);
		case "POST start":
			manager.start(id);
			return null;
		case "POST stop":
			manager.stop(id);
			return null;
		case "POST kill":
			manager.kill(id);
			return null;
		case "GET log": {
			String from = param(x, "from");
			return manager.log(id, from == null ? 0 : Long.parseLong(from));
		}
		default:
			throw new NoSuchElementException("Not found.");
		}
	}

	private void file(HttpExchange x, String name) throws IOException {
		String type = TYPES.get(name.substring(name.lastIndexOf('.') + 1));
		// the web folder is flat, so a plain file name is all that is ever valid
		InputStream in = type == null || !name.matches("[\\w-]+\\.\\w+") ? null
				: ApiServer.class.getResourceAsStream("/web/" + name);
		if (in == null) {
			throw new NoSuchElementException("Not found.");
		}
		try (in) {
			byte[] bytes = in.readAllBytes();
			x.getResponseHeaders().add("Content-Type", type);
			x.getResponseHeaders().add("Cache-Control", "no-cache");
			x.getResponseHeaders().add("Content-Security-Policy", "default-src 'self'; frame-ancestors 'none'");
			x.sendResponseHeaders(200, bytes.length);
			x.getResponseBody().write(bytes);
		}
	}

	/** Server-sent events: every client's state and counts, twice a second. */
	private void events(HttpExchange x) throws IOException {
		x.getResponseHeaders().add("Content-Type", "text/event-stream");
		x.getResponseHeaders().add("Cache-Control", "no-store");
		x.sendResponseHeaders(200, 0);
		OutputStream out = x.getResponseBody();
		try {
			while (true) {
				out.write(("event: depths\ndata: " + json.writeValueAsString(depths.latest()) + "\n\n").getBytes(StandardCharsets.UTF_8));
				out.write(("event: queues\ndata: " + json.writeValueAsString(manager.leftoverQueues()) + "\n\n").getBytes(StandardCharsets.UTF_8));
				out.write(("data: " + json.writeValueAsString(manager.statuses()) + "\n\n").getBytes(StandardCharsets.UTF_8));
				out.flush();
				Thread.sleep(EVENT_INTERVAL_MS);
			}
		} catch (IOException | InterruptedException e) {
			// the page was closed, or we are shutting down
		}
	}

	private <T> T body(HttpExchange x, Class<T> type) throws IOException {
		T value = json.readValue(x.getRequestBody(), type);
		if (value == null) {
			throw new InvalidRequest("The request was empty.");
		}
		return value;
	}

	private void send(HttpExchange x, int status, Object value) throws IOException {
		byte[] bytes = json.writeValueAsBytes(value);
		x.getResponseHeaders().add("Content-Type", "application/json");
		x.getResponseHeaders().add("Cache-Control", "no-store");
		x.sendResponseHeaders(status, bytes.length);
		x.getResponseBody().write(bytes);
	}

	private boolean authorised(HttpExchange x) {
		List<String> cookies = x.getRequestHeaders().getOrDefault("Cookie", List.of());
		return cookies.stream().flatMap(c -> List.of(c.split(";\\s*")).stream())
				.anyMatch(c -> c.startsWith(cookie + "=") && matches(c.substring(cookie.length() + 1)));
	}

	private boolean matches(String candidate) {
		return candidate != null && MessageDigest.isEqual(
				candidate.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
	}

	private static String param(HttpExchange x, String name) {
		String query = x.getRequestURI().getQuery();
		if (query != null) {
			for (String pair : query.split("&")) {
				if (pair.startsWith(name + "=")) {
					return pair.substring(name.length() + 1);
				}
			}
		}
		return null;
	}
}
