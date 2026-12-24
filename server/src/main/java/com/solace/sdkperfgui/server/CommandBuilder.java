package com.solace.sdkperfgui.server;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.solace.sdkperfgui.server.Settings.Delivery;
import com.solace.sdkperfgui.server.Settings.Protocol;
import com.solace.sdkperfgui.server.Settings.Role;

/** Turns fully merged settings into SDKPerf arguments. */
final class CommandBuilder {
	private static final int MAX_STREAM = 2_000_000;

	private final Settings s;
	private final String clientId;
	private final int stream;
	private final List<String> args = new ArrayList<>();

	private CommandBuilder(Settings settings, String clientId, int stream) {
		this.s = settings;
		this.clientId = clientId;
		this.stream = stream;
	}

	static List<String> build(Settings settings, String clientId) {
		return new CommandBuilder(settings, clientId, ThreadLocalRandom.current().nextInt(1, MAX_STREAM)).build();
	}

	/** The SDKPerf script and arguments that do the same from a terminal, with secrets masked. */
	record Command(String script, List<String> arguments, List<String> problems) {
	}

	static Command preview(Settings settings, String clientId) {
		List<String> problems = validate(settings);
		if (!problems.isEmpty()) {
			return new Command(null, List.of(), problems);
		}
		String script = switch (settings.protocol) {
		case JCSMP -> "sdkperf_java.sh";
		case MQTT -> "sdkperf_mqtt.sh";
		case MQTT5 -> "sdkperf_mqtt5.sh";
		case REST -> "sdkperf_rest.sh";
		};
		// the same stream every time, so that the command does not change while it is being read
		int stream = 1 + Math.floorMod(clientId.hashCode(), MAX_STREAM - 1);
		return new Command(script, new CommandBuilder(settings, clientId, stream).build().stream()
				// each script chooses its own API
				.filter(a -> !a.startsWith("-api=")).map(CommandBuilder::masked).toList(), problems);
	}

	/** The arguments as shown to the user. */
	static String describe(List<String> args) {
		return args.stream().map(CommandBuilder::masked).collect(Collectors.joining(" "));
	}

	private static String masked(String argument) {
		return argument.replaceFirst("^(-cp|-bt)=.*", "$1=********");
	}

	static List<String> validate(Settings s) {
		List<String> errors = new ArrayList<>();
		boolean rest = s.protocol == Protocol.REST;
		boolean mqtt = isMqtt(s);
		boolean subscribes = s.role != Role.PUBLISHER;
		boolean publishes = s.role != Role.SUBSCRIBER;

		if (rest && s.role == Role.BOTH) {
			errors.add("A REST client can publish or subscribe, not both.");
		}
		if (!(rest && subscribes)) {
			required(errors, s.host, "a broker address");
			required(errors, s.vpn, "a message VPN");
			required(errors, s.username, "a username");
			if (publishes || !usesQueue(s) || createsQueue(s)) {
				required(errors, s.topic, "a topic");
			}
			if (usesQueue(s)) {
				required(errors, s.queue, "a queue name");
			}
		}
		range(errors, s.retries, 0, Integer.MAX_VALUE, "Retries");
		range(errors, s.connections, 1, Integer.MAX_VALUE, "Connections");
		range(errors, s.durationSeconds, 0, Integer.MAX_VALUE, "Duration");
		if (publishes) {
			range(errors, s.messageCount, 1, Long.MAX_VALUE, "Message count");
			if (!on(s.maxRate)) {
				range(errors, s.messageRate, 1, Integer.MAX_VALUE, "Message rate");
			}
			range(errors, s.messageSize, 0, Integer.MAX_VALUE, "Message size");
			range(errors, s.cos, 0, 3, "Class of service");
		}
		if (subscribes) {
			range(errors, s.subscriberDelayMs, 0, Integer.MAX_VALUE, "Subscriber delay");
		}
		if (mqtt) {
			range(errors, s.mqttPort, 1, 65535, "MQTT port");
			range(errors, s.qos, 0, 2, "QoS");
			if (hasText(s.willTopic)) {
				range(errors, s.willSize, 0, Integer.MAX_VALUE, "Will message size");
				range(errors, s.willQos, 0, 2, "Will QoS");
				optionalRange(errors, s.willExpirySeconds, 1, Integer.MAX_VALUE, "Will expiry");
			}
			optionalRange(errors, s.sessionExpirySeconds, 0, 4_294_967_295L, "Session expiry");
			optionalRange(errors, s.receiveMaximum, 1, 65535, "Receive maximum");
			optionalRange(errors, s.maxPacketSize, 1, 268_435_460, "Maximum packet size");
		}
		if (rest && publishes) {
			range(errors, s.restPort, 1, 65535, "REST port");
		}
		if (rest && subscribes && (s.restListenPorts == null || !s.restListenPorts.matches("\\d+(,\\d+)*"))) {
			errors.add("REST listen ports must be numbers separated by commas.");
		}
		if (rest && subscribes && hasText(s.restResponses) && !validResponses(s.restResponses)) {
			errors.add("REST responses must be pairs of a status code and a percentage that add up to 100, such as 200,90,500,10.");
		}
		if (on(s.latency)) {
			range(errors, s.latencyGranularity, 0, Integer.MAX_VALUE, "Latency granularity");
			range(errors, s.latencyBuckets, 1, Integer.MAX_VALUE, "Latency buckets");
			range(errors, s.latencyWarmupSeconds, 0, Integer.MAX_VALUE, "Latency warm-up");
		}
		// arguments are sent to the client one per line
		Stream.of(s.host, s.vpn, s.username, s.password, s.topic, s.queue, s.willTopic, s.restLocalIps, s.restClientMode, s.restToken,
				s.willContentType)
				.filter(v -> v != null && (v.contains("\n") || v.contains("\r")))
				.findFirst().ifPresent(v -> errors.add("Settings cannot contain line breaks."));
		return errors;
	}

