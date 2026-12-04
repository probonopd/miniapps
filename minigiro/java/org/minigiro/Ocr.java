/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import android.content.Context;
import android.content.pm.PackageManager;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Text recognition by the helper program (helper/ocr.cpp), one long-lived helper process per instance, so that the model is loaded once. */
final class Ocr {
	private final File exe;
	private final File tessdata;
	private static final int STDERR_LIMIT = 8192;
	// Guarded by this (the read and close methods are synchronized).
	private Process process;
	private OutputStream helperIn;
	private InputStream helperOut;
	private StringBuilder stderrLog;

	/** For host tests, which have no Context. */
	Ocr(File exe, File tessdata) {
		this.exe = exe;
		this.tessdata = tessdata;
	}

	Ocr(Context c) throws IOException {
		exe = new File(c.getApplicationInfo().nativeLibraryDir, "libocr.so");
		tessdata = new File(c.getFilesDir(), "tessdata");
		File model = new File(tessdata, "deu.traineddata");
		long installed;
		try {
			installed = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime;
		} catch (PackageManager.NameNotFoundException e) {
			throw new IOException(e);
		}
		// The helper needs the model as a file; it is copied out of the APK once per installed version.
		if (!model.isFile() || model.lastModified() < installed) {
			if (!tessdata.isDirectory() && !tessdata.mkdirs()) {
				throw new IOException("cannot create " + tessdata);
			}
			File part = new File(tessdata, "deu.part");
			try (InputStream in = c.getAssets().open("tessdata/deu.traineddata");
					OutputStream out = new FileOutputStream(part)) {
				copy(in, out);
			}
			if (!part.renameTo(model)) {
				throw new IOException("cannot install the language model");
			}
		}
	}

	/** Tesseract's page segmentation: a whole page, or one block of text (a {@link Zoom} crop, a line and bits of its neighbors). */
	static final int PAGE = 3, BLOCK = 6;

	/** The recognized words of an 8-bit grayscale PGM, in the helper's TSV form (see {@link Page#parse}). */
	String read(byte[] pgm, int segmentation) throws IOException {
		return read(pgm, segmentation, null);
	}

	/** Only these characters are recognized: after "DE", a German IBAN is digits only. */
	static final String IBAN_CHARS = "DE0123456789 ";

	/** Only these characters are recognized in an amount. */
	static final String AMOUNT_CHARS = "0123456789.,-€EUR ";

	/** Binarization: local thresholds (Sauvola) for whole photos, global (Otsu) as a second opinion on crops. */
	static final int SAUVOLA = 2, OTSU = 0;

	/** As {@link #read(byte[], int)}, recognizing only the characters in allowed (null: all). */
	String read(byte[] pgm, int segmentation, String allowed) throws IOException {
		// Sauvola: local thresholds, as a phone photo is never evenly lit (Otsu loses whole regions).
		return read(pgm, segmentation, allowed, SAUVOLA);
	}

	/** As {@link #read(byte[], int, String)} with the given binarization ({@link #SAUVOLA}, {@link #OTSU}). */
	synchronized String read(byte[] pgm, int segmentation, String allowed, int threshold) throws IOException {
		StringBuilder request = new StringBuilder();
		request.append(segmentation).append(allowed != null ? " 2\n" : " 1\n")
				.append("thresholding_method=").append(threshold).append('\n');
		if (allowed != null) {
			request.append("tessedit_char_whitelist=").append(allowed).append('\n');
		}
		byte[] header = request.toString().getBytes(StandardCharsets.UTF_8);
		IOException first = null;
		// A helper that died (killed for memory, say) is restarted once; a second failure is a real one.
		for (int attempt = 0; attempt < 2; attempt++) {
			try {
				start();
				helperIn.write(header);
				helperIn.write(pgm);
				helperIn.flush();
				return readAnswer();
			} catch (RequestException e) {
				throw e;
			} catch (IOException e) {
				String why = stop();
				if (first == null) {
					first = e;
				} else {
					throw new IOException("ocr failed: " + e.getMessage() + (why.isEmpty() ? "" : ": " + why), e);
				}
			}
		}
		throw first;
	}

	/** Ends the helper process; a later read starts a new one. */
	synchronized void close() {
		stop();
	}

