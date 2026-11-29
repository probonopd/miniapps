/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import java.io.IOException;
import java.util.Locale;

/** A refusal by the Tapo cloud or a camera. Messages never carry tokens, passwords or whole answers. */
final class CloudException extends IOException {
	private static final long serialVersionUID = 1L;
	/** The session is no longer valid: only a new login helps. */
	final boolean unauthorized;
	/** The camera answered, with an error of its own: it is reachable. */
	final boolean fromDevice;

	CloudException(String message) {
		this(message, false, false);
	}

	CloudException(String message, boolean unauthorized, boolean fromDevice) {
		super(message);
		this.unauthorized = unauthorized;
		this.fromDevice = fromDevice;
	}

	/**
	 * The cloud's explicit "thing is offline": the camera is switched off or without a connection, and no request
	 * from here reaches it. A camera that only answers late is not this.
	 */
	/** The cloud's "Device Request Timeout": the camera did not answer in time, which may still have acted. */
	boolean timedOut() {
		String m = getMessage();
		return m != null && m.toLowerCase(Locale.ROOT).contains("request timeout");
	}

	boolean offline() {
		String m = getMessage();
		return m != null && m.toLowerCase(Locale.ROOT).contains("thing is offline");
	}
}
