package com.solace.sdkperfgui.server;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import com.solace.sdkperfgui.server.ClientProcess.State;
import com.solace.sdkperfgui.server.Settings.*;

/**
 * Real clients against a real broker. Run with -Dbroker.host=localhost:55554, plus -Dbroker.mqtt and
 * -Dbroker.rest if those ports are not 1883 and 9000. The "default" VPN must accept any user.
 */
@EnabledIfSystemProperty(named = "broker.host", matches = ".+")
@Execution(ExecutionMode.CONCURRENT)
class BrokerTest {
	private ClientManager manager;

	@BeforeEach
	void setUp() {
		manager = new ClientManager(Path.of(System.getProperty("sdkperf.lib")), Path.of(System.getProperty("client.jar")));
		Settings d = Settings.initialDefaults();
		d.host = System.getProperty("broker.host");
		d.mqttPort = Integer.getInteger("broker.mqtt", 1883);
		d.restPort = Integer.getInteger("broker.rest", 9000);
		d.messageRate = 100;
		d.messageCount = 1_000_000L;
		d.password = "not-a-real-password";
		manager.setDefaults(d);
	}

	@AfterEach
	void tearDown() {
		manager.shutdown();
	}

	private String add(Consumer<Settings> change) {
		Settings s = new Settings();
		change.accept(s);
		return manager.add("test", s).id;
	}

	private ClientProcess.Status status(String id) {
		return manager.statuses().get(id);
	}

	private String log(String id) {
		return String.join("\n", manager.log(id, 0).lines());
	}

	private void await(String what, String id, BooleanSupplier condition) throws Exception {
		long end = System.nanoTime() + 25_000_000_000L;
		while (!condition.getAsBoolean()) {
			assertTrue(System.nanoTime() < end, "Timed out: " + what + " " + status(id) + "\n" + log(id));
			Thread.sleep(100);
		}
	}

	/** Runs both clients, stops them mid-run, and checks that nothing was lost, statistics included. */
	private void exchange(String pub, String sub) throws Exception {
		manager.start(sub);
		await("subscriber running", sub, () -> status(sub).state() == State.RUNNING);
		Thread.sleep(1500);
		manager.start(pub);
		await("messages arriving", sub, () -> status(sub).received() > 100);
		manager.stop(pub);
		await("publisher stopped", pub, () -> status(pub).state() == State.STOPPED);
		Thread.sleep(500);
		manager.stop(sub);
		await("subscriber stopped", sub, () -> status(sub).state() == State.STOPPED);

		assertTrue(log(pub).contains("Total Messages transmitted = " + status(pub).sent()), log(pub));
		assertTrue(log(sub).contains("Total Messages received across all subscribers = " + status(sub).received()), log(sub));
		assertEquals(status(pub).sent(), status(sub).received());
		assertFalse(log(pub).contains("not-a-real-password"), "password in log");
	}

	@Test
	void directTopic() throws Exception {
		exchange(add(s -> s.topic = "t/direct"),
				add(s -> { s.role = Role.SUBSCRIBER; s.topic = "t/direct"; }));
	}

	@Test
	void persistentTopic() throws Exception {
		exchange(add(s -> { s.topic = "t/pers"; s.delivery = Delivery.PERSISTENT; }),
				add(s -> { s.role = Role.SUBSCRIBER; s.topic = "t/pers"; s.delivery = Delivery.PERSISTENT; }));
	}

	@Test
	void provisionedQueueInQuietMode() throws Exception {
		Consumer<Settings> q = s -> {
			s.topic = "t/queue";
			s.fromQueue = true;
			s.queue = "sdkperfgui-test";
			s.delivery = Delivery.PERSISTENT;
			s.quiet = true;
		};
		exchange(add(q), add(q.andThen(s -> s.role = Role.SUBSCRIBER)));
	}