	/** Reads the answer lines of one request up to the terminator line ".". */
	private String readAnswer() throws IOException {
		StringBuilder out = new StringBuilder();
		String error = null;
		for (;;) {
			String line = readLine();
			if (line == null) {
				throw new IOException("ocr helper ended");
			}
			if (line.equals(".")) {
				break;
			}
			if (line.startsWith("!")) {
				error = line.substring(1);
			} else {
				out.append(line).append('\n');
			}
		}
		if (error != null) {
			// A refused request leaves the helper alive and in sync: no restart.
			throw new RequestException(error);
		}
		return out.toString();
	}

	/** One line of the helper's output, without the newline; null at the end of the stream. */
	private String readLine() throws IOException {
		ByteArrayOutputStream b = new ByteArrayOutputStream();
		int c;
		while ((c = helperOut.read()) >= 0 && c != '\n') {
			b.write(c);
		}
		if (c < 0 && b.size() == 0) {
			return null;
		}
		return new String(b.toByteArray(), StandardCharsets.UTF_8);
	}

	/** The helper declined one request but is still serving. */
	private static final class RequestException extends IOException {
		private static final long serialVersionUID = 1L;

		RequestException(String message) {
			super("ocr: " + message);
		}
	}

	private void start() throws IOException {
		if (process != null) {
			return;
		}
		ProcessBuilder pb = new ProcessBuilder(exe.getPath(), "--serve", tessdata.getPath(), "deu");
		// One thread per helper: with several helpers in parallel, OpenMP threads would only fight for the cores.
		pb.environment().put("OMP_THREAD_LIMIT", "1");
		Process p = pb.start();
		process = p;
		helperIn = new BufferedOutputStream(p.getOutputStream(), 1 << 16);
		helperOut = new BufferedInputStream(p.getInputStream(), 1 << 16);
		StringBuilder log = new StringBuilder();
		stderrLog = log;
		Thread t = new Thread(() -> {
			// Drained all the time: a full pipe would block the helper.
			try (InputStream e = p.getErrorStream()) {
				byte[] buf = new byte[4096];
				int n;
				while ((n = e.read(buf)) > 0) {
					synchronized (log) {
						log.append(new String(buf, 0, n, StandardCharsets.UTF_8));
						if (log.length() > STDERR_LIMIT) {
							log.delete(0, log.length() - STDERR_LIMIT);
						}
					}
				}
			} catch (IOException ignored) {
				// Only diagnostics.
			}
		}, "ocr-stderr");
		t.setDaemon(true);
		t.start();
	}

	/** Ends the helper (if any) and returns what it wrote to stderr. */
	private String stop() {
		Process p = process;
		if (p == null) {
			return "";
		}
		process = null;
		try {
			helperIn.close();
		} catch (IOException ignored) {
			// Already gone.
		}
		// Process.waitFor has no timeout before API 26: poll the exit value.
		long end = System.nanoTime() + 2_000_000_000L;
		boolean exited = false;
		while (!exited && System.nanoTime() < end) {
			try {
				p.exitValue();
				exited = true;
			} catch (IllegalThreadStateException running) {
				try {
					Thread.sleep(10);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					break;
				}
			}
		}
		if (!exited) {
			p.destroy();
		}
		try {
			helperOut.close();
		} catch (IOException ignored) {
			// Already gone.
		}
		synchronized (stderrLog) {
			return stderrLog.toString().trim();
		}
	}

	/** Recognizes the pgms with up to pool.size() helpers at once; the results are in the order of the pgms. */
	static List<String> readAll(List<Ocr> pool, List<byte[]> pgms, List<Integer> segs, List<String> allowed)
			throws IOException {
		int n = pgms.size();
		ExecutorService threads = Executors.newFixedThreadPool(pool.size());
		try {
			List<Future<String>> futures = new ArrayList<>();
			for (int i = 0; i < n; i++) {
				Ocr ocr = pool.get(i % pool.size());
				byte[] pgm = pgms.get(i);
				int seg = segs.get(i);
				String chars = allowed == null ? null : allowed.get(i);
				futures.add(threads.submit(() -> ocr.read(pgm, seg, chars)));
			}
			List<String> results = new ArrayList<>();
			for (Future<String> f : futures) {
				try {
					results.add(f.get());
				} catch (ExecutionException e) {
					if (e.getCause() instanceof IOException) {
						throw (IOException) e.getCause();
					}
					throw new IOException(e.getCause());
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new IOException("interrupted");
				}
			}
			return results;
		} finally {
			threads.shutdownNow();
		}
	}

	private static void copy(InputStream in, OutputStream out) throws IOException {
		byte[] buf = new byte[65536];
		int n;
		while ((n = in.read(buf)) > 0) {
			out.write(buf, 0, n);
		}
	}
}
