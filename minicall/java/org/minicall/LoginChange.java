/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicall;

import android.content.Context;
import android.util.Log;
import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient;
import com.hivemq.client.mqtt.mqtt3.message.subscribe.suback.Mqtt3SubAck;
import com.hivemq.client.mqtt.mqtt3.message.subscribe.suback.Mqtt3SubAckReturnCode;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * A new broker login for this app, from the owner's PC ("minitunnel NAME set-login", after the device itself has
 * moved to it); it arrives sealed in a broadcast (LoginReceiver). The app tries the login before it keeps it: a
 * login that does not work on this app's topic must not replace one that does, since from then on nobody could
 * call the device. The answer is one line: "ok ID", "skip ID REASON" (this app uses no broker) or
 * "fail ID REASON" (the old login stays).
 */
final class LoginChange {
	private static final String TAG = "minicall";
	// For each step with the broker: connect, subscribe, publish, and the message's way back.
	private static final long STEP_SECONDS = 15;

	/** What became of a login: the line for the sender, and the settings with the login when it was taken. */
	static final class Result {
		final String answer;
		final Settings next;

		Result(String answer, Settings next) {
			this.answer = answer;
			this.next = next;
		}
	}

	private LoginChange() {
	}

	/**
	 * Tries the login and stores it in the app's settings. now: the settings in use. Not on the main thread: it
	 * waits for the broker.
	 */
	static Result take(Context ctx, Settings now, byte[] login) {
		String id;
		try {
			id = SettingsFile.value(login, "id");
		} catch (IOException e) {
			id = null;
		}
		if (id == null || !id.matches("[0-9a-f]{32}")) {
			Log.w(TAG, "a login without an id is not taken");
			// The sender waits for its own id and takes this for no answer.
			return new Result("fail - no id", null);
		}
		if (!now.hasMqtt()) {
			return new Result("skip " + id + " the call app uses no broker", null);
		}
		try {
			File priv = Settings.file(ctx);
			byte[] data = SettingsFile.login(Settings.readAll(priv), login);
			Settings next = Settings.parse(ctx, data);
			check(next, id);
			SettingsFile.write(priv, data);
			Log.i(TAG, "broker login changed to user " + next.mqttUser + " on " + next.mqttHost);
			return new Result("ok " + id, next);
		} catch (Exception e) {
			String why = reason(e);
			Log.w(TAG, "new broker login not taken: " + why);
			return new Result("fail " + id + " " + why, null);
		}
	}

	/**
	 * Uses the login of s as the app will: log in, subscribe below the app's topic, publish there and get the
	 * message back. A broker confirms a publish that it then drops for lack of permission, so only the message's
	 * return shows that publishing works.
	 */
	private static void check(Settings s, String id) throws Exception {
		Mqtt3AsyncClient c = Signaling.broker(s).buildAsync();
		String topic = s.mqttTopic + "/login-check/" + id;
		byte[] word = id.getBytes(StandardCharsets.UTF_8);
		CountDownLatch back = new CountDownLatch(1);
		c.connectWith().keepAlive(20).cleanSession(true).send().get(STEP_SECONDS, TimeUnit.SECONDS);
		try {
			Mqtt3SubAck ack = c.subscribeWith().topicFilter(topic).qos(MqttQos.AT_LEAST_ONCE).callback(p -> {
				if (Arrays.equals(p.getPayloadAsBytes(), word)) {
					back.countDown();
				}
			}).send().get(STEP_SECONDS, TimeUnit.SECONDS);
			if (ack.getReturnCodes().contains(Mqtt3SubAckReturnCode.FAILURE)) {
				throw new IOException("the broker refuses the subscription to " + topic);
			}
			c.publishWith().topic(topic).payload(word).qos(MqttQos.AT_LEAST_ONCE).send().get(STEP_SECONDS, TimeUnit.SECONDS);
			if (!back.await(STEP_SECONDS, TimeUnit.SECONDS)) {
				throw new IOException("a message published to " + topic + " did not come back: the login may not publish there");
			}
		} finally {
			c.disconnect();
		}
	}

	// One line, and never the password: the libraries' messages name the broker's answer, not what was sent.
	private static String reason(Exception e) {
		Throwable t = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
		if (t instanceof TimeoutException) {
			return "the broker did not answer within " + STEP_SECONDS + " s";
		}
		String m = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
		m = m.replaceAll("\\s+", " ").trim();
		return m.length() > 200 ? m.substring(0, 200) : m;
	}
}
