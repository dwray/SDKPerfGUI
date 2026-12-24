package com.solace.sdkperfgui.server;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import com.fasterxml.jackson.databind.ObjectMapper;

/** The current scenario and its running clients. */
final class ClientManager {
	/** Thrown for mistakes the user can correct. */
	static final class InvalidRequest extends RuntimeException {
		InvalidRequest(String message) {
			super(message);
		}
	}

	/** Shown instead of a stored password; sent back unchanged, it means "keep the password". */
	static final String MASK = "********";
	private static final ObjectMapper JSON = new ObjectMapper();
	private static final long MAX_WAIT_FOR_SUBSCRIBERS_NANOS = 15_000_000_000L;

	private final Path sdkPerfLib;
	private final Path clientJar;
	private final Map<String, ClientProcess> processes = new HashMap<>();
	/** Queues to remove once nothing is running, with the settings of the client that created them. */
	private final Map<String, Settings> keptQueues = new HashMap<>();
	/** Queues that could not be removed. */
	private final Map<String, Settings> leftoverQueues = new LinkedHashMap<>();
	private final List<ClientProcess> queueRemovers = new ArrayList<>();
	private Scenario scenario = new Scenario();
	/** Lets a stop during startAll prevent the publishers from starting. */
	private int stopAllCount;

	ClientManager(Path sdkPerfLib, Path clientJar) {
		this.sdkPerfLib = sdkPerfLib;
		this.clientJar = clientJar;
	}

	/** A copy that is safe to show or save: passwords and tokens are masked. */
	synchronized Scenario scenario() {
		Scenario copy = copy(scenario, Scenario.class);
		mask(copy.defaults);
		copy.clients.forEach(c -> mask(c.settings));
		return copy;
	}

	synchronized void load(Scenario next) {
		if (processes.values().stream().anyMatch(ClientProcess::isActive)) {
			throw new InvalidRequest("Stop all clients before loading a scenario.");
		}
		noteAbandonedQueues();
		Scenario loaded = new Scenario();
		if (next.defaults != null) {
			// a file must not be able to send the passwords you typed to another server
			List<ClientConfig> clients = next.clients == null ? List.of() : next.clients;
			String host = scenario.defaults.host;
			if (!Objects.equals(next.defaults.host, host)
					|| clients.stream().anyMatch(c -> c.settings != null && c.settings.host != null && !c.settings.host.equals(host))) {
				forget(next.defaults, false);
			}
			if (!Objects.equals(next.defaults.adminUrl, scenario.defaults.adminUrl)) {
				forget(next.defaults, true);
			}
			unmask(next.defaults, scenario.defaults);
			loaded.defaults = next.defaults.over(Settings.initialDefaults());
		}
		for (ClientConfig c : next.clients == null ? List.<ClientConfig>of() : next.clients) {
			ClientConfig old = scenario.clients.stream().filter(o -> o.id.equals(c.id)).findFirst().orElse(null);
			loaded.clients.add(newClient(c.name, c.settings, old == null ? null : old.settings));
		}
		processes.clear();
		scenario = loaded;
	}

	synchronized void setDefaults(Settings defaults) {
		unmask(defaults, scenario.defaults);
		scenario.defaults = defaults.over(Settings.initialDefaults());
	}

	synchronized ClientConfig add(String name, Settings settings) {
		ClientConfig client = newClient(name, settings, null);
		client.demo = demo();
		scenario.clients.add(client);
		return masked(client);
	}

	/** Opens a demo, replacing any other. The user's own clients are kept. With no clients, closes it. */
	synchronized void setDemo(String demo, List<ClientConfig> clients) {
		if (processes.values().stream().anyMatch(ClientProcess::isActive)) {
			throw new InvalidRequest("Stop all clients before changing scenario.");
		}
		scenario.clients.removeIf(c -> {
			boolean old = c.demo != null;
			if (old) {
				processes.remove(c.id);
			}
			return old;
		});
		for (ClientConfig c : clients == null ? List.<ClientConfig>of() : clients) {
			ClientConfig client = newClient(c.name, c.settings, null);
			client.demo = demo;
			scenario.clients.add(client);
		}
	}

	/** Makes the demo's clients the user's own. */
	synchronized void keepDemo() {
		scenario.clients.forEach(c -> c.demo = null);
	}

