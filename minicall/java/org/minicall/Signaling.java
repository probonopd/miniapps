/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicall;

import android.util.Log;
import com.hivemq.client.mqtt.MqttClient;
import com.hivemq.client.mqtt.MqttClientSslConfig;
import com.hivemq.client.mqtt.MqttGlobalPublishFilter;
import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient;
import com.hivemq.client.mqtt.mqtt3.Mqtt3ClientBuilder;
import com.hivemq.client.mqtt.mqtt3.message.publish.Mqtt3Publish;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Map;
import java.util.UUID;
import javax.net.ssl.TrustManagerFactory;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Calls from the web page (web/call.html), set up over an MQTT broker instead of a SIP account. Below the
 * configured topic T:
 *
 *   T/offer         caller -> device  {"id","name","type":"offer","sdp"} (all candidates included); another
 *                   device adds "from", its own topic
 *   T/answer/ID     device -> caller  {"type":"answer","sdp"} or {"error"}
 *   T/bye/ID        either way        {} the call with this id ends
 *   T/ring          device -> page    {"from","to"} asks the page named "to" to call
 *   T/status        device, retained  {"online","name"}; the broker's last will says offline
 *
 * A device calls another one by publishing its offer below that device's topic. Whoever may publish to T/offer
 * can call; the broker's access rules for T are what protects the camera.
 */
final class Signaling {
	private static final String TAG = "minicall";

	interface Listener {
		/**
		 * On an MQTT thread. from is the calling device's topic, or null for a web page. babyphoneBy is the contact
		 * whose key signed the request (a babyphone is started for nobody else), or null for an unsigned offer.
		 */
		void onOffer(String id, String name, String from, JSONObject offer, String babyphoneBy);

		/** The answer of a device this one called. */
		void onAnswer(String id, JSONObject answer);

		void onBye(String id);

		/** On an MQTT thread: something new from one of the TVs (tv= lines). */
		void onTv(Tv tv);

		/** On an MQTT thread: the connection to the broker came or went (see connected(), problem()). */
		void onConnection();

		/** On an MQTT thread: the far end of call id asks this device to zoom its own camera (see setRemoteZoom). */
		void onRemoteZoom(String id, float zoom, float panX, float panY);

		/** On an MQTT thread: an offer of offerTo could not be sent (logged with the reason). */
		void onOfferFailed(String id);
	}

	private final Settings s;
	private final CallKey callKey;
	// This device's screen shape ("1280x576"), sent along so that the other device sends exactly that shape.
	private String screen = "";
	private final Mqtt3AsyncClient client;
	private final Listener listener;
	// Nothing is published while disconnected: the client then queues it, and once its queue is full a publish
	// blocks the caller (the main thread froze in a hang-up made without network). Nothing could arrive anyway.
	private volatile boolean connected;
	private volatile String problem = "";

	Signaling(Settings s, CallKey callKey, Listener listener) throws Exception {
		this.s = s;
		this.callKey = callKey;
		this.listener = listener;
		Mqtt3ClientBuilder b = broker(s);
		b = b.willPublish().topic(s.mqttTopic + "/status").payload(status(false)).qos(MqttQos.AT_LEAST_ONCE)
				.retain(true).applyWillPublish();
		// At most 10 s between attempts (the default grows to 2 minutes): a phone that has just got its WLAN back
		// should be reachable at once, not minutes later.
		client = b.automaticReconnect().initialDelay(1, java.util.concurrent.TimeUnit.SECONDS)
				.maxDelay(10, java.util.concurrent.TimeUnit.SECONDS).applyAutomaticReconnect().addConnectedListener(c -> onConnected())
				.addDisconnectedListener(c -> {
					Log.w(TAG, "mqtt disconnected: " + c.getCause().getMessage());
					connected = false;
					problem = describe(c.getCause());
					listener.onConnection();
				})
				.buildAsync();
		client.publishes(MqttGlobalPublishFilter.SUBSCRIBED, this::onMessage);
		connect();
	}

