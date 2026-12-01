/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import android.util.Base64;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.miniapps.ui.Ui;

/**
 * A Tapo cloud session: login with the email code, token refresh, the account's cameras, device requests through
 * the cloud passthrough, the battery wake-up, and the relay that carries a camera's live view; no LAN access and no
 * camera password needed.
 *
 * Safe for the camera threads to share: the tokens are only touched under the lock.
 */
final class Cloud {
	static final String LOGIN_BASE = "https://n-wap.i.tplinkcloud.com";
	static final String APP_SERVER = "aps1-app-server.iot.i.tplinkcloud.com";
	private static final String CIPC_HOST = "aps1-cipc-api.i.tplinkcloud.com";
	private static final String PLATFORM = "Android 15";
	private static final int MFA_EMAIL = 2;
	private static final int TIMEOUT = 45000;
	// The Tapo cloud lists this as the device the session belongs to (account settings).
	private static final String TERMINAL_NAME = "minicam";

	static final class Camera {
		final String id;
		final String name;
		final String model;
		/** The whole thing record, for the wake-up (its own server, its type). */
		final JSONObject thing;

		Camera(String id, String name, String model, JSONObject thing) {
			this.id = id;
			this.name = name;
			this.model = model;
			this.thing = thing;
		}
	}

	static final class RelayParams {
		final String ip;
		final String token;
		final String url;
		// Talk needs these two for the connection's Host and X-CDN-Origin; empty for a live view.
		final String cdnUrl;
		final String businessUrl;

		RelayParams(String ip, String token, String url) {
			this(ip, token, url, "", "");
		}

		RelayParams(String ip, String token, String url, String cdnUrl, String businessUrl) {
			this.ip = ip;
			this.token = token;
			this.url = url;
			this.cdnUrl = cdnUrl;
			this.businessUrl = businessUrl;
		}
	}

	private final Http http;
	private final Runnable changed;
	private String email = "";
	private String token = "";
	private String refreshToken = "";
	private String terminalUuid = LoginSignature.randomId();
	private String appServer = APP_SERVER;
	private String accountBase = LOGIN_BASE;
	private String mfaProcessId = "";
	// The cameras' thing records by id: each camera is reached through its own region's server; through another
	// region's server requests get lost again and again ("Thing is offline" or a timeout).
	private final Map<String, JSONObject> known = new HashMap<>();

	/** {@code changed} runs whenever the tokens change, so that they can be stored (refresh rotates them). */
	Cloud(Http http, Runnable changed) {
		this.http = http;
		this.changed = changed;
	}

	// -- persistence: SessionStore reads and writes these

	synchronized Map<String, String> state() {
		Map<String, String> m = new HashMap<>();
		m.put("email", email);
		m.put("token", token);
		m.put("refreshToken", refreshToken);
		m.put("terminalUUID", terminalUuid);
		m.put("appServer", appServer);
		m.put("accountBase", accountBase);
		return m;
	}

	synchronized void restore(Map<String, String> m) {
		email = orEmpty(m.get("email"));
		token = orEmpty(m.get("token"));
		refreshToken = orEmpty(m.get("refreshToken"));
		String t = m.get("terminalUUID");
		terminalUuid = t == null || t.isEmpty() ? LoginSignature.randomId() : t;
		String a = m.get("appServer");
		appServer = a == null || a.isEmpty() ? APP_SERVER : a;
		String b = m.get("accountBase");
		accountBase = b == null || b.isEmpty() ? LOGIN_BASE : b;
		mfaProcessId = "";
	}

	synchronized boolean hasSession() {
		return !token.isEmpty();
	}

	private static String orEmpty(String s) {
		return s == null ? "" : s;
	}

	// -- the account (TAPO-API.md, "Account")