	synchronized ClientConfig update(String id, String name, Settings settings) {
		ClientConfig client = find(id);
		if (isActive(id)) {
			throw new InvalidRequest("Stop " + client.name + " before changing it.");
		}
		Settings next = settings == null ? new Settings() : settings;
		unmask(next, client.settings);
		client.settings = next;
		if (name != null && !name.isBlank()) {
			client.name = name;
		}
		return masked(client);
	}

	synchronized ClientConfig duplicate(String id) {
		ClientConfig original = find(id);
		ClientConfig client = newClient(original.name + " copy", copy(original.settings, Settings.class), null);
		client.demo = original.demo;
		scenario.clients.add(scenario.clients.indexOf(original) + 1, client);
		return masked(client);
	}

	synchronized void remove(String id) {
		ClientConfig client = find(id);
		if (isActive(id)) {
			throw new InvalidRequest("Stop " + client.name + " before removing it.");
		}
		noteAbandonedQueues();
		scenario.clients.remove(client);
		processes.remove(id);
	}

	/** Removes the clients on show, so with a demo open the user's own are safe. */
	synchronized void removeAll() {
		List<ClientConfig> all = shown();
		if (all.stream().anyMatch(c -> isActive(c.id))) {
			throw new InvalidRequest("Stop all clients before removing them.");
		}
		all.forEach(c -> remove(c.id));
	}

	/** What SDKPerf would be told for these settings, which need not have been saved yet. */
	synchronized CommandBuilder.Command command(String id, Settings settings) {
		return CommandBuilder.preview((settings == null ? new Settings() : settings).over(scenario.defaults), id == null ? "new" : id);
	}

	synchronized void start(String id) throws IOException {
		ClientConfig client = find(id);
		if (isActive(id)) {
			throw new InvalidRequest(client.name + " is already running.");
		}
		noteAbandonedQueues();
		Settings merged = client.settings.over(scenario.defaults);
		List<String> errors = CommandBuilder.validate(merged);
		if (!errors.isEmpty()) {
			throw new InvalidRequest(client.name + ": " + String.join(" ", errors));
		}
		if (CommandBuilder.usesQueue(merged)) {
			// it may be about to delete the queue this client wants
			awaitQueueRemovers();
		}
		ClientProcess process = new ClientProcess(sdkPerfLib, clientJar, merged, id);
		if (process.queue() != null && CommandBuilder.createsQueue(merged)) {
			keptQueues.remove(process.queue());
			leftoverQueues.remove(process.queue());
		}
		processes.put(id, process);
		if (merged.durationSeconds > 0) {
			CompletableFuture.delayedExecutor(merged.durationSeconds, TimeUnit.SECONDS).execute(() -> stop(process));
		}
	}

	synchronized void stop(String id) {
		find(id);
		ClientProcess process = processes.get(id);
		if (process != null) {
			stop(process);
		}
	}

	/**
	 * SDKPerf deletes a queue it created when it stops. That would cut off anyone else using it, and lose
	 * messages while a publisher is still running, so in those cases the queue stays for now.
	 */
	private synchronized void stop(ClientProcess process) {
		String queue = process.queue();
		boolean shared = queue != null && processes.values().stream()
				.anyMatch(other -> other != process && other.isRunning() && queue.equals(other.queue()));
		boolean stillFilling = queue != null && processes.values().stream()
				.anyMatch(other -> other != process && other.isRunning() && other.settings().role != Settings.Role.SUBSCRIBER);
		if (process.isRunning() && CommandBuilder.createsQueue(process.settings())) {
			if (shared || stillFilling) {
				keptQueues.put(queue, process.settings());
			} else {
				keptQueues.remove(queue);
			}
		}
		process.stop(shared || stillFilling);
	}

	/** Clients that crashed or were forced to stop did not get to remove their queues. */
	private void noteAbandonedQueues() {
		processes.values().stream().filter(ClientProcess::takeAbandonedQueue)
				.forEach(p -> keptQueues.put(p.queue(), p.settings()));
	}