	private List<String> build() {
		boolean publishes = s.role != Role.SUBSCRIBER;
		boolean subscribes = s.role != Role.PUBLISHER;
		boolean restServer = s.protocol == Protocol.REST && subscribes;

		if (s.protocol != Protocol.JCSMP) {
			opt("-api", s.protocol);
		}
		if (restServer) {
			opt("-spl", s.restListenPorts);
			if (hasText(s.restLocalIps)) {
				opt("-ripl", s.restLocalIps);
			}
			if (hasText(s.restResponses)) {
				opt("-rsrco", s.restResponses);
			}
		} else {
			opt("-cip", address());
			opt("-cu", s.username + "@" + s.vpn);
			if (hasText(s.password)) {
				opt("-cp", s.password);
			}
			opt("-rc", s.retries);
			opt("-cc", s.connections);
		}
		if (publishes) {
			publisher();
		}
		if (subscribes && !restServer) {
			subscriber();
		}
		if (subscribes) {
			if (s.subscriberDelayMs > 0) {
				opt("-sd", s.subscriberDelayMs);
			}
			if (on(s.replyMode)) {
				opt("-cm", "reply");
			}
		}
		if (isMqtt(s)) {
			mqtt(publishes, subscribes);
		} else {
			opt("-mt", (usesQueue(s) ? Delivery.PERSISTENT : s.delivery).name().toLowerCase());
		}
		flag("-md", s.showMessages);
		flag("-q", s.quiet);
		flag("-oc", s.orderCheck);
		if (on(s.orderCheck) && publishes) {
			// Messages are numbered per stream. Without a stream of its own for each run, a second publisher or a
			// restart looks like duplicates. SDKPerf adds one for each connection, so leave room between them.
			opt("-pso", 1000 * stream);
		}
		if (on(s.latency)) {
			args.add("-l");
			opt("-lg", s.latencyGranularity);
			opt("-lb", s.latencyBuckets);
			opt("-lwu", s.latencyWarmupSeconds);
			flag("-lat", s.latencyStats);
		}
		return args;
	}

	private void publisher() {
		opt("-ptl", s.topic);
		// in timed runs the clock ends the run, so make sure the messages do not run out first
		long count = s.durationSeconds > 0
				? 2L * (on(s.maxRate) ? 1_000_000 : s.messageRate) * s.durationSeconds * s.connections
				: s.messageCount;
		opt("-mn", count);
		opt("-mr", on(s.maxRate) ? 0 : s.messageRate);
		opt(on(s.xmlPayload) ? "-msx" : "-msa", s.messageSize);
		if (s.cos != 1) {
			opt("-cos", s.cos);
		}
		flag("-pto", s.deliverToOne);
		if (on(s.requestReply)) {
			if (s.protocol == Protocol.JCSMP) {
				args.add("-prt");
			} else {
				opt("-prs", "/TOPIC/" + s.topic + "_reply");
			}
		}
		if (s.protocol == Protocol.REST) {
			opt("-rcm", s.restClientMode);
			if (on(s.restChunked)) {
				opt("-rte", "chunked");
			}
			if (hasText(s.restToken)) {
				opt("-bt", s.restToken);
			}
			if (s.restReplyWaitMs != null) {
				opt("-rrwt", s.restReplyWaitMs);
			}
			if (hasText(s.restLocalIps)) {
				opt("-ripl", s.restLocalIps);
			}
		}
	}

