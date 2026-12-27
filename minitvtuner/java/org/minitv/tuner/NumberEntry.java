package org.minitv.tuner;

/** The channel number being typed with the number keys. */
final class NumberEntry {
	private static final int MAX_DIGITS = 3;
	private String digits = "";

	boolean pending() {
		return !digits.isEmpty();
	}

	/** Nobody continues a number that no channel has: the next digit begins a new one. */
	void add(int digit, int channels) {
		if (digits.length() == MAX_DIGITS || pending() && number() >= channels) digits = "";
		digits += digit;
	}

	int number() {
		return Integer.parseInt(digits);
	}

	/** Whether no longer number could name a channel, so that there is nothing to wait for. */
	boolean complete(int channels) {
		return digits.length() == MAX_DIGITS || number() * 10 >= channels;
	}

	void clear() {
		digits = "";
	}

	@Override
	public String toString() {
		return digits;
	}
}