	/**
	 * A client for the broker of s, with its login. Also what a new login is tried with before it is taken over
	 * (LoginChange): the same TLS and the same way to log in as the connection that will use it.
	 */
	static Mqtt3ClientBuilder broker(Settings s) throws java.security.GeneralSecurityException {
		Mqtt3ClientBuilder b = MqttClient.builder().useMqttVersion3().identifier("minicall-" + UUID.randomUUID())
				.serverHost(s.mqttHost).serverPort(s.mqttPort);
		if (s.mqttTls) {
			TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
			tmf.init((KeyStore) null);
			// Server certificate and host name are always verified.
			b = b.sslConfig(MqttClientSslConfig.builder().trustManagerFactory(tmf).build());
		}
		// Login and last will on the client, not on the first connect only: the automatic reconnect (after a change
		// from WLAN to mobile data, say) used none, and the broker refused it.
		if (!s.mqttUser.isEmpty()) {
			b = b.simpleAuth().username(s.mqttUser).password(s.mqttPassword.getBytes(StandardCharsets.UTF_8))
					.applySimpleAuth();
		}
		return b;
	}

	// 20 s: a connection that died without a word (the phone changed networks) is noticed within about half a
	// minute instead of a minute and a half; a ping is two bytes.
	private void connect() {
		client.connectWith().keepAlive(20).cleanSession(true).send();
	}