	private void subscriber() {
		if (usesQueue(s)) {
			opt("-sql", s.queue);
			if (on(s.browse)) {
				args.add("-qb");
			} else if (createsQueue(s)) {
				// With a queue, this adds the topic to it. Only do so for our own queue: SDKPerf removes the
				// subscription when it stops, and an existing queue may have had it already.
				opt("-stl", s.topic);
				args.add("-pe");
				opt("-pep", "d");
				opt("-pea", on(s.exclusiveQueue) ? 1 : 0);
			}
		} else {
			opt("-stl", on(s.deliverAlways) ? s.topic + "<TOPIC_END/>DA=1" : s.topic);
			// guaranteed delivery from a topic needs somewhere to spool
			if (s.protocol == Protocol.JCSMP && s.delivery == Delivery.PERSISTENT) {
				opt("-tte", 1);
			}
		}
		if (on(s.callbackOnReactor)) {
			args.add("-cor");
			// otherwise the client only stops once it has consumed everything it has buffered
			noSubscriptionRemove();
		}
	}

	private void mqtt(boolean publishes, boolean subscribes) {
		// a fixed name would make two people on the same broker disconnect each other
		opt("-cn", "sdkperfgui-" + clientId);
		opt("-mcs", on(s.cleanSession) ? 1 : 0);
		if (publishes) {
			opt("-mpq", s.qos);
			flag("-mpr", s.mqttRetain);
		}
		if (subscribes) {
			opt("-msq", s.qos);
			if (s.qos > 0 && !on(s.cleanSession)) {
				// keep the subscription so the session goes on collecting messages while we are away
				noSubscriptionRemove();
			}
		}
		if (hasText(s.willTopic)) {
			opt("-mwmt", s.willTopic);
			opt("-mwms", s.willSize);
			opt("-mwmq", s.willQos);
			flag("-mwmr", s.willRetain);
		}
		if (s.protocol == Protocol.MQTT5) {
			optional("-msei", s.sessionExpirySeconds);
			optional("-mrm", s.receiveMaximum);
			optional("-mmps", s.maxPacketSize);
			if (hasText(s.willTopic)) {
				optional("-mwmei", s.willExpirySeconds);
				optional("-mwct", s.willContentType);
			}
		}
	}

	/** The host may be a comma-separated failover list, and each entry may already have a scheme. */
	private String address() {
		Integer port = isMqtt(s) ? s.mqttPort : s.protocol == Protocol.REST ? s.restPort : null;
		String secure = isMqtt(s) ? "ssl://" : s.protocol == Protocol.REST ? "https://" : "tcps://";
		return Stream.of(s.host.split(",")).map(String::trim).map(h -> {
			int schemeEnd = h.indexOf("://");
			String scheme = schemeEnd >= 0 ? h.substring(0, schemeEnd + 3) : on(s.tls) ? secure : "";
			String rest = schemeEnd >= 0 ? h.substring(schemeEnd + 3) : h;
			return scheme + (port == null ? rest : rest.replaceFirst(":\\d+$", "") + ":" + port);
		}).collect(Collectors.joining(","));
	}

	private void noSubscriptionRemove() {
		if (!args.contains("-nsr")) {
			args.add("-nsr");
		}
	}

	private void opt(String name, Object value) {
		args.add(name + "=" + value);
	}

	private void optional(String name, Object value) {
		if (value != null && !value.toString().isBlank()) {
			opt(name, value);
		}
	}

	private void flag(String name, Boolean value) {
		if (on(value)) {
			args.add(name);
		}
	}

	/** Only JCSMP clients can bind to queues. The setting may be on for others because it is shared. */
	static boolean usesQueue(Settings s) {
		return on(s.fromQueue) && s.protocol == Protocol.JCSMP && s.role != Role.PUBLISHER;
	}

	static boolean createsQueue(Settings s) {
		return usesQueue(s) && on(s.provisionQueue) && !on(s.browse);
	}

	private static boolean isMqtt(Settings s) {
		return s.protocol == Protocol.MQTT || s.protocol == Protocol.MQTT5;
	}

	private static boolean on(Boolean value) {
		return Boolean.TRUE.equals(value);
	}

	private static boolean hasText(String value) {
		return value != null && !value.isBlank();
	}

	private static void required(List<String> errors, String value, String what) {
		if (!hasText(value)) {
			errors.add("Please enter " + what + ".");
		}
	}

	private static boolean validResponses(String responses) {
		if (!responses.matches("\\d{3},\\d{1,3}(,\\d{3},\\d{1,3})*")) {
			return false;
		}
		String[] numbers = responses.split(",");
		int total = 0;
		for (int i = 1; i < numbers.length; i += 2) {
			total += Integer.parseInt(numbers[i]);
		}
		return total == 100;
	}

	private static void optionalRange(List<String> errors, Number value, long min, long max, String what) {
		if (value != null) {
			range(errors, value, min, max, what);
		}
	}

	private static void range(List<String> errors, Number value, long min, long max, String what) {
		if (value == null || value.longValue() < min || value.longValue() > max) {
			errors.add(what + (max >= Integer.MAX_VALUE
					? " must be " + min + " or more."
					: " must be between " + min + " and " + max + "."));
		}
	}
}
