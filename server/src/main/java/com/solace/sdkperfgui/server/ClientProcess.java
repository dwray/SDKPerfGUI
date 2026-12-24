package com.solace.sdkperfgui.server;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** One run of a client: its process, live counts and recent output. */
final class ClientProcess {
	enum State { STARTING, RUNNING, STOPPING, STOPPED, FAILED }

	/** One line of SDKPerf's final statistics. */
	record Result(String label, String value) {
	}

	/** Results of SDKPerf's order check so far. Messages are only checked if their publisher numbers them. */
	record Checks(long checked, long outOfOrder, long missing, long duplicates) {
	}

	/** A histogram: each bar covers this many microseconds, except that the last one counts everything slower. */
	record Latency(long barMicros, List<Long> counts) {
	}

	/** Rates are messages per second over the last two seconds or so. */
	record Status(State state, long sent, long received, double sentRate, double receivedRate,
			Integer exitCode, String error, List<Result> results, Checks checks, Latency latency) {
		static final Status IDLE = new Status(State.STOPPED, 0, 0, 0, 0, null, null, List.of(), null, null);
	}

	private record Sample(long nanos, long sent, long received) {
	}

	/** Log lines with the number of the first one, so a reader can ask for just what is new. */
	record LogPage(long firstLine, long nextLine, List<String> lines) {
	}

	// these must match SdkPerfClient
	private static final String STATS_PREFIX = "@@stats ";
	private static final String LATENCY_PREFIX = "@@latency ";
	private static final int MAX_LOG_LINES = 5000;
	private static final int RATE_SAMPLES = 5;
	private static final Pattern RESULT = Pattern.compile("(.+?)\\s*[=:]\\s*(\\S.*)");
	private static final Pattern BROKER_ERROR = Pattern.compile("\\b\\d{3}: .*");
	private static final Pattern CAUSE = Pattern.compile("Caused by: [\\w.$]+: (.+)");

	private static final Map<String, String> CHECK_TOTALS = Map.of("Total Msgs Order Checked", "checked",
			"Total Out of Order Msgs", "outOfOrder", "Total Missing Msgs", "missing", "Total Duplicate Msgs", "duplicates");

	private final Process process;
	private final Deque<String> log = new ArrayDeque<>();
	private long linesDropped;
	private State state = State.STARTING;
	private long sent;
	private long received;
	private Integer exitCode;
	private final Deque<Sample> samples = new ArrayDeque<>();
	private final List<Result> results = new ArrayList<>();
	private final Map<String, Long> counts = new HashMap<>();
	private Latency latency;
	private boolean inResults;
	private boolean killed;
	private boolean wasReady;
	private boolean abandonedQueue;
	private String problem;
	private String cause;
	private String brokerError;

	private final Settings settings;
	/** Identifies the queue this client uses, or null if it uses none. */
	private final String queue;

	/** Starts a client. The settings must be fully merged and valid. */
	ClientProcess(Path sdkPerfLib, Path clientJar, Settings settings, String clientId) throws IOException {
		this.settings = settings;
		queue = CommandBuilder.usesQueue(settings) ? String.join("|", settings.host, settings.vpn, settings.queue) : null;
		List<String> args = CommandBuilder.build(settings, clientId);
		String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
		process = new ProcessBuilder(java, "-Xms64m", "-Xmx1024m",
				"-cp", clientJar + File.pathSeparator + sdkPerfLib.resolve("*"),
				"com.solace.sdkperfgui.client.SdkPerfClient")
				.redirectErrorStream(true).start();
		append("Running SDKPerf with: " + CommandBuilder.describe(args));
		append("");

		Thread reader = new Thread(this::readOutput, "client-output-" + process.pid());
		reader.setDaemon(true);
		reader.start();

		send(String.join("\n", args) + "\n\n");
	}

	/** Like Ctrl-C: SDKPerf cleans up and prints its final statistics, which takes a few seconds. */
	synchronized void stop(boolean keepQueue) {
		if (isActive() && state != State.STOPPING) {
			state = State.STOPPING;
			try {
				send(keepQueue ? "stop-keep-queue\n" : "stop\n");
			} catch (IOException e) {
				// it has just exited by itself
			}
		}
	}

	/** Last resort: loses the final statistics and leaves provisioned queues behind. */
	synchronized void kill() {
		killed = true;
		process.destroyForcibly();
	}

	synchronized boolean isActive() {
		return state != State.STOPPED && state != State.FAILED;
	}

	/** Active and not on its way out. */
	synchronized boolean isRunning() {
		return isActive() && state != State.STOPPING;
	}

	synchronized State state() {
		return state;
	}

	Settings settings() {
		return settings;
	}

	/** True once if this client created a queue and then ended without removing it. */
	synchronized boolean takeAbandonedQueue() {
		boolean result = abandonedQueue;
		abandonedQueue = false;
		return result;
	}

	/** Waits for the end; false if it takes too long or ends with an error. */
	boolean endsCleanly(long seconds) throws InterruptedException {
		return awaitExit(seconds) && process.exitValue() == 0;
	}

