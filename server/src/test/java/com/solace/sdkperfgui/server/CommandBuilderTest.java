package com.solace.sdkperfgui.server;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import com.solace.sdkperfgui.server.Settings.*;

class CommandBuilderTest {
	private static Settings with(Consumer<Settings> change) {
		Settings own = new Settings();
		change.accept(own);
		return own.over(Settings.initialDefaults());
	}

	private static List<String> args(Consumer<Settings> change) {
		Settings s = with(change);
		assertEquals(List.of(), CommandBuilder.validate(s));
		return CommandBuilder.build(s, "abc");
	}

	private static void assertHas(List<String> args, String... expected) {
		assertTrue(args.containsAll(List.of(expected)), args.toString());
	}

	@Test
	void ownSettingsWinAndTheRestIsInherited() {
		Settings s = with(o -> o.messageRate = 5);
		assertEquals(5, s.messageRate);
		assertEquals("localhost:55554", s.host);
	}

	@Test
	void directTopicSubscriber() {
		List<String> a = args(s -> s.role = Role.SUBSCRIBER);
		assertHas(a, "-cip=localhost:55554", "-cu=default@default", "-stl=topic/TopicDemo", "-mt=direct");
		assertTrue(a.stream().noneMatch(x -> x.startsWith("-ptl") || x.equals("-pe") || x.startsWith("-tte")), a.toString());
	}

	@Test
	void onlySubscribersGetATopicEndpoint() {
		assertHas(args(s -> { s.role = Role.SUBSCRIBER; s.delivery = Delivery.PERSISTENT; }), "-tte=1");
		assertFalse(args(s -> s.delivery = Delivery.PERSISTENT).contains("-tte=1"));
	}

	@Test
	void queueSubscribesToTheTopic() {
		List<String> a = args(s -> { s.role = Role.SUBSCRIBER; s.fromQueue = true; s.queue = "q"; s.exclusiveQueue = false; });
		assertHas(a, "-sql=q", "-stl=topic/TopicDemo", "-pe", "-pep=d", "-pea=0", "-mt=persistent");
	}

	@Test
	void publishersAlwaysUseTheTopic() {
		List<String> a = args(s -> { s.fromQueue = true; s.queue = "q"; s.delivery = Delivery.PERSISTENT; });
		assertHas(a, "-ptl=topic/TopicDemo", "-mt=persistent");
		assertTrue(a.stream().noneMatch(x -> x.startsWith("-pql") || x.startsWith("-sql")), a.toString());
	}

	@Test
	void existingQueuesKeepTheirOwnSubscriptions() {
		for (boolean browse : new boolean[] {true, false}) {
			List<String> a = args(s -> {
				s.role = Role.SUBSCRIBER; s.fromQueue = true; s.queue = "q"; s.topic = "";
				s.browse = browse; s.provisionQueue = browse;
			});
			assertHas(a, "-sql=q");
			assertEquals(browse, a.contains("-qb"));
			assertTrue(a.stream().noneMatch(x -> x.equals("-pe") || x.startsWith("-stl")), a.toString());
		}
	}

	@Test
	void sharedQueueSettingDoesNotAffectMqtt() {
		assertHas(args(s -> { s.role = Role.SUBSCRIBER; s.protocol = Protocol.MQTT; s.fromQueue = true; }), "-stl=topic/TopicDemo");
	}

	@Test
	void eachProtocolHasItsOwnPortAndTlsScheme() {
		assertHas(args(s -> s.tls = true), "-cip=tcps://localhost:55554");
		assertHas(args(s -> { s.tls = true; s.protocol = Protocol.MQTT; s.mqttPort = 8883; }), "-cip=ssl://localhost:8883");
		assertHas(args(s -> { s.tls = true; s.protocol = Protocol.REST; s.restPort = 9443; }), "-cip=https://localhost:9443");
		assertHas(args(s -> { s.protocol = Protocol.MQTT5; s.host = "a:1, b"; }), "-cip=a:1883,b:1883", "-api=MQTT5", "-cn=sdkperfgui-abc");
	}

	@Test
	void mqttBothRolesSetBothQosOptions() {
		assertHas(args(s -> { s.role = Role.BOTH; s.protocol = Protocol.MQTT; s.qos = 1; }), "-mpq=1", "-msq=1", "-nsr", "-mcs=0");
	}