	/** A JSON object from name, value pairs. */
	private static JSONObject json(Object... pairs) {
		JSONObject o = new JSONObject();
		try {
			for (int i = 0; i < pairs.length; i += 2) {
				o.put((String) pairs[i], pairs[i + 1]);
			}
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
		return o;
	}

	private static JSONObject result(JSONObject answer) {
		JSONObject r = answer.optJSONObject("result");
		return r == null ? new JSONObject() : r;
	}

	/** A signed POST to the account server. */
	private Http.Response accountPost(String path, JSONObject request) throws IOException {
		byte[] body = bytes(request);
		Map<String, String> h = LoginSignature.headers(path, body, LoginSignature.randomId());
		h.put("Content-Type", "application/json; charset=UTF-8");
		h.put("User-Agent", userAgent());
		return http.post(accountBase + path, h, body, TIMEOUT);
	}

	private static String userAgent() {
		return LoginSignature.CLIENT + "/" + LoginSignature.CLIENT_VERSION + "(minicam;" + PLATFORM + ")";
	}

	/** Logs in; true when the account wants the code that has just been sent by email ({@link #submitCode}). */
	synchronized boolean login(String email, String password) throws IOException {
		this.email = email;
		mfaProcessId = "";
		terminalUuid = LoginSignature.randomId();
		accountBase = LOGIN_BASE;
		JSONObject request = json("appType", LoginSignature.CLIENT, "appVersion", LoginSignature.CLIENT_VERSION,
				"cloudUserName", email, "cloudPassword", password, "platform", PLATFORM, "refreshTokenNeeded", true,
				"terminalUUID", terminalUuid, "terminalName", TERMINAL_NAME, "terminalMeta", TERMINAL_NAME);
		JSONObject answer = new JSONObject();
		JSONObject result = new JSONObject();
		// At most two servers: the default one, and the one of the account's region if the default names another.
		for (int hop = 0; hop < 2; hop++) {
			answer = accountPost("/api/v2/account/login", request).json();
			result = result(answer);
			String region = trimSlash(result.optString("appServerUrlV2", ""));
			boolean answered = !result.optString("token").isEmpty() || !result.optString("MFAProcessId").isEmpty();
			if (answered || region.isEmpty() || region.equals(accountBase)) {
				break;
			}
			if (!region.startsWith("https://")) {
				throw new CloudException("login: region server is not HTTPS");
			}
			accountBase = region;
		}
		if (!result.optString("token").isEmpty()) {
			takeTokens(result);
			return false;
		}
		mfaProcessId = result.optString("MFAProcessId");
		if (mfaProcessId.isEmpty()) {
			// The cloud's code and text only (-20601: wrong password, for example); the answer as a whole may
			// carry account data.
			throw new CloudException(Ui.word("Anmeldung abgelehnt", "Login refused") + " ("
					+ answer.optInt("error_code", answer.optInt("errorCode")) + " "
					+ answer.optString("msg", answer.optString("message", "")) + ")", true, false);
		}
		Http.Response r = accountPost("/api/v2/account/getPushVC4TerminalMFA", json("appType", LoginSignature.CLIENT,
				"cloudUserName", email, "MFAProcessId", mfaProcessId, "MFAType", MFA_EMAIL,
				"terminalUUID", terminalUuid));
		if (r.code != 200) {
			throw new CloudException(Ui.word("Code nicht verschickt: ", "Code not sent: ") + r.message());
		}
		return true;
	}

	synchronized void submitCode(String code) throws IOException {
		JSONObject result = result(accountPost("/api/v2/account/checkMFACodeAndLogin", json(
				"appType", LoginSignature.CLIENT, "cloudUserName", email, "code", code, "MFAProcessId", mfaProcessId,
				"MFAType", MFA_EMAIL, "terminalUUID", terminalUuid, "terminalName", TERMINAL_NAME,
				"refreshTokenNeeded", true)).json());
		if (result.optString("token").isEmpty()) {
			throw new CloudException(Ui.word("Code nicht angenommen", "Code not accepted"), true, false);
		}
		takeTokens(result);
	}

	/** Trades the refresh token for a new session token; unauthorized when that is no longer possible. */
	synchronized void refresh() throws IOException {
		if (refreshToken.isEmpty()) {
			throw new CloudException(Ui.word("Keine Anmeldung gespeichert", "No login stored"), true, false);
		}
		Map<String, String> h = new HashMap<>();
		h.put("Content-Type", "application/json; charset=UTF-8");
		Http.Response r = http.post(accountBase + "/", h, bytes(json("method", "refreshToken", "params",
				json("appType", LoginSignature.CLIENT, "refreshToken", refreshToken, "terminalUUID", terminalUuid))),
				TIMEOUT);
		// A server error says nothing about the session: no logout for that, only a later attempt.
		if (r.code >= 500) {
			throw new CloudException(r.message());
		}
		JSONObject result = result(r.json());
		if (result.optString("token").isEmpty()) {
			throw new CloudException(Ui.word("Anmeldung abgelaufen", "Login expired"), true, false);
		}
		token = result.optString("token");
		// The refresh token is kept unless the server hands out a new one.
		String rotated = result.optString("refreshToken");
		if (!rotated.isEmpty()) {
			refreshToken = rotated;
		}
		changed.run();
	}

	private void takeTokens(JSONObject result) {
		token = result.optString("token");
		refreshToken = result.optString("refreshToken", "");
		mfaProcessId = "";
		changed.run();
	}

	// -- cameras and device requests (TAPO-API.md, "Requests to a camera")

	private synchronized Map<String, String> cloudHeaders() {
		Map<String, String> h = new HashMap<>();
		h.put("Authorization", "ut|" + token);
		h.put("app-cid", "app:" + LoginSignature.CLIENT + ":" + terminalUuid);
		h.put("x-app-name", LoginSignature.CLIENT);
		h.put("x-app-version", LoginSignature.CLIENT_VERSION);
		h.put("x-term-id", terminalUuid);
		h.put("x-ospf", PLATFORM);
		h.put("x-net-type", "wifi");
		h.put("x-strict", "0");
		h.put("x-locale", "en_US");
		h.put("Content-Type", "application/json; charset=UTF-8");
		h.put("User-Agent", userAgent());
		return h;
	}

	private synchronized String token() {
		return token;
	}

	/** A refresh after a 401, unless another thread has already got a new token meanwhile. */
	private synchronized void refreshAfter(String used) throws IOException {
		if (used.equals(token)) {
			refresh();
		}
	}

	private synchronized String appServer() {
		return appServer;
	}

	/** Every thing (device) of the account, all pages. */
	List<JSONObject> things() throws IOException {
		List<JSONObject> all = new ArrayList<>();
		for (int page = 0;; page++) {
			JSONObject body = get("https://" + appServer() + "/v2/things?page=" + page
					+ "&pageSize=100&includePcDevice=false", TIMEOUT);
			JSONArray data = body.optJSONArray("data");
			int n = data == null ? 0 : data.length();
			for (int i = 0; i < n; i++) {
				JSONObject t = data.optJSONObject(i);
				if (t != null) {
					all.add(t);
				}
			}
			if (n == 0 || all.size() >= body.optInt("total", 0)) {
				return all;
			}
		}
	}

	/** The account's IP cameras in the cloud's order. */
	List<Camera> cameras(List<JSONObject> things) {
		List<Camera> cams = new ArrayList<>();
		for (JSONObject t : things) {
			if (!"SMART.IPCAMERA".equals(t.optString("deviceType")) || t.optString("thingName").isEmpty()) {
				continue;
			}
			cams.add(new Camera(t.optString("thingName"), nickname(t), t.optString("model"), t));
			synchronized (this) {
				known.put(t.optString("thingName"), t);
			}
		}
		return cams;
	}

	/** The name the owner gave the camera (base64 in the cloud), else its device name. */
	static String nickname(JSONObject thing) {
		String b64 = thing.optString("nickname", "");
		if (!b64.isEmpty()) {
			try {
				String n = new String(Base64.decode(b64, Base64.DEFAULT), StandardCharsets.UTF_8);
				if (!n.isEmpty()) {
					return n;
				}
			} catch (IllegalArgumentException e) {
				// not base64 after all: the device name below
			}
		}
		String d = thing.optString("deviceName", "");
		return d.isEmpty() ? thing.optString("model", "Kamera") : d;
	}

	/** One method on the camera through the cloud passthrough; its result, or the device's error. */
	JSONObject request(String deviceId, String method, JSONObject params, int timeoutMs) throws IOException {
		long t0 = System.nanoTime();
		try {
			JSONObject r = passthrough(deviceId, method, params, timeoutMs);
			Diagnostics.log(method + ": ok in " + (System.nanoTime() - t0) / 1000000 + " ms");
			return r;
		} catch (IOException e) {
			Diagnostics.log(method + ": " + e.getMessage() + " after " + (System.nanoTime() - t0) / 1000000 + " ms");
			throw e;
		}
	}

	private JSONObject passthrough(String deviceId, String method, JSONObject params, int timeoutMs)
			throws IOException {
		JSONObject env;
		try {
			JSONArray reqs = new JSONArray().put(new JSONObject().put("method", method).put("params", params));
			env = new JSONObject().put("serviceId", "passthrough").put("inputParams", new JSONObject().put(
					"requestData", new JSONObject().put("method", "multipleRequest")
							.put("params", new JSONObject().put("requests", reqs))));
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
		JSONObject body = post(thingUrl(thing(deviceId), "services-sync"), env,
				timeoutMs);
		JSONObject out = body.optJSONObject("outputParams");
		JSONObject data = out == null ? null : out.optJSONObject("responseData");
		JSONObject result = data == null ? null : data.optJSONObject("result");
		JSONArray responses = result == null ? null : result.optJSONArray("responses");
		JSONObject first = responses == null ? null : responses.optJSONObject(0);
		if (first == null) {
			throw new CloudException(method + ": no answer");
		}
		int code = first.optInt("error_code", 0);
		if (code != 0) {
			throw new CloudException(method + ": device error " + code, false, true);
		}
		JSONObject r = first.optJSONObject("result");
		return r == null ? new JSONObject() : r;
	}

	// -- battery cameras

	/** The components a thing reports, empty when it reports none or they cannot be read. */
	List<String> components(JSONObject thing) {
		List<String> ids = new ArrayList<>();
		try {
			JSONArray list = get(thingUrl(thing, "components"), 8000).optJSONArray("component_list");
			for (int i = 0; list != null && i < list.length(); i++) {
				JSONObject c = list.optJSONObject(i);
				if (c != null) {
					ids.add(c.optString("id"));
				}
			}
		} catch (IOException e) {
			ids.clear();
		}
		return ids;
	}

	/** Asks the cloud to wake a sleeping battery camera (fire and forget); true when it took the request. */
	boolean preWakeUp(JSONObject thing) {
		try {
			JSONObject body = new JSONObject().put("inputParams", new JSONObject()).put("serviceId", "preWakeUp");
			Map<String, String> h = cloudHeaders();
			h.put("Content-Type", "application/json;charset=UTF-8");
			Http.Response r = http.post(thingUrl(thing, "services/qos0"), h, bytes(body), 8000);
			return r.code >= 200 && r.code < 300;
		} catch (IOException | JSONException e) {
			return false;
		}
	}

	/** The thing record of a camera from the last {@link #cameras} call; only its name when there was none. */
	private synchronized JSONObject thing(String deviceId) {
		JSONObject t = known.get(deviceId);
		if (t != null) {
			return t;
		}
		try {
			return new JSONObject().put("thingName", deviceId);
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	/** {server}/v1/things/{thing}/{suffix} on the thing's own server, never a host of our choosing. */
	private String thingUrl(JSONObject thing, String suffix) throws IOException {
		// V2 first: the tplinkcloud.com name.
		String base = trimSlash(thing.optString("appServerUrlV2", ""));
		if (base.isEmpty()) {
			base = trimSlash(thing.optString("appServerUrl", ""));
		}
		if (base.isEmpty()) {
			base = "https://" + appServer();
		} else if (!base.startsWith("https://")) {
			if (base.startsWith("http://")) {
				throw new CloudException("thing server is not HTTPS");
			}
			base = "https://" + base;
		}
		return base + "/v1/things/" + enc(thing.optString("thingName")) + "/" + suffix;
	}

	// -- the relay for the live view (TAPO-API.md, "The live view")

	/**
	 * Where and with which token to fetch the camera's live stream; the account's token authorizes it, no camera
	 * password. One refresh when the token has expired.
	 */
	RelayParams requestRelay(String deviceId, String trackId) throws IOException {
		return requestRelay(deviceId, trackId, "HD");
	}

	/**
	 * As above, for the main stream ("HD") or the sub stream ("VGA"): the relay serves what this request names, not
	 * what the later control message asks for (seen with a C212: "VGA" only in the message still brought the main
	 * stream).
	 */
	RelayParams requestRelay(String deviceId, String trackId, String profile) throws IOException {
		byte[] request = bytes(json("cloudType", 2,
				"customParams", "{\"audio_config\":{\"encode_type\":\"G711ulaw\",\"sample_rate\":\"16\"}}",
				"dataTimeoutCount", 0, "deviceId", deviceId, "deviceType", "SMART.IPCAMERA", "playerId", terminalUuid(),
				"preConnection", 0, "resolution", profile, "rootCaVer", "1", "streamType", 0, "trackId", trackId));
		String used = token();
		Http.Response r = relayPost(request, used);
		if (r.code == 401) {
			refreshAfter(used);
			r = relayPost(request, token());
		}
		if (r.code == 401) {
			throw new CloudException(Ui.word("Relay: nicht angemeldet", "Relay: not logged in"), true, false);
		}
		JSONObject answer = r.json();
		int error = answer.optInt("errorCode", 0);
		if (r.code != 200 || error != 0) {
			throw new CloudException(Ui.word("Relay abgelehnt", "Relay refused") + " (HTTP " + r.code + ", " + error
					+ ")");
		}
		JSONObject relay = result(answer);
		if (relay.optString("relayUrl").isEmpty() || relay.optString("relayToken").isEmpty()) {
			throw new CloudException(Ui.word("Relay: unvollständige Antwort", "Relay: incomplete answer"));
		}
		return new RelayParams(relay.optString("relayIp"), relay.optString("relayToken"), relay.optString("relayUrl"));
	}

	/**
	 * A talk-scoped relay (TAPO-API.md, "Talk"): streamType 2 and a relayService path with type dtspk let the cloud sign
	 * a token for the camera's speaker channel. The cloud bakes type, player and channel into relayUrl, so the
	 * connection uses relayUrl as it comes; appending to it would break the token's signature.
	 */
	RelayParams requestTalkRelay(String deviceId) throws IOException {
		String player = terminalUuid();
		String relayService = "/relayservice?deviceid=" + deviceId + "&type=dtspk&playerid=" + player + "&channel=0";
		byte[] request = bytes(json("cloudType", 2, "customParams", "{\"mode\":\"half_duplex\"}", "dataTimeoutCount", 0,
				"deviceId", deviceId, "deviceType", "SMART.IPCAMERA", "localReqUrl", "/stream/audio", "playerId", player,
				"preConnection", 0, "relayService", relayService, "rootCaVer", "1", "streamType", 2));
		String used = token();
		Http.Response r = relayPost(request, used, "/v1/relay/request?source=tapo-app");
		if (r.code == 401) {
			refreshAfter(used);
			r = relayPost(request, token(), "/v1/relay/request?source=tapo-app");
		}
		if (r.code == 401) {
			throw new CloudException(Ui.word("Relay: nicht angemeldet", "Relay: not logged in"), true, false);
		}
		JSONObject answer = r.json();
		int error = answer.optInt("errorCode", 0);
		if (r.code != 200 || error != 0) {
			throw new CloudException(Ui.word("Sprechen abgelehnt", "Talk refused") + " (HTTP " + r.code + ", " + error
					+ ")");
		}
		JSONObject relay = result(answer);
		if (relay.optString("relayUrl").isEmpty() || relay.optString("relayToken").isEmpty()) {
			throw new CloudException(Ui.word("Relay: unvollständige Antwort", "Relay: incomplete answer"));
		}
		return new RelayParams(relay.optString("relayIp"), relay.optString("relayToken"), relay.optString("relayUrl"),
				relay.optString("cdnUrl"), relay.optString("relayBusinessUrl"));
	}

	private Http.Response relayPost(byte[] request, String token) throws IOException {
		return relayPost(request, token, "/v2/relay/request");
	}

	private Http.Response relayPost(byte[] request, String token, String path) throws IOException {
		Map<String, String> h = new HashMap<>();
		// The plain token here, without the "ut|" of the other requests.
		h.put("Authorization", token);
		h.put("X-Client-Id", terminalUuid());
		h.put("X-Source", "tapo-app");
		h.put("X-Brand", "TPLINK");
		h.put("X-Ca-Type", "cloud-self");
		h.put("X-Request-Signature", TERMINAL_NAME);
		h.put("Content-Type", "application/json; charset=UTF-8");
		h.put("User-Agent", "Tapo_APP/minicam/" + LoginSignature.CLIENT_VERSION + "_Android/" + PLATFORM);
		return http.post("https://" + CIPC_HOST + path, h, request, TIMEOUT);
	}

	synchronized String terminalUuid() {
		return terminalUuid;
	}

	// -- plumbing with one refresh on a 401

	private JSONObject get(String url, int timeoutMs) throws IOException {
		for (int attempt = 0;; attempt++) {
			String used = token();
			Http.Response r = http.get(url, cloudHeaders(), timeoutMs);
			if (r.code == 401 && attempt == 0) {
				refreshAfter(used);
				continue;
			}
			return check(r);
		}
	}

	private JSONObject post(String url, JSONObject body, int timeoutMs) throws IOException {
		for (int attempt = 0;; attempt++) {
			String used = token();
			Http.Response r = http.post(url, cloudHeaders(), bytes(body), timeoutMs);
			JSONObject j = r.code < 400 ? r.json() : null;
			if ((r.code == 401 || (j != null && j.optInt("code", 0) == 401)) && attempt == 0) {
				refreshAfter(used);
				continue;
			}
			if (j != null && j.optInt("code", 0) == 401) {
				throw new CloudException(Ui.word("Nicht angemeldet", "Not logged in"), true, false);
			}
			return j != null ? j : check(r);
		}
	}

	private static JSONObject check(Http.Response r) throws CloudException {
		if (r.code == 401) {
			throw new CloudException(Ui.word("Nicht angemeldet", "Not logged in"), true, false);
		}
		if (r.code >= 400) {
			throw new CloudException(r.message());
		}
		return r.json();
	}

	private static byte[] bytes(JSONObject o) {
		return o.toString().getBytes(StandardCharsets.UTF_8);
	}

	private static String enc(String s) {
		try {
			return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
		} catch (java.io.UnsupportedEncodingException e) {
			throw new IllegalStateException(e);
		}
	}

	private static String trimSlash(String s) {
		while (s.endsWith("/")) {
			s = s.substring(0, s.length() - 1);
		}
		return s;
	}
}