	/** Start All must not let publishers get ahead of the queues, and each queue gets every message. */
	@Test
	void twoQueuesOnOneTopicMissNothing() throws Exception {
		String pub = add(s -> { s.topic = "t/fan/1"; s.delivery = Delivery.PERSISTENT; });
		String one = add(s -> { s.role = Role.SUBSCRIBER; s.topic = "t/fan/1"; s.fromQueue = true; s.queue = "sdkperfgui-fan1"; });
		String two = add(s -> { s.role = Role.SUBSCRIBER; s.topic = "t/fan/>"; s.fromQueue = true; s.queue = "sdkperfgui-fan2"; });
		assertEquals(java.util.List.of(), manager.startAll());
		await("messages arriving", two, () -> status(two).received() > 100);
		manager.stop(pub);
		await("publisher stopped", pub, () -> status(pub).state() == State.STOPPED);
		await("all received", one, () -> status(one).received() == status(pub).sent());
		await("all received", two, () -> status(two).received() == status(pub).sent());
	}

	/** Messages wait in the queue while its only subscriber is away, and the queue goes when everything has stopped. */
	@Test
	void queueWaitsForItsSubscriberWhileThePublisherRuns() throws Exception {
		Consumer<Settings> q = s -> { s.role = Role.SUBSCRIBER; s.topic = "t/wait"; s.fromQueue = true; s.queue = "sdkperfgui-wait"; };
		String pub = add(s -> { s.topic = "t/wait"; s.delivery = Delivery.PERSISTENT; });
		String sub = add(q);
		assertEquals(java.util.List.of(), manager.startAll());
		await("messages arriving", sub, () -> status(sub).received() > 50);
		manager.stop(sub);
		await("subscriber stopped", sub, () -> status(sub).state() == State.STOPPED);
		long first = status(sub).received();
		Thread.sleep(1000);
		manager.start(sub);
		await("messages arriving again", sub, () -> status(sub).received() > 100);
		manager.stop(pub);
		await("publisher stopped", pub, () -> status(pub).state() == State.STOPPED);
		await("nothing lost", sub, () -> first + status(sub).received() == status(pub).sent());

		// now leave it behind, and let the publisher be the last to go
		manager.start(pub);
		await("publishing", pub, () -> status(pub).sent() > 50);
		manager.stop(sub);
		await("subscriber stopped", sub, () -> status(sub).state() == State.STOPPED);
		manager.stop(pub);
		await("publisher stopped", pub, () -> status(pub).state() == State.STOPPED);
		String late = add(q.andThen(s -> s.provisionQueue = false));
		manager.start(late);
		await("queue is gone", late, () -> status(late).state() == State.FAILED);
	}

	/** A client that is forced to stop cannot remove its queue, so the app does. */
	@Test
	void removesTheQueueOfAClientThatWasForcedToStop() throws Exception {
		Consumer<Settings> q = s -> { s.role = Role.SUBSCRIBER; s.topic = "t/forced"; s.fromQueue = true; s.queue = "sdkperfgui-forced"; };
		String sub = add(q);
		String late = add(q.andThen(s -> s.provisionQueue = false));
		manager.start(sub);
		await("running", sub, () -> status(sub).state() == State.RUNNING);
		manager.kill(sub);
		await("stopped", sub, () -> status(sub).state() == State.STOPPED);
		manager.start(late);
		await("queue is gone", late, () -> status(late).state() == State.FAILED);
		assertEquals(java.util.List.of(), manager.leftoverQueues());
	}

	/** Needs -Dbroker.admin=http://localhost:8080, with the login admin/admin. */
	@Test
	@EnabledIfSystemProperty(named = "broker.admin", matches = ".+")
	void readsQueueDepths() throws Exception {
		String sub = add(s -> { s.role = Role.SUBSCRIBER; s.topic = "t/depth"; s.fromQueue = true; s.queue = "sdkperfgui/depth 1"; });
		String pub = add(s -> { s.topic = "t/depth"; s.delivery = Delivery.PERSISTENT; });
		assertNull(manager.depthsRequest());
		Settings d = manager.scenario().defaults;
		d.adminUrl = System.getProperty("broker.admin") + "/";
		d.adminUsername = "admin";
		d.adminPassword = "admin";
		manager.setDefaults(d);
		assertEquals(java.util.List.of(), manager.startAll());
		manager.stop(sub);
		await("messages waiting", pub, () -> status(pub).sent() > 200);
		QueueDepths depths = new QueueDepths(() -> null);
		QueueDepths.Depths now = depths.read(manager.depthsRequest());
		assertTrue(now.queues().get("sdkperfgui/depth 1") > 50, now.toString());
		QueueDepths.Request r = manager.depthsRequest();
		assertNotNull(depths.read(new QueueDepths.Request(r.url(), "admin", "wrong", r.queues())).error());
		assertEquals(new QueueDepths.Depths(java.util.Map.of(), null), depths.read(new QueueDepths.Request(
				r.url(), "admin", "admin", java.util.List.of(new QueueDepths.Queue("default", "no-such-queue")))));
	}