	/** Once nothing is running, removes the queues that clients could not remove themselves. */
	private synchronized void removeKeptQueues() {
		noteAbandonedQueues();
		if (keptQueues.isEmpty() || processes.values().stream().anyMatch(ClientProcess::isRunning)) {
			return;
		}
		keptQueues.forEach((queue, settings) -> {
			// SDKPerf can only remove a queue as a subscriber to it, so run one briefly
			Settings s = copy(settings, Settings.class);
			s.role = Settings.Role.SUBSCRIBER;
			s.connections = 1;
			s.retries = 0;
			s.subscriberDelayMs = 0;
			s.replyMode = false;
			try {
				ClientProcess remover = new ClientProcess(sdkPerfLib, clientJar, s, "cleanup");
				queueRemovers.add(remover);
				Thread thread = new Thread(() -> {
					while (remover.state() == ClientProcess.State.STARTING) {
						LockSupport.parkNanos(50_000_000L);
					}
					remover.stop(false);
					try {
						if (!remover.endsCleanly(15)) {
							remover.kill();
							synchronized (this) {
								leftoverQueues.put(queue, settings);
							}
						}
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
					}
				}, "queue-remover");
				thread.setDaemon(true);
				thread.start();
			} catch (IOException e) {
				System.err.println("Could not remove queue " + s.queue + ": " + e.getMessage());
			}
		});
		keptQueues.clear();
	}

	record Leftover(String queue, String host, String vpn) {
	}

	synchronized List<Leftover> leftoverQueues() {
		return leftoverQueues.values().stream().map(s -> new Leftover(s.queue, s.host, s.vpn)).toList();
	}

	synchronized void retryLeftoverQueues() {
		keptQueues.putAll(leftoverQueues);
		leftoverQueues.clear();
		removeKeptQueues();
	}

	synchronized void ignoreLeftoverQueues() {
		leftoverQueues.clear();
	}

