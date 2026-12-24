package com.solace.sdkperfgui.server;

import static org.junit.jupiter.api.Assertions.*;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class ApiServerTest {
	private final HttpClient browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
	private ApiServer server;

	@BeforeEach
	void start() throws Exception {
		server = new ApiServer(new ClientManager(Path.of("none"), Path.of("none")), 0, () -> { });
		server.start();
		browser.send(HttpRequest.newBuilder(URI.create(server.url())).build(), BodyHandlers.ofString());
	}

	@AfterEach
	void stop() {
		server.stop();
	}

	private HttpResponse<String> call(String method, String path, String body) throws Exception {
		return browser.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path))
				.method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body)).build(), BodyHandlers.ofString());
	}

	private JsonNode ok(String method, String path, String body) throws Exception {
		HttpResponse<String> r = call(method, path, body);
		assertEquals(200, r.statusCode(), r.body());
		return new ObjectMapper().readTree(r.body());
	}

	@Test
	void refusesRequestsWithoutTheSessionToken() throws Exception {
		HttpResponse<String> r = HttpClient.newHttpClient().send(
				HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/api/scenario")).build(), BodyHandlers.ofString());
		assertEquals(403, r.statusCode());
	}

	@Test
	void servesThePageAndNothingOutsideIt() throws Exception {
		assertTrue(call("GET", "/", null).body().contains("<!DOCTYPE html>"));
		assertEquals(200, call("GET", "/app.js", null).statusCode());
		assertEquals(404, call("GET", "/..%2fweb%2findex.html", null).statusCode());
	}

	@Test
	void everythingTheGuideShowsIsServed() throws Exception {
		String guide = call("GET", "/guide.html", null).body();
		var files = java.util.regex.Pattern.compile("(?:src|href)=\"([\\w-]+\\.\\w+)\"").matcher(guide).results().map(m -> m.group(1)).toList();
		assertTrue(files.size() > 10, files.toString());
		for (String file : files) {
			assertEquals(200, call("GET", "/" + file, null).statusCode(), file);
		}
	}

	@Test
	void refusesOtherHostNames() throws Exception {
		HttpResponse<String> r = browser.send(
				HttpRequest.newBuilder(URI.create(server.url().replace("127.0.0.1", "localhost"))).build(), BodyHandlers.ofString());
		assertEquals(403, r.statusCode());
	}

	@Test
	void addsChangesDuplicatesAndRemovesAnyNumberOfClients() throws Exception {
		for (int i = 0; i < 10; i++) {
			ok("POST", "/api/clients", "{\"name\":\"c" + i + "\",\"settings\":{\"messageRate\":" + (i + 1) + "}}");
		}
		String id = ok("GET", "/api/scenario", null).at("/clients/4/id").asText();
		assertEquals("c4 copy", ok("POST", "/api/clients/" + id + "/duplicate", null).get("name").asText());
		assertEquals("new", ok("PUT", "/api/clients/" + id, "{\"name\":\"new\",\"settings\":{}}").get("name").asText());
		ok("DELETE", "/api/clients/" + id, null);
		JsonNode clients = ok("GET", "/api/scenario", null).get("clients");
		assertEquals(10, clients.size());
		assertEquals("c4 copy", clients.get(4).get("name").asText());
		assertEquals(404, call("DELETE", "/api/clients/" + id, null).statusCode());
	}

	@Test
	void demosLeaveTheUsersOwnClientsAlone() throws Exception {
		ok("POST", "/api/clients", "{\"name\":\"mine\",\"settings\":{}}");
		ok("PUT", "/api/demo", "{\"name\":\"one\",\"clients\":[{\"name\":\"a\",\"settings\":{}},{\"name\":\"b\",\"settings\":{}}]}");
		assertEquals("one", ok("POST", "/api/clients", "{\"name\":\"c\",\"settings\":{}}").get("demo").asText());
		assertEquals(4, ok("GET", "/api/scenario", null).get("clients").size());
		assertEquals(2, ok("PUT", "/api/demo", "{\"name\":\"two\",\"clients\":[{\"name\":\"d\",\"settings\":{}}]}").get("clients").size());
		JsonNode kept = ok("POST", "/api/demo/keep", null).get("clients");
		assertEquals("d", kept.get(1).get("name").asText());
		assertFalse(kept.get(1).has("demo"));
		assertEquals(3, ok("PUT", "/api/demo", "{\"name\":\"one\",\"clients\":[{\"name\":\"e\",\"settings\":{}}]}").get("clients").size());
		ok("DELETE", "/api/clients", null);
		assertEquals(2, ok("GET", "/api/scenario", null).get("clients").size());
		ok("DELETE", "/api/clients", null);
		assertEquals(0, ok("GET", "/api/scenario", null).get("clients").size());
	}

	@Test
	void passwordsAreNeverReturnedButSurviveARoundTrip() throws Exception {
		ok("PUT", "/api/defaults", "{\"password\":\"secret\"}");
		String scenario = call("GET", "/api/scenario", null).body();
		assertFalse(scenario.contains("secret"));
		assertEquals(ClientManager.MASK, ok("PUT", "/api/scenario", scenario).at("/defaults/password").asText());
	}

	@Test
	void showsTheCommandForSavedAndUnsavedSettings() throws Exception {
		ok("PUT", "/api/defaults", "{\"password\":\"secret\",\"host\":\"broker:1\"}");
		String c = ok("POST", "/api/command", "{\"settings\":{\"topic\":\"a/b\",\"protocol\":\"MQTT\"}}").toString();
		assertTrue(c.contains("sdkperf_mqtt.sh") && c.contains("-ptl=a/b") && c.contains("-cip=broker:1883"), c);
		assertFalse(c.contains("secret"), c);
	}

	@Test
	void aFileCannotSendPasswordsElsewhere() throws Exception {
		String mine = "{\"host\":\"a:1\",\"password\":\"secret\",\"adminUrl\":\"http://a\",\"adminPassword\":\"secret\"}";
		String[] files = {"{\"host\":\"b:1\",%s}, \"clients\":[]", "{\"host\":\"a:1\",%s}, \"clients\":[{\"name\":\"x\",\"settings\":{\"host\":\"b:1\"}}]"};
		for (String file : files) {
			ok("PUT", "/api/defaults", mine);
			JsonNode d = ok("PUT", "/api/scenario", "{\"defaults\":" + file.formatted(
					"\"password\":\"********\",\"adminUrl\":\"http://b\",\"adminPassword\":\"********\"") + "}").get("defaults");
			assertFalse(d.has("password") || d.has("adminPassword"), d.toString());
		}
	}

	@Test
	void queueDepthIsTheLowestRecentReading() {
		var readings = java.util.List.of(java.util.Map.of("a", 90L, "gone", 1L), java.util.Map.of("a", 40L), java.util.Map.of("a", 70L, "new", 5L));
		assertEquals(java.util.Map.of("a", 40L, "new", 5L), QueueDepths.lowest(java.util.Set.of("a", "new"), readings));
	}

	@Test
	void explainsInvalidSettings() throws Exception {
		String id = ok("POST", "/api/clients", "{\"name\":\"p\",\"settings\":{\"messageRate\":0}}").get("id").asText();
		HttpResponse<String> r = call("POST", "/api/clients/" + id + "/start", null);
		assertEquals(400, r.statusCode());
		assertTrue(r.body().contains("Message rate must be 1 or more."), r.body());
		assertEquals(400, call("POST", "/api/clients", "{\"settings\":{\"messageRate\":\"abc\"}}").statusCode());
	}
}
