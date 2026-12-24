package com.solace.sdkperfgui.server;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Reads how many messages wait in each queue from the broker's admin interface (SEMP). It never changes anything. */
final class QueueDepths {
	record Queue(String vpn, String name) {
	}

	record Request(String url, String username, String password, List<Queue> queues) {
	}

	/** Messages by queue name, without queues that do not exist (yet). The error is null if all went well. */
	record Depths(Map<String, Long> queues, String error) {
		static final Depths NONE = new Depths(Map.of(), null);
	}

	/**
	 * Clients acknowledge in batches once a second, so even if they keep up, the depth climbs for a second and drops again.
	 * The lowest reading of the last three seconds hides that. The interval must not divide a second evenly: readings in
	 * step with the acknowledgements would look like a slow climb.
	 */
	private static final long INTERVAL_MS = 270;
	private static final int READINGS = 12;
	private static final int SEMP_NOT_FOUND = 6;

	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
	private final ObjectMapper json = new ObjectMapper();
	private final Supplier<Request> source;
	private final Deque<Map<String, Long>> recent = new ArrayDeque<>();
	private volatile Depths latest = Depths.NONE;
	private volatile long lastAsked;

	QueueDepths(Supplier<Request> source) {
		this.source = source;
		Thread thread = new Thread(this::poll, "queue-depths");
		thread.setDaemon(true);
		thread.start();
	}

	Depths latest() {
		lastAsked = System.nanoTime();
		return latest;
	}

	private void poll() {
		while (true) {
			try {
				Thread.sleep(INTERVAL_MS);
				// only while a page is open
				Request request = System.nanoTime() - lastAsked < 3_000_000_000L ? source.get() : null;
				Depths now = request == null ? Depths.NONE : read(request);
				recent.addLast(now.queues);
				if (recent.size() > READINGS) {
					recent.removeFirst();
				}
				latest = new Depths(lowest(now.queues.keySet(), recent), now.error);
			} catch (InterruptedException e) {
				return;
			} catch (RuntimeException e) {
				latest = new Depths(Map.of(), String.valueOf(e.getMessage()));
			}
		}
	}

	static Map<String, Long> lowest(Set<String> queues, Collection<Map<String, Long>> readings) {
		Map<String, Long> result = new LinkedHashMap<>();
		for (String queue : queues) {
			result.put(queue, readings.stream().map(r -> r.get(queue)).filter(Objects::nonNull).min(Long::compare).orElseThrow());
		}
		return result;
	}

	Depths read(Request r) throws InterruptedException {
		Map<String, Long> depths = new LinkedHashMap<>();
		String login = (r.username == null ? "" : r.username) + ":" + (r.password == null ? "" : r.password);
		for (Queue queue : r.queues) {
			try {
				HttpRequest request = HttpRequest.newBuilder(URI.create(r.url.trim().replaceFirst("/+$", "")
						+ "/SEMP/v2/monitor/msgVpns/" + encode(queue.vpn) + "/queues/" + encode(queue.name)))
						.timeout(Duration.ofSeconds(3))
						.header("Authorization", "Basic " + Base64.getEncoder().encodeToString(login.getBytes(StandardCharsets.UTF_8)))
						.build();
				HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
				if (response.statusCode() == 401 || response.statusCode() == 403) {
					return new Depths(Map.of(), "The broker refused the admin username or password.");
				}
				JsonNode body = json.readTree(response.body());
				JsonNode count = body.at("/collections/msgs/count");
				if (count.isNumber()) {
					depths.put(queue.name, count.asLong());
				} else if (body.at("/meta/error/code").asInt() != SEMP_NOT_FOUND) {
					return new Depths(Map.of(), body.at("/meta/error/description").asText("That is not a broker admin address."));
				}
			} catch (IllegalArgumentException e) {
				return new Depths(Map.of(), "The admin address must start with http:// or https://.");
			} catch (com.fasterxml.jackson.core.JsonProcessingException e) {
				return new Depths(Map.of(), "That is not a broker admin address.");
			} catch (IOException e) {
				return new Depths(Map.of(), "The broker’s admin address did not answer.");
			}
		}
		return new Depths(depths, null);
	}

	private static String encode(String part) {
		return URLEncoder.encode(part, StandardCharsets.UTF_8).replace("+", "%20");
	}
}