	@Test
	void maximumRate() throws Exception {
		String sub = add(s -> { s.role = Role.SUBSCRIBER; s.topic = "t/max"; });
		String pub = add(s -> { s.topic = "t/max"; s.maxRate = true; s.durationSeconds = 3; });
		assertEquals(java.util.List.of(), manager.startAll());
		await("timed stop", pub, () -> status(pub).state() == State.STOPPED);
		assertTrue(status(pub).sent() > 1000, status(pub).toString());
		await("nothing lost", sub, () -> status(sub).received() == status(pub).sent());
	}

	@Test
	void publishersWaitForQueuesThatFail() throws Exception {
		String pub = add(s -> s.topic = "t/none");
		String sub = add(s -> { s.role = Role.SUBSCRIBER; s.fromQueue = true; s.queue = "does-not-exist-either"; s.provisionQueue = false; });
		assertTrue(manager.startAll().toString().contains("Publishers were not started"));
		assertEquals(State.FAILED, status(sub).state());
		assertEquals(State.STOPPED, status(pub).state());
	}

	@Test
	void mqttQos1() throws Exception {
		Consumer<Settings> m = s -> { s.topic = "t/mqtt"; s.protocol = Protocol.MQTT; s.qos = 1; s.cleanSession = true; };
		exchange(add(m), add(m.andThen(s -> s.role = Role.SUBSCRIBER)));
	}

	@Test
	void mqtt5() throws Exception {
		Consumer<Settings> m = s -> { s.topic = "t/mqtt5"; s.protocol = Protocol.MQTT5; s.cleanSession = true; };
		exchange(add(m), add(m.andThen(s -> s.role = Role.SUBSCRIBER)));
	}

	/** Several publishers, connections and protocols at once must not look like repeated or disordered messages. */
	@Test
	void orderCheckAcrossProtocols() throws Exception {
		Consumer<Settings> checked = s -> { s.orderCheck = true; s.topic = "t/check/1"; };
		String sub = add(checked.andThen(s -> { s.role = Role.SUBSCRIBER; s.topic = "t/check/>"; }));
		String[] pubs = {add(checked.andThen(s -> s.connections = 2)), add(checked.andThen(s -> s.protocol = Protocol.MQTT)),
				add(checked.andThen(s -> { s.protocol = Protocol.REST; s.restChunked = true; }))};
		assertEquals(java.util.List.of(), manager.startAll());
		for (String pub : pubs) {
			await("publishing", pub, () -> status(pub).sent() > 100);
		}
		// the live counts, and a restarted publisher must not look like repeats either
		manager.stop(pubs[0]);
		await("publisher stopped", pubs[0], () -> status(pubs[0]).state() == State.STOPPED);
		long before = status(sub).received();
		manager.start(pubs[0]);
		await("publishing again", sub, () -> status(sub).received() > before + 500);
		ClientProcess.Checks live = status(sub).checks();
		assertTrue(live.checked() > 500, live.toString());
		manager.stop(sub);
		await("subscriber stopped", sub, () -> status(sub).state() == State.STOPPED);
		assertEquals(new ClientProcess.Checks(status(sub).received(), 0, 0, 0), status(sub).checks());
	}

	@Test
	void willIsSentOnlyWhenCutOff() throws Exception {
		Consumer<Settings> m = s -> { s.protocol = Protocol.MQTT5; s.qos = 1; s.cleanSession = true; };
		String watcher = add(m.andThen(s -> { s.role = Role.SUBSCRIBER; s.topic = "t/will"; }));
		String sensor = add(m.andThen(s -> {
			s.topic = "t/sensor"; s.willTopic = "t/will"; s.willQos = 1; s.sessionExpirySeconds = 0L; s.receiveMaximum = 20;
			s.maxPacketSize = 100_000; s.willExpirySeconds = 30; s.willContentType = "text/plain";
		}));
		assertEquals(java.util.List.of(), manager.startAll());
		await("publishing", sensor, () -> status(sensor).sent() > 50);
		manager.stop(sensor);
		await("stopped", sensor, () -> status(sensor).state() == State.STOPPED);
		Thread.sleep(1000);
		assertEquals(0, status(watcher).received());
		manager.start(sensor);
		await("publishing", sensor, () -> status(sensor).sent() > 50);
		manager.kill(sensor);
		await("will received", watcher, () -> status(watcher).received() == 1);
		await("cut off is not a failure", sensor, () -> status(sensor).state() == State.STOPPED);
	}

