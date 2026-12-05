/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * One reader of the helper's socket, with its own writer thread: the main thread, which also receives the scan
 * results, must never wait for a reader. A minible busy with a week of log once held the main thread in a write
 * until scan results were lost. A reader that falls QUEUE_LINES behind is dropped; minible connects again.
 */
final class Client {
	private static final int QUEUE_LINES = 5000;

	private final OutputStream out;
	private final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>(QUEUE_LINES);
	private volatile boolean closed;

	Client(OutputStream out) {
		this.out = out;
		Thread t = new Thread("client-writer") {
			@Override
			public void run() {
				try {
					while (!closed) {
						out.write((queue.take() + "\n").getBytes(StandardCharsets.UTF_8));
					}
				} catch (IOException e) {
					// The reader is gone.
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				close();
			}
		};
		t.setDaemon(true);
		t.start();
	}

	/** Queues a line; false when this client is closed now (gone, or too far behind). */
	boolean offer(String line) {
		if (!closed && !queue.offer(line)) {
			close();
		}
		return !closed;
	}

	boolean isClosed() {
		return closed;
	}

	void close() {
		closed = true;
		queue.clear();
		// Wakes the writer if it waits for a line.
		queue.offer("");
		try {
			out.close();
		} catch (IOException e) {
			// Gone either way.
		}
	}
}
