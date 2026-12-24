package com.solace.sdkperfgui.server;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Client settings. A null field means "not set here", so it is inherited from the scenario's defaults. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class Settings {
	public enum Role { PUBLISHER, SUBSCRIBER, BOTH }
	public enum Protocol { JCSMP, MQTT, MQTT5, REST }
	public enum Delivery { DIRECT, PERSISTENT }

	public Role role;
	public Protocol protocol;

	// connection
	public String host;
	public Integer mqttPort;
	public Integer restPort;
	public String vpn;
	public String username;
	public String password;
	public Boolean tls;
	public Integer retries;
	/** SDKPerf connections inside this one process (-cc). */
	public Integer connections;

	// the broker's admin interface, used only to read queue depths; shared settings only
	public String adminUrl;
	public String adminUsername;
	public String adminPassword;

	// topic and delivery
	/** What to publish to or subscribe to. For a queue subscriber, the subscription added to its queue. */
	public String topic;
	public Delivery delivery;
	public Integer qos;

	// publishing
	public Long messageCount;
	/** Send as fast as possible, ignoring messageRate. */
	public Boolean maxRate;
	public Integer messageRate;
	public Integer messageSize;
	public Boolean xmlPayload;
	public Integer cos;
	public Boolean deliverToOne;
	public Boolean requestReply;

	// subscribing
	public Integer subscriberDelayMs;
	public Boolean replyMode;
	/** Receive through a queue that subscribes to the topic. Publishers always send to topics. */
	public Boolean fromQueue;
	public String queue;
	/** Create the queue and its topic subscription, and remove them afterwards. */
	public Boolean provisionQueue;
	public Boolean exclusiveQueue;
	public Boolean browse;
	public Boolean deliverAlways;
	public Boolean callbackOnReactor;

	// output and measurement
	public Boolean showMessages;
	public Boolean quiet;
	public Boolean orderCheck;
	public Boolean latency;
	public Boolean latencyStats;
	public Integer latencyGranularity;
	public Integer latencyBuckets;
	public Integer latencyWarmupSeconds;
	/** Stop automatically after this long. 0 means never. */
	public Integer durationSeconds;

	// MQTT
	public Boolean cleanSession;
	/** The broker keeps the last message on the topic for later subscribers, if it has retain enabled. */
	public Boolean mqttRetain;
	public String willTopic;
	public Integer willSize;
	public Integer willQos;
	public Boolean willRetain;

	// MQTT 5 only; null leaves the choice to the API or broker
	public Long sessionExpirySeconds;
	public Integer receiveMaximum;
	public Integer maxPacketSize;
	public Integer willExpirySeconds;
	public String willContentType;

	// REST
	public String restClientMode;
	public Integer restReplyWaitMs;
	public String restLocalIps;
	public String restListenPorts;
	public Boolean restChunked;
	/** Sent as a bearer token. A secret, like the password. */
	public String restToken;
	/** What a REST subscriber answers, as code,percentage pairs, e.g. 200,90,500,10. Null means always 200. */
	public String restResponses;

	private static final ObjectMapper JSON = new ObjectMapper();

	static Settings initialDefaults() {
		Settings s = new Settings();
		s.role = Role.PUBLISHER;
		s.protocol = Protocol.JCSMP;
		s.host = "localhost:55554";
		s.mqttPort = 1883;
		s.restPort = 9000;
		s.vpn = "default";
		s.username = "default";
		s.retries = 10;
		s.connections = 1;
		s.topic = "topic/TopicDemo";
		s.delivery = Delivery.DIRECT;
		s.qos = 0;
		s.messageCount = 100_000L;
		s.messageRate = 1000;
		s.messageSize = 10;
		s.cos = 1;
		s.subscriberDelayMs = 0;
		s.fromQueue = false;
		s.queue = "SDKPerfQueue";
		s.provisionQueue = true;
		s.exclusiveQueue = true;
		// these reach a quarter of a second in steps of 8 microseconds; SDKPerf's defaults stop at 1 ms and then report N/A
		s.latencyGranularity = 3;
		s.latencyBuckets = 32768;
		// SDKPerf's own default of 30 seconds would leave short demo runs without latency results
		s.latencyWarmupSeconds = 2;
		s.durationSeconds = 0;
		s.cleanSession = false;
		s.willSize = 10;
		s.willQos = 0;
		s.restClientMode = "HttpClient";
		s.restListenPorts = "5678";
		return s;
	}

	/** This object's values where set, otherwise those of the parent. */
	Settings over(Settings parent) {
		ObjectNode merged = JSON.valueToTree(parent);
		merged.setAll((ObjectNode) JSON.valueToTree(this));
		return JSON.convertValue(merged, Settings.class);
	}
}