	private void awaitQueueRemovers() {
		queueRemovers.forEach(remover -> {
			try {
				remover.awaitExit(5);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		});
		queueRemovers.clear();
	}

	synchronized void kill(String id) {
		find(id);
		ClientProcess process = processes.get(id);
		if (process != null) {
			process.kill();
		}
	}

	/**
	 * Starts subscribers, then publishers once the subscribers are ready. Messages published before a queue
	 * exists and has its topic subscription would be lost. Returns problems with clients that could not start.
	 */
	List<String> startAll() throws IOException {
		List<String> problems = new ArrayList<>();
		int stopsBefore;
		synchronized (this) {
			stopsBefore = stopAllCount;
			startEach(false, problems);
		}
		long deadline = System.nanoTime() + MAX_WAIT_FOR_SUBSCRIBERS_NANOS;
		while (isAnyStarting() && System.nanoTime() < deadline) {
			LockSupport.parkNanos(50_000_000L);
		}
		synchronized (this) {
			if (stopAllCount == stopsBefore) {
				List<String> notReady = queueSubscribersNotReady();
				if (notReady.isEmpty()) {
					startEach(true, problems);
				} else if (shown().stream().anyMatch(this::publishesOnly)) {
					problems.add("Publishers were not started, because their messages could be lost: "
							+ String.join(", ", notReady) + " could not receive from its queue.");
				}
			}
		}
		return problems;
	}

	private void startEach(boolean publishers, List<String> problems) throws IOException {
		for (ClientConfig client : shown()) {
			if (publishesOnly(client) == publishers && !isActive(client.id)) {
				try {
					start(client.id);
				} catch (InvalidRequest e) {
					problems.add(e.getMessage());
				}
			}
		}
	}

	private List<String> queueSubscribersNotReady() {
		return shown().stream()
				.filter(c -> CommandBuilder.usesQueue(c.settings.over(scenario.defaults)))
				.filter(c -> !processes.containsKey(c.id) || processes.get(c.id).state() != ClientProcess.State.RUNNING)
				.map(c -> c.name).toList();
	}

	/** The demo's clients if a demo is open, otherwise the user's own. */
	private List<ClientConfig> shown() {
		String demo = demo();
		return scenario.clients.stream().filter(c -> Objects.equals(c.demo, demo)).toList();
	}

	private String demo() {
		return scenario.clients.stream().map(c -> c.demo).filter(Objects::nonNull).findFirst().orElse(null);
	}

	private synchronized boolean isAnyStarting() {
		return processes.values().stream().anyMatch(p -> p.state() == ClientProcess.State.STARTING);
	}

	synchronized void stopAll() {
		stopAllCount++;
		// publishers first, so that the last client to stop is a subscriber, which removes the queue
		scenario.clients.stream()
				.sorted((a, b) -> Boolean.compare(publishesOnly(b), publishesOnly(a)))
				.map(client -> processes.get(client.id)).filter(Objects::nonNull).forEach(this::stop);
	}

	synchronized Map<String, ClientProcess.Status> statuses() {
		removeKeptQueues();
		Map<String, ClientProcess.Status> result = new LinkedHashMap<>();
		for (ClientConfig client : scenario.clients) {
			ClientProcess process = processes.get(client.id);
			result.put(client.id, process == null
					? ClientProcess.Status.IDLE
					: process.status());
		}
		return result;
	}

	synchronized ClientProcess.LogPage log(String id, long from) {
		find(id);
		ClientProcess process = processes.get(id);
		return process == null ? new ClientProcess.LogPage(0, 0, List.of()) : process.log(from);
	}

	/** Stops everything cleanly, forcing only clients that take too long. */
	void shutdown() {
		List<ClientProcess> all;
		synchronized (this) {
			stopAll();
			removeKeptQueues();
			all = new ArrayList<>(processes.values());
			all.addAll(queueRemovers);
		}
		long deadline = System.nanoTime() + 10_000_000_000L;
		for (ClientProcess process : all) {
			try {
				if (!process.awaitExit(Math.max(0, (deadline - System.nanoTime()) / 1_000_000_000L))) {
					process.kill();
				}
			} catch (InterruptedException e) {
				process.kill();
			}
		}
	}

	private boolean publishesOnly(ClientConfig client) {
		return client.settings.over(scenario.defaults).role == Settings.Role.PUBLISHER;
	}

	private boolean isActive(String id) {
		ClientProcess process = processes.get(id);
		return process != null && process.isActive();
	}

	private ClientConfig find(String id) {
		return scenario.clients.stream().filter(c -> c.id.equals(id)).findFirst()
				.orElseThrow(() -> new NoSuchElementException("No such client."));
	}

	private static ClientConfig newClient(String name, Settings settings, Settings previous) {
		ClientConfig client = new ClientConfig();
		client.id = UUID.randomUUID().toString().substring(0, 8);
		client.name = name == null || name.isBlank() ? "Client" : name;
		client.settings = settings == null ? new Settings() : settings;
		unmask(client.settings, previous);
		return client;
	}

	private static ClientConfig masked(ClientConfig client) {
		ClientConfig copy = copy(client, ClientConfig.class);
		mask(copy.settings);
		return copy;
	}

	private static void mask(Settings s) {
		if (s.password != null && !s.password.isEmpty()) {
			s.password = MASK;
		}
		if (s.restToken != null && !s.restToken.isEmpty()) {
			s.restToken = MASK;
		}
		if (s.adminPassword != null && !s.adminPassword.isEmpty()) {
			s.adminPassword = MASK;
		}
	}

	private static void unmask(Settings next, Settings previous) {
		if (MASK.equals(next.password)) {
			next.password = previous == null ? null : previous.password;
		}
		if (MASK.equals(next.restToken)) {
			next.restToken = previous == null ? null : previous.restToken;
		}
		if (MASK.equals(next.adminPassword)) {
			next.adminPassword = previous == null ? null : previous.adminPassword;
		}
	}

	/** Drops references to stored secrets. */
	private static void forget(Settings s, boolean admin) {
		if (admin) {
			s.adminPassword = MASK.equals(s.adminPassword) ? null : s.adminPassword;
		} else {
			s.password = MASK.equals(s.password) ? null : s.password;
			s.restToken = MASK.equals(s.restToken) ? null : s.restToken;
		}
	}

	/** Where to read queue depths, or null if there is nothing to read or no admin address. */
	synchronized QueueDepths.Request depthsRequest() {
		Settings d = scenario.defaults;
		if (d.adminUrl == null || d.adminUrl.isBlank()) {
			return null;
		}
		boolean busy = processes.values().stream().anyMatch(ClientProcess::isActive);
		List<QueueDepths.Queue> queues = shown().stream().map(c -> c.settings.over(d))
				.filter(s -> CommandBuilder.usesQueue(s) && Objects.equals(s.host, d.host))
				.map(s -> new QueueDepths.Queue(s.vpn, s.queue)).distinct().toList();
		return !busy || queues.isEmpty() ? null : new QueueDepths.Request(d.adminUrl, d.adminUsername, d.adminPassword, queues);
	}

	private static <T> T copy(T value, Class<T> type) {
		return JSON.convertValue(JSON.valueToTree(value), type);
	}
}
