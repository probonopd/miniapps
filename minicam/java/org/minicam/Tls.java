/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * TLS that trusts the system roots and TP-Link's own CA. Most *.tplinkcloud.com hosts are signed by "TP-LINK CA P1",
 * a private CA (assets/tplink-ca.pem); the others use public roots.
 */
final class Tls {
	private final SSLSocketFactory factory;

	Tls(InputStream pem) throws GeneralSecurityException, IOException {
		X509TrustManager system = trustManager(null);
		KeyStore own = KeyStore.getInstance(KeyStore.getDefaultType());
		own.load(null, null);
		int i = 0;
		for (Certificate c : CertificateFactory.getInstance("X.509").generateCertificates(pem)) {
			own.setCertificateEntry("tplink" + i++, c);
		}
		if (i == 0) {
			throw new CertificateException("no certificate in the TP-Link CA bundle");
		}
		X509TrustManager tplink = trustManager(own);
		X509TrustManager both = new X509TrustManager() {
			@Override
			public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
				try {
					system.checkServerTrusted(chain, authType);
				} catch (CertificateException e) {
					tplink.checkServerTrusted(chain, authType);
				}
			}

			@Override
			public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
				system.checkClientTrusted(chain, authType);
			}

			@Override
			public X509Certificate[] getAcceptedIssuers() {
				X509Certificate[] a = system.getAcceptedIssuers(), b = tplink.getAcceptedIssuers();
				X509Certificate[] all = new X509Certificate[a.length + b.length];
				System.arraycopy(a, 0, all, 0, a.length);
				System.arraycopy(b, 0, all, a.length, b.length);
				return all;
			}
		};
		SSLContext ctx = SSLContext.getInstance("TLS");
		ctx.init(null, new TrustManager[] {both}, null);
		factory = ctx.getSocketFactory();
	}

	private static X509TrustManager trustManager(KeyStore ks) throws GeneralSecurityException {
		TrustManagerFactory f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		f.init(ks);
		for (TrustManager t : f.getTrustManagers()) {
			if (t instanceof X509TrustManager) {
				return (X509TrustManager) t;
			}
		}
		throw new GeneralSecurityException("no X509TrustManager");
	}

	SSLSocketFactory factory() {
		return factory;
	}

	/**
	 * A verified TLS connection to {@code host}, dialed at {@code address} (the relay hands out the IP to use). A
	 * plain SSLSocket checks the chain but not the name, so the name is checked here, as HTTPS would.
	 */
	SSLSocket connect(String address, String host, int port, int timeoutMs) throws IOException {
		Socket plain = new Socket();
		try {
			plain.connect(new InetSocketAddress(address, port), timeoutMs);
			plain.setSoTimeout(timeoutMs);
			SSLSocket s = (SSLSocket) factory.createSocket(plain, host, port, true);
			s.startHandshake();
			if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, s.getSession())) {
				s.close();
				throw new SSLPeerUnverifiedException("certificate is not for " + host);
			}
			return s;
		} catch (IOException e) {
			plain.close();
			throw e;
		}
	}
}
