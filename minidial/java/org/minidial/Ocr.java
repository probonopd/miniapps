/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minidial;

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

/** Text recognition by the helper program (helper/ocr.cpp), one long-lived process, so the models load once. */
final class Ocr {
	/** Invitations come in German and English, often both in one. */
	private static final String[] MODELS = { "deu", "eng" };
	private static final int STDERR_LIMIT = 8192;
	/** Tesseract's page segmentation: find the blocks of a whole page. */
	private static final int PAGE = 3;
	/** Local thresholds (Sauvola): a photographed screen is never evenly lit. */
	private static final int SAUVOLA = 2;

	private final File exe;
	private final File tessdata;
	// Guarded by this.
	private Process process;
	private OutputStream helperIn;
	private InputStream helperOut;
	private StringBuilder stderrLog;

	Ocr(Context c) throws IOException {
		exe = new File(c.getApplicationInfo().nativeLibraryDir, "libocr.so");
		tessdata = new File(c.getFilesDir(), "tessdata");
		long installed;
		try {
			installed = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime;
		} catch (PackageManager.NameNotFoundException e) {
			throw new IOException(e);
		}
		if (!tessdata.isDirectory() && !tessdata.mkdirs()) {
			throw new IOException("cannot create " + tessdata);
		}
		// The helper needs the models as files; they are copied out of the APK once per installed version.
		for (String m : MODELS) {
			File model = new File(tessdata, m + ".traineddata");
			if (model.isFile() && model.lastModified() >= installed) {
				continue;
			}
			File part = new File(tessdata, m + ".part");
			try (InputStream in = c.getAssets().open("tessdata/" + m + ".traineddata");
					OutputStream out = new FileOutputStream(part)) {
				byte[] buf = new byte[65536];
				int n;
				while ((n = in.read(buf)) > 0) {
					out.write(buf, 0, n);
				}
			}
			if (!part.renameTo(model)) {
				throw new IOException("cannot install the language model " + m);
			}
		}
	}

	/** The text of an 8-bit grayscale PGM, one line per recognized line. */
	synchronized String read(byte[] pgm) throws IOException {
		byte[] header = (PAGE + " 1\nthresholding_method=" + SAUVOLA + "\n").getBytes(StandardCharsets.UTF_8);
		IOException first = null;
		// A helper that died (killed for memory, say) is restarted once; a second failure is a real one.
		for (int attempt = 0; attempt < 2; attempt++) {
			try {
				start();
				helperIn.write(header);
				helperIn.write(pgm);
				helperIn.flush();
				return Words.lines(readAnswer());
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
		ProcessBuilder pb = new ProcessBuilder(exe.getPath(), "--serve", tessdata.getPath(), String.join("+", MODELS));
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
}
