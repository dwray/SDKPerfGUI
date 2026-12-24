package com.solace.sdkperfgui.client;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import com.solacesystems.pubsub.sdkperf.SDKPerf_java;
import com.solacesystems.pubsub.sdkperf.config.RuntimeProperties;
import com.solacesystems.pubsub.sdkperf.core.AbstractClientCollection;
import com.solacesystems.pubsub.sdkperf.core.Constants.ToolMode;
import com.solacesystems.pubsub.sdkperf.core.GenericStatType;
import com.solacesystems.pubsub.sdkperf.core.PerfStats;
import com.solacesystems.pubsub.sdkperf.core.PerfStats.PerfStatType;
import com.solacesystems.pubsub.sdkperf.core.RtrperfClientCollection;
import com.solacesystems.pubsub.sdkperf.core.SdkperfClientCollection;
import com.solacesystems.pubsub.sdkperf.util.MutableLong;

/**
 * Runs the unmodified SDKPerf main class as a child process of the GUI.
 *
 * The parent talks to it over the process's own streams, so no ports are opened:
 * <ul>
 * <li>stdout carries SDKPerf's normal output, plus count lines starting with {@link #STATS_PREFIX}.</li>
 * <li>stdin first carries the SDKPerf arguments, one per line, ended by an empty line. This keeps
 * passwords off the command line, where other users could see them.</li>
 * <li>stdin then accepts "stop", or "stop-keep-queue" to leave a queue it provisioned
 * in place because other clients are using it. End of input means the parent has gone, and also stops the client.</li>
 * </ul>
 * Stopping calls System.exit, the equivalent of Ctrl-C: SDKPerf's shutdown hook then cleans up
 * and prints the final statistics.
 */
public final class SdkPerfClient {

	public static final String STATS_PREFIX = "@@stats ";
	/** Followed by the latency histogram so far. */
	public static final String LATENCY_PREFIX = "@@latency ";
	private static final int LATENCY_BARS = 30;
	private static final long STATS_INTERVAL_MS = 500;

	private SdkPerfClient() {
	}

	public static void main(String[] args) throws Exception {
		BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
		List<String> sdkPerfArgs = new ArrayList<>();
		String line;
		while ((line = in.readLine()) != null && !line.isEmpty()) {
			sdkPerfArgs.add(line);
		}

		RuntimeProperties props = SDKPerf_java.generateRuntimeProperties(sdkPerfArgs.toArray(new String[0]));
		if (props == null) {
			System.exit(1);
		}

		// Listen before connecting, so a client that is stuck connecting can still be stopped.
		startDaemon("stop-listener", () -> awaitStop(in, props));

		// SDKPerf only installs its shutdown hook when it believes it was started from its own main.
		Field fromMain = SDKPerf_java.class.getDeclaredField("fromMain");
		fromMain.setAccessible(true);
		fromMain.setBoolean(null, true);

		AbstractClientCollection clients = props.getProperty(RuntimeProperties.TOOL_MODE) == ToolMode.SDKPERF
				? new SdkperfClientCollection(props, (com.solacesystems.common.util.CPUUsage) null)
				: new RtrperfClientCollection(props, (com.solacesystems.common.util.CPUUsage) null);

		boolean checking = props.getBooleanProperty(RuntimeProperties.WANT_ORDER_CHECK);
		startDaemon("stats-reporter", () -> reportStats(clients, checking));

		// SDKPerf's ReturnCode enum is private, so compare by name.
		Object result = new SDKPerf_java(props, clients).run(true);
		System.exit("FAILURE".equals(String.valueOf(result)) ? 1 : 0);
	}

	private static void awaitStop(BufferedReader in, RuntimeProperties props) {
		try {
			String line;
			while ((line = in.readLine()) != null && !line.equals("stop")) {
				if (line.equals("stop-keep-queue")) {
					// what -nsr does, but decided now rather than when the client was started
					props.setProperty(RuntimeProperties.WANT_REMOVE_SUBSCRIBER, false);
					break;
				}
			}
		} catch (IOException e) {
			// treat a broken pipe like end of input
		}
		System.exit(0);
	}

	/** Daemon threads keep running during shutdown hooks, so counts stay live while SDKPerf drains. */
	private static void reportStats(AbstractClientCollection clients, boolean checking) {
		while (true) {
			try {
				long sent = clients.getSdkStat(GenericStatType.TOTAL_MSGS_SENT, AbstractClientCollection.ALL_CLIENT_INDEX);
				// messages processed, as in the final statistics; TOTAL_MSGS_RECVED would include those the
				// API has only buffered, which makes a slow subscriber look fast
				PerfStats rx = clients.getRxStats(AbstractClientCollection.ALL_CLIENT_INDEX);
				String line = STATS_PREFIX + "sent=" + sent + " received=" + rx.getStat(PerfStatType.NUM_MSGS_RECV);
				System.out.println(checking ? line + orderCheck(rx) : line);
				String latency = latency(rx);
				if (latency != null) {
					System.out.println(LATENCY_PREFIX + latency);
				}
			} catch (Exception e) {
				// not readable while clients are being created or destroyed; try again next time
			}
			try {
				Thread.sleep(STATS_INTERVAL_MS);
			} catch (InterruptedException e) {
				return;
			}
		}
	}

	/** The same sums as SDKPerf's "Message Order Check Summary", which it only prints at the end. */
	private static String orderCheck(PerfStats rx) {
		long outOfOrder = 0;
		long missing = 0;
		long duplicates = 0;
		for (PerfStats.SingleStreamOrderCheckingData stream : rx.getOrderData().values()) {
			outOfOrder += stream.oooMsgIds.size();
			missing += stream.lostMsgIds.size();
			duplicates += stream.dupMsgIds.size();
		}
		return " checked=" + rx.getStat(PerfStatType.NUM_MSGS_ORDER_CHECKED) + " outOfOrder=" + outOfOrder
				+ " missing=" + missing + " duplicates=" + duplicates;
	}

	/**
	 * SDKPerf counts messages in thousands of narrow buckets. This groups them into bars that reach a little past the
	 * 99th percentile, and a last one for everything slower.
	 */
	private static String latency(PerfStats rx) {
		List<MutableLong> buckets = rx.getLatencyBuckets();
		long total = 0;
		for (MutableLong bucket : buckets) {
			total += bucket.longValue();
		}
		if (total == 0) {
			return null;
		}
		int covered = 0;
		for (long seen = 0; seen < total * 0.99; covered++) {
			seen += buckets.get(covered).longValue();
		}
		int group = Math.max(1, (int) Math.ceil(covered * 1.2 / LATENCY_BARS));
		long[] bars = new long[LATENCY_BARS + 1];
		for (int i = 0; i < buckets.size(); i++) {
			bars[Math.min(i / group, LATENCY_BARS)] += buckets.get(i).longValue();
		}
		return "width=" + Math.round(rx.getLatencyBucketSize() * group) + " counts="
				+ LongStream.of(bars).mapToObj(Long::toString).collect(Collectors.joining(","));
	}

	private static void startDaemon(String name, Runnable body) {
		Thread thread = new Thread(body, name);
		thread.setDaemon(true);
		thread.start();
	}
}