	private byte[] status(boolean online) {
		try {
			return new JSONObject().put("online", online).put("name", s.displayName).toString()
					.getBytes(StandardCharsets.UTF_8);
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	/**
	 * A new network. The connection on the old one is dead even if no one has said so yet (offers sent into it are
	 * lost), so it is closed and made again at once; the last failure was about the old one.
	 */
	void networkChanged() {
		problem = "";
		if (!connected) return;
		connected = false;
		listener.onConnection();
		Log.i(TAG, "mqtt: new network, connecting again");
		client.disconnect().whenComplete((r, e) -> connect());
	}

	/** Subscribes; a refusal (a broker's limit, its access rules) is logged instead of passing unseen. */
	private java.util.concurrent.CompletableFuture<?> subscribe(String filter) {
		return client.subscribeWith().topicFilter(filter).qos(MqttQos.AT_LEAST_ONCE).send().whenComplete((ack, err) -> {
			if (err != null) Log.e(TAG, "mqtt: the broker refused to subscribe to " + filter + ": " + err.getMessage());
		});
	}

	/** Whether the broker can be reached now; calls and messages need it. */
	boolean connected() {
		return connected;
	}

	/** Why the last connection attempt failed, for people; empty while connected or before the first try. */
	String problem() {
		return connected ? "" : problem;
	}

	private static String describe(Throwable t) {
		for (Throwable c = t; c != null; c = c.getCause()) {
			if (c instanceof java.net.UnknownHostException) {
				return Tv.w("Servername nicht auflösbar", "server name not found");
			}
			if (c instanceof javax.net.ssl.SSLException) {
				return Tv.w("verschlüsselte Verbindung abgelehnt", "secure connection refused");
			}
			if (c instanceof java.net.ConnectException || c instanceof java.net.SocketTimeoutException) {
				return Tv.w("Server antwortet nicht", "server does not answer");
			}
		}
		String m = t.getMessage();
		return m == null ? t.getClass().getSimpleName() : m;
	}

	private void onConnected() {
		Log.i(TAG, "mqtt connected to " + s.mqttHost);
		connected = true;
		problem = "";
		listener.onConnection();
		client.publishWith().topic(s.mqttTopic + "/status").payload(status(true)).qos(MqttQos.AT_LEAST_ONCE)
				.retain(true).send();
		// A clean session: the broker forgets the subscriptions with every reconnect.
		subscribe(s.mqttTopic + "/offer");
		subscribe(s.mqttTopic + "/bye/+");
		// The far end of a call can zoom this device's camera (onto a person in the room): one subscription for all calls.
		subscribe(s.mqttTopic + "/zoom/+");
		// The TVs: how they are (retained, so it comes at once) and the answers to commands.
		for (Tv tv : s.tvs) {
			// One filter for all of a TV's topics: brokers limit the subscriptions of a client (EMQX Serverless to
			// 10, and refuses the 11th), and four per TV used them up, so that the ones of a call were refused.
			subscribe(tv.topic + "/+");
		}
	}

	private static final String[] TV_TOPICS = { "status", "state", "telemetry", "result" };

	/** A command to a TV (minitv's topics below its own, cmd/message for instance); never retained. False offline. */
	boolean sendToTv(Tv tv, String command, String payload) {
		if (!connected) return false;
		client.publishWith().topic(tv.topic + "/" + command).payload(payload.getBytes(StandardCharsets.UTF_8))
				.qos(MqttQos.AT_LEAST_ONCE).send();
		return true;
	}

	/** Whether this is one of a TV's topics: then it went to the TV, and true. */
	private boolean tvMessage(String t, Mqtt3Publish p) {
		for (Tv tv : s.tvs) {
			for (String sub : TV_TOPICS) {
				// Exact topics only: this device's own topic may lie below a TV's (tv/wohnzimmer/phone).
				if (!t.equals(tv.topic + "/" + sub)) continue;
				try {
					tv.update(sub, new String(p.getPayloadAsBytes(), StandardCharsets.UTF_8));
					listener.onTv(tv);
				} catch (JSONException e) {
					// An empty retained message (a topic cleared) or something not from minitv.
					Log.w(TAG, "mqtt: " + t + ": " + e.getMessage());
				}
				return true;
			}
		}
		return false;
	}

	/**
	 * Every message of every subscription, through one handler registered once: a callback per subscription would
	 * be added again with each reconnect, and each message would then arrive several times.
	 */
	private void onMessage(Mqtt3Publish p) {
		String t = p.getTopic().toString();
		if (tvMessage(t, p)) return;
		if (t.equals(s.mqttTopic + "/offer")) {
			onOffer(p);
		} else if (t.contains("/answer/")) {
			try {
				listener.onAnswer(t.substring(t.lastIndexOf('/') + 1),
						new JSONObject(new String(p.getPayloadAsBytes(), StandardCharsets.UTF_8)));
			} catch (JSONException e) {
				Log.w(TAG, "mqtt: bad answer: " + e.getMessage());
			}
		} else if (t.contains("/zoom/")) {
			try {
				JSONObject o = new JSONObject(new String(p.getPayloadAsBytes(), StandardCharsets.UTF_8));
				listener.onRemoteZoom(t.substring(t.lastIndexOf('/') + 1),
					(float) o.optDouble("zoom", 1), (float) o.optDouble("panX", 0), (float) o.optDouble("panY", 0));
			} catch (JSONException e) {
				Log.w(TAG, "mqtt: bad zoom: " + e.getMessage());
			}
		} else if (t.contains("/bye/")) {
			listener.onBye(t.substring(t.lastIndexOf('/') + 1));
		}
	}

	private void onOffer(Mqtt3Publish p) {
		try {
			JSONObject o = new JSONObject(new String(p.getPayloadAsBytes(), StandardCharsets.UTF_8));
			String by = null;
			if (o.has("signed")) {
				// A babyphone request: good only if one of the babyphone-key= keys signed it for this device, and
				// it names that contact's own topic as its sender.
				String signed = o.get("signed").toString();
				o = null;
				for (Map.Entry<String, String> e : s.babyphoneKeys.entrySet()) {
					String offer = callKey.verify(s.mqttTopic, e.getValue(), signed);
					if (offer == null) continue;
					JSONObject inner = new JSONObject(offer);
					Settings.Contact c = s.deviceContact(inner.optString("from"));
					if (c != null && c.name.equals(e.getKey())) {
						o = inner;
						by = c.name;
					}
					break;
				}
				if (o == null) {
					Log.w(TAG, "mqtt: a signed babyphone request did not check out (no matching babyphone-key= line): "
							+ "refused");
					// Told, so that the phone shows why instead of waiting in vain. The unsigned id only names the
					// answer topic; nothing is started.
					String rid = outerId(p);
					if (rid != null) refuse(rid, BABYPHONE_NOT_ALLOWED);
					return;
				}
			}
			String id = o.getString("id");
			// The id becomes part of a topic: nothing that could reach other topics.
			if (!id.matches("[A-Za-z0-9_-]{1,64}")) throw new JSONException("bad id");
			String from = o.optString("from", "");
			if (!from.isEmpty() && !from.matches("[A-Za-z0-9_./-]{1,200}")) throw new JSONException("bad from");
			listener.onOffer(id, o.optString("name", "Web"), from.isEmpty() ? null : from, o, by);
		} catch (JSONException e) {
			Log.w(TAG, "mqtt: bad offer: " + e.getMessage());
		}
	}


	void setScreen(int w, int h) {
		screen = w + "x" + h;
	}

	/** "WxH" from an offer or answer of another device, or null (a web page sends none). */
	static int[] screenOf(JSONObject o) {
		String[] p = o.optString("screen", "").split("x");
		try {
			int w = Integer.parseInt(p[0]), h = Integer.parseInt(p[1]);
			return w > 0 && h > 0 && w <= 8192 && h <= 8192 ? new int[] {w, h} : null;
		} catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
			return null;
		}
	}

	void answer(String id, String sdp) {
		try {
			publish("answer/" + id, new JSONObject().put("type", "answer").put("sdp", sdp).put("screen", screen));
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	/** The refusal of a babyphone request whose key this device does not list. */
	static final String BABYPHONE_NOT_ALLOWED = "babyphone not allowed";

	private static String outerId(Mqtt3Publish p) {
		try {
			String id = new JSONObject(new String(p.getPayloadAsBytes(), StandardCharsets.UTF_8)).optString("id");
			return id.matches("[A-Za-z0-9_-]{1,64}") ? id : null;
		} catch (JSONException e) {
			return null;
		}
	}

	void refuse(String id, String why) {
		try {
			publish("answer/" + id, new JSONObject().put("error", why));
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Ends a call this device answered. */
	void bye(String id) {
		publish("bye/" + id, new JSONObject());
	}

	/** Ends a call this device made to the device at topic. */
	void byeTo(String topic, String id) {
		if (!connected) return;
		client.publishWith().topic(topic + "/bye/" + id).payload("{}".getBytes(StandardCharsets.UTF_8))
				.qos(MqttQos.AT_LEAST_ONCE).send();
	}

	/** Asks the device at topic to zoom its camera for call id (the picture this device receives from it). */
	void sendZoom(String topic, String id, float zoom, float panX, float panY) {
		if (!connected) {
			return;
		}
		try {
			JSONObject o = new JSONObject().put("zoom", zoom).put("panX", panX).put("panY", panY);
			client.publishWith().topic(topic + "/zoom/" + id).payload(o.toString().getBytes(StandardCharsets.UTF_8))
				.qos(MqttQos.AT_MOST_ONCE).send();
		} catch (JSONException e) {
			Log.w(TAG, "mqtt: zoom not sent: " + e.getMessage());
		}
	}

	/** Calls the device at topic: its answer and its hangup come back to the listener under this id. */
	void offerTo(String topic, String id, String sdp, boolean babyphone) {
		if (!connected) {
			Log.w(TAG, "mqtt: offer to " + topic + " not sent: not connected");
			return;
		}
		// The answer and the hangup (answer/ID, bye/ID) with one subscription, see onConnected.
		subscribe(topic + "/+/" + id).whenComplete((ack, err) -> {
			if (err != null) {
				Log.e(TAG, "mqtt: offer to " + topic + " not sent, the broker refused to subscribe: " + err.getMessage());
				listener.onOfferFailed(id);
				return;
			}
			Log.i(TAG, "mqtt: offer to " + topic);
			try {
				JSONObject o = new JSONObject().put("id", id).put("name", s.displayName).put("from", s.mqttTopic)
						.put("type", "offer").put("sdp", sdp).put("screen", screen);
				if (babyphone) {
					o.put("babyphone", true);
					// Signed as a whole, its DTLS fingerprint included: only this phone can complete the connection.
					// The id once more outside the signature: only so that a device that refuses the request can
					// say so (answer/ID); it starts nothing.
					o = new JSONObject().put("signed", new JSONObject(callKey.sign(topic, o.toString()))).put("id", id);
				}
				client.publishWith().topic(topic + "/offer").payload(o.toString().getBytes(StandardCharsets.UTF_8))
						.qos(MqttQos.AT_LEAST_ONCE).send();
			} catch (JSONException | java.io.IOException e) {
				Log.e(TAG, "mqtt: offer to " + topic + " not sent: " + e.getMessage());
			}
		});
	}

	/** Stops listening for a call made with offerTo. */
	void forget(String topic, String id) {
		if (!connected) return;
		client.unsubscribeWith().topicFilter(topic + "/+/" + id).send();
	}

	/** Asks the page of this web contact to call. */
	void ring(String to) {
		try {
			publish("ring", new JSONObject().put("from", s.displayName).put("to", to));
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	private void publish(String suffix, JSONObject o) {
		if (!connected) return;
		client.publishWith().topic(s.mqttTopic + "/" + suffix).payload(o.toString().getBytes(StandardCharsets.UTF_8))
				.qos(MqttQos.AT_LEAST_ONCE).send();
	}

	void close() {
		if (!connected) {
			client.disconnect();
			return;
		}
		client.publishWith().topic(s.mqttTopic + "/status").payload(status(false)).qos(MqttQos.AT_LEAST_ONCE)
				.retain(true).send().whenComplete((r, e) -> client.disconnect());
	}
}