	String queue() {
		return queue;
	}

	synchronized Status status() {
		double sentRate = 0;
		double receivedRate = 0;
		if (isActive() && samples.size() > 1) {
			Sample first = samples.getFirst();
			Sample last = samples.getLast();
			double seconds = (last.nanos - first.nanos) / 1e9;
			sentRate = (last.sent - first.sent) / seconds;
			receivedRate = (last.received - first.received) / seconds;
		}
		String error = state != State.FAILED ? null
				: Stream.of(brokerError, cause, problem).filter(Objects::nonNull).findFirst()
						.orElse("SDKPerf ended with an error. See the log.");
		return new Status(state, sent, received, sentRate, receivedRate, exitCode, error, List.copyOf(results),
				counts.containsKey("checked") ? new Checks(counts.get("checked"), counts.get("outOfOrder"),
						counts.get("missing"), counts.get("duplicates")) : null, latency);
	}

	synchronized LogPage log(long from) {
		long skip = Math.max(0, from - linesDropped);
		return new LogPage(linesDropped + Math.min(skip, log.size()), linesDropped + log.size(),
				log.stream().skip(skip).toList());
	}

	boolean awaitExit(long seconds) throws InterruptedException {
		return process.waitFor(seconds, TimeUnit.SECONDS);
	}

	private void send(String text) throws IOException {
		OutputStream in = process.getOutputStream();
		in.write(text.getBytes(StandardCharsets.UTF_8));
		in.flush();
	}

	private void readOutput() {
		try (BufferedReader out = new BufferedReader(
				new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
			String line;
			while ((line = out.readLine()) != null) {
				accept(line);
			}
		} catch (IOException e) {
			append("Lost the client's output: " + e.getMessage());
		}
		finish();
	}

	private synchronized void accept(String line) {
		if (line.startsWith(STATS_PREFIX)) {
			for (String pair : line.substring(STATS_PREFIX.length()).split(" ")) {
				String[] kv = pair.split("=");
				counts.put(kv[0], Long.parseLong(kv[1]));
			}
			sent = counts.get("sent");
			received = counts.get("received");
			samples.addLast(new Sample(System.nanoTime(), sent, received));
			if (samples.size() > RATE_SAMPLES) {
				samples.removeFirst();
			}
			return;
		}
		if (line.startsWith(LATENCY_PREFIX)) {
			String[] parts = line.substring(LATENCY_PREFIX.length()).split("[ =]");
			latency = new Latency(Long.parseLong(parts[1]), Stream.of(parts[3].split(",")).map(Long::valueOf).toList());
			return;
		}
		if (state == State.STARTING && line.contains("Getting ready to start clients")) {
			state = State.RUNNING;
			// so that a backlog taken before the first count shows in the rate
			samples.addLast(new Sample(System.nanoTime(), 0, 0));
			wasReady = true;
		}
		noteResult(line);
		noteProblem(line);
		append(line);
	}

	private void noteResult(String line) {
		if (line.startsWith("Aggregate Stats")) {
			inResults = true;
		} else if (line.startsWith("==>")) {
			inResults = false;
		} else if (inResults) {
			Matcher m = RESULT.matcher(line.trim());
			// CPU usage is always 0, because measuring it would need an open management port
			if (m.matches() && !m.group(1).equals("CPU usage")) {
				results.add(new Result(m.group(1), m.group(2).replaceFirst("(?<=\\d) us$", " µs")));
				// messages can still arrive between the last live count and the end
				if (m.group(1).equals("Total Messages transmitted")) {
					sent = Long.parseLong(m.group(2));
				} else if (m.group(1).equals("Total Messages received across all subscribers")) {
					received = Long.parseLong(m.group(2));
				} else if (CHECK_TOTALS.containsKey(m.group(1)) && counts.containsKey("checked")) {
					counts.put(CHECK_TOTALS.get(m.group(1)), Long.parseLong(m.group(2)));
				}
			}
		}
	}

	/** SDKPerf reports failures as stack traces; the broker's own message or the root cause is what helps. */
	private void noteProblem(String line) {
		if (line.startsWith("E: ") || line.startsWith("Parsing failed.")) {
			problem = line;
		}
		if (line.contains("Exception")) {
			Matcher broker = BROKER_ERROR.matcher(line);
			if (broker.find()) {
				brokerError = broker.group();
			}
			Matcher root = CAUSE.matcher(line);
			if (root.find()) {
				cause = root.group(1);
			}
		}
	}

	private void finish() {
		int code;
		try {
			code = process.waitFor();
		} catch (InterruptedException e) {
			return;
		}
		synchronized (this) {
			exitCode = code;
			// being cut off on request is not a failure
			state = code == 0 || killed ? State.STOPPED : State.FAILED;
			abandonedQueue = code != 0 && wasReady && CommandBuilder.createsQueue(settings);
		}
	}

	private synchronized void append(String line) {
		log.addLast(line);
		if (log.size() > MAX_LOG_LINES) {
			log.removeFirst();
			linesDropped++;
		}
	}
}