	@Test
	void eachProtocolOnlyGetsItsOwnOptions() {
		Consumer<Settings> all = s -> {
			s.mqttRetain = true; s.willTopic = "w"; s.willRetain = true; s.sessionExpirySeconds = 60L; s.receiveMaximum = 20;
			s.willExpirySeconds = 30; s.restChunked = true; s.restToken = "secret";
		};
		List<String> five = args(all.andThen(s -> s.protocol = Protocol.MQTT5));
		assertHas(five, "-mpr", "-mwmt=w", "-mwmr", "-msei=60", "-mrm=20", "-mwmei=30");
		List<String> three = args(all.andThen(s -> s.protocol = Protocol.MQTT));
		assertHas(three, "-mpr", "-mwmt=w", "-mwmr");
		assertTrue(three.stream().noneMatch(x -> x.matches("-(msei|mrm|mwmei|rte|bt)=.*")), three.toString());
		List<String> rest = args(all.andThen(s -> s.protocol = Protocol.REST));
		assertHas(rest, "-rte=chunked", "-bt=secret");
		assertFalse(CommandBuilder.describe(rest).contains("secret"));
		assertTrue(rest.stream().noneMatch(x -> x.startsWith("-m") && x.matches("-(mpr|mwm.*|msei.*)")), rest.toString());
		assertTrue(args(all).stream().noneMatch(x -> x.matches("-(mpr|mwm.*|msei.*|rte.*|bt.*)")));
	}

	@Test
	void restResponsesMustAddUp() {
		Consumer<Settings> listener = s -> { s.role = Role.SUBSCRIBER; s.protocol = Protocol.REST; };
		assertHas(args(listener.andThen(s -> s.restResponses = "200,90,500,10")), "-rsrco=200,90,500,10");
		for (String bad : new String[] {"200", "200,90", "200,90,500", "ok,100"}) {
			assertFalse(CommandBuilder.validate(with(listener.andThen(s -> s.restResponses = bad))).isEmpty(), bad);
		}
	}

	@Test
	void eachRunOfACheckedPublisherHasItsOwnStream() {
		Consumer<Settings> checked = s -> s.orderCheck = true;
		String one = args(checked).stream().filter(x -> x.startsWith("-pso=")).findFirst().orElseThrow();
		assertFalse(args(checked).contains(one));
		assertTrue(args(checked.andThen(s -> s.role = Role.SUBSCRIBER)).stream().noneMatch(x -> x.startsWith("-pso")));
	}

	@Test
	void restSubscriberOnlyListens() {
		List<String> a = args(s -> { s.role = Role.SUBSCRIBER; s.protocol = Protocol.REST; });
		assertHas(a, "-spl=5678");
		assertTrue(a.stream().noneMatch(x -> x.startsWith("-cip") || x.startsWith("-stl")), a.toString());
	}

	@Test
	void timedRunsHaveEnoughMessages() {
		assertHas(args(s -> { s.durationSeconds = 60; s.messageRate = 10; }), "-mn=1200");
	}

	@Test
	void previewUsesTheProtocolsOwnScriptAndHidesSecrets() {
		Consumer<Settings> own = s -> { s.password = "secret"; s.restToken = "secret"; s.orderCheck = true; };
		for (Protocol p : Protocol.values()) {
			CommandBuilder.Command c = CommandBuilder.preview(with(own.andThen(s -> s.protocol = p)), "abc");
			assertEquals(c, CommandBuilder.preview(with(own.andThen(s -> s.protocol = p)), "abc"));
			assertHas(c.arguments(), "-cp=********");
			assertFalse(c.toString().contains("secret") || c.toString().contains("-api"), c.toString());
		}
		assertFalse(CommandBuilder.preview(with(s -> s.topic = ""), "abc").problems().isEmpty());
	}

	/** Every option the builder can produce, read from its source so that a new one cannot be forgotten. */
	@Test
	void everyOptionIsExplained() throws Exception {
		String source = java.nio.file.Files.readString(
				java.nio.file.Path.of("src/main/java/com/solace/sdkperfgui/server/CommandBuilder.java"));
		String explained;
		try (var in = CommandBuilder.class.getResourceAsStream("/web/options.js")) {
			explained = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
		}
		var options = java.util.regex.Pattern.compile("\"(-[a-z]+)\"").matcher(source).results().map(m -> m.group(1))
				.filter(o -> !o.equals("-api")).distinct().toList();
		assertTrue(options.size() > 50, options.toString());
		assertEquals(List.of(), options.stream().filter(o -> !explained.contains("'" + o + "':")).toList());
	}

	@Test
	void maximumRateOverrulesTheRate() {
		assertHas(args(s -> { s.maxRate = true; s.messageRate = 0; }), "-mr=0", "-mn=100000");
		assertHas(args(s -> { s.maxRate = true; s.durationSeconds = 10; }), "-mr=0", "-mn=20000000");
	}

	@Test
	void passwordIsNotShown() {
		List<String> a = args(s -> s.password = "secret");
		assertHas(a, "-cp=secret");
		assertFalse(CommandBuilder.describe(a).contains("secret"));
	}

	@Test
	void mistakesAreReported() {
		assertFalse(CommandBuilder.validate(with(s -> s.messageRate = 0)).isEmpty());
		assertFalse(CommandBuilder.validate(with(s -> s.topic = " ")).isEmpty());
		assertFalse(CommandBuilder.validate(with(s -> { s.role = Role.SUBSCRIBER; s.fromQueue = true; s.queue = ""; })).isEmpty());
		assertFalse(CommandBuilder.validate(with(s -> s.username = "a\n-md")).isEmpty());
	}
}
