/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minimirror;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The controls of a camera through its kernel driver (V4L2; uvcvideo for USB cameras), by way of the helper program
 * (helper/v4l2ctl.c, a child process: a static musl binary cannot be loaded into the app's process). Blocking: only
 * on a background thread.
 */
final class V4l2 implements Closeable {
	/** A camera the helper found: its device node, its driver and its name. */
	static final class Device {
		final String path;
		/** Something streams from it now: the camera on the screen, when several are attached. */
		final boolean busy;
		final String driver;
		final String card;

		Device(String path, boolean busy, String driver, String card) {
			this.path = path;
			this.busy = busy;
			this.driver = driver;
			this.card = card;
		}
	}

	private final Process process;
	private final OutputStream in;
	private final BufferedReader out;

	V4l2(String helper) throws IOException {
		process = new ProcessBuilder(helper).redirectErrorStream(true).start();
		in = process.getOutputStream();
		out = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
	}

	private synchronized List<String> ask(String command) throws IOException {
		in.write((command + "\n").getBytes(StandardCharsets.UTF_8));
		in.flush();
		List<String> lines = new ArrayList<>();
		for (String line; (line = out.readLine()) != null;) {
			if (line.equals(".")) {
				return lines;
			}
			lines.add(line);
		}
		throw new IOException("the control helper ended");
	}

	/** The cameras whose controls can be reached (none where the device nodes are closed to apps). */
	List<Device> find() throws IOException {
		List<Device> out = new ArrayList<>();
		for (String line : ask("find")) {
			String[] f = line.split(" ", 5);
			if (f.length < 4 || !f[0].equals("dev")) {
				throw new IOException("unexpected answer: " + line);
			}
			out.add(new Device(f[1], f[2].equals("1"), f[3], f.length == 5 ? f[4] : ""));
		}
		return out;
	}

	List<Control> list(Device d) throws IOException {
		List<String> lines = ask("list " + d.path);
		if (!lines.isEmpty() && lines.get(0).startsWith("err ")) {
			throw new IOException(lines.get(0));
		}
		return Control.parse(lines);
	}

	/** Sets a control; null when the camera took it, else why not. */
	String set(Device d, Control c, int value) throws IOException {
		List<String> lines = ask("set " + d.path + " " + (c.id & 0xFFFFFFFFL) + " " + value);
		String answer = lines.isEmpty() ? "" : lines.get(0);
		return answer.equals("ok") ? null : answer.replaceFirst("^err -?\\d+ ", "");
	}

	@Override
	public void close() {
		try {
			in.close();
		} catch (IOException e) {
			// Gone already: nothing to end.
		}
		process.destroy();
	}
}