	@Test
	void restToJcsmp() throws Exception {
		exchange(add(s -> { s.topic = "t/rest"; s.protocol = Protocol.REST; }),
				add(s -> { s.role = Role.SUBSCRIBER; s.topic = "t/rest"; }));
	}

	@Test
	void latencyInOneClient() throws Exception {
		String id = add(s -> { s.role = Role.BOTH; s.topic = "t/lat"; s.latency = true; s.latencyStats = true; s.durationSeconds = 8; });
		manager.start(id);
		await("timed stop", id, () -> status(id).state() == State.STOPPED);
		assertEquals(status(id).sent(), status(id).received());
		ClientProcess.Latency histogram = status(id).latency();
		assertTrue(histogram.barMicros() > 0 && histogram.counts().stream().mapToLong(n -> n).sum() > 100, String.valueOf(histogram));
		assertTrue(status(id).results().stream().anyMatch(r -> r.label().equals("Average latency for subs")
				&& r.value().endsWith("µs")), status(id).toString());
	}

	/** Each subscriber provisions the shared queue, and must not take it away from the others when it stops. */
	@Test
	void stoppingOneQueueSubscriberLeavesTheOthersRunning() throws Exception {
		Consumer<Settings> q = s -> {
			s.topic = "t/shared";
			s.fromQueue = true;
			s.queue = "sdkperfgui-shared";
			s.delivery = Delivery.PERSISTENT;
			s.exclusiveQueue = false;
		};
		String pub = add(q);
		String one = add(q.andThen(s -> s.role = Role.SUBSCRIBER));
		String two = add(q.andThen(s -> s.role = Role.SUBSCRIBER));
		assertEquals(java.util.List.of(), manager.startAll());
		await("both receiving", two, () -> status(one).received() > 50 && status(two).received() > 50);
		manager.stop(one);
		await("one stopped", one, () -> status(one).state() == State.STOPPED);
		assertTrue(log(one).contains("across all subscribers = " + status(one).received() + "\n"),
				status(one) + "\n" + log(one));
		long before = status(two).received();
		await("still receiving", two, () -> status(two).received() > before + 300);
		assertEquals(State.RUNNING, status(pub).state(), log(pub));

		// once nobody is using it, the queue goes
		manager.stopAll();
		await("all stopped", two, () -> status(two).state() == State.STOPPED && status(pub).state() == State.STOPPED);
		String late = add(q.andThen(s -> { s.role = Role.SUBSCRIBER; s.provisionQueue = false; }));
		manager.start(late);
		await("queue is gone", late, () -> status(late).state() == State.FAILED);
	}

	@Test
	void slowSubscriberShowsWhatItHasProcessed() throws Exception {
		String slow = add(s -> { s.role = Role.SUBSCRIBER; s.topic = "t/slow"; s.subscriberDelayMs = 100; });
		String pub = add(s -> s.topic = "t/slow");
		manager.startAll();
		await("publishing", pub, () -> status(pub).sent() > 400);
		assertTrue(status(slow).received() > 5 && status(slow).received() < 100, status(slow).toString());
	}

	@Test
	void explainsWhyAClientFailed() throws Exception {
		String id = add(s -> s.vpn = "no-such-vpn");
		manager.start(id);
		await("failure", id, () -> status(id).state() == State.FAILED);
		assertTrue(status(id).error().contains("Message VPN Not Allowed"), status(id).error());
	}

	@Test
	void missingQueueFails() throws Exception {
		String id = add(s -> {
			s.role = Role.SUBSCRIBER;
			s.fromQueue = true;
			s.queue = "does-not-exist";
			s.provisionQueue = false;
		});
		manager.start(id);
		await("failure", id, () -> status(id).state() == State.FAILED);
	}
}
