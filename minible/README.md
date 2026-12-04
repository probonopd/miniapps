# minible

Shows what the Bluetooth LE devices around send, on four screens:

- **Nah / Near**: how near each device is now, on the one axis a single receiver can tell: signal strength. One row
  per device, strongest first, a dot at its smoothed signal and a line over its recent range, over bands for near,
  room, house and beyond.
- **Verlauf / History**: who was here when, over the last 24 hours, from the helper's log. One row per device,
  sorted by kind and then by when it first came; a bar while it was heard, brighter the stronger it came in; the
  rows scroll, the hours stay on top.
- **Haushalte / Households**: groups of devices that come and go together (persons), households (groups that
  sleep here on the same nights), fixed devices that switch with a group (a TV on when group A is home), habits with
  the next expected arrival or departure, what is unusual now, and plain-word readings of all of it.
- **Werte / Values**: the latest measured values of every sensor, with their time (a value sent only once, like a
  scale's, keeps its time).
- **Liste / List**: every address heard in the last minute with all decoded details and the bytes themselves.

Colors by kind: phones and computers, watches and headphones, trackers, home and lights, sensors, beacons, unknown.

Devices that change their address every few minutes (phones and most accessories) are joined into one device
where the evidence allows: bytes they keep across the change (Windows beacons, iPhone Handoff), or a new address of
the same kind starting right after the old one ended, with a similar signal. A guess, not a proof; details in
[BLE.md](../hardware/echo-show-5-gen2/BLE.md#7-linking-devices-that-change-their-address).

What is decoded (only published formats, or those documented by the open projects that read them):

- the general parts: flags, name, transmit power, appearance, service UUIDs, URIs
- beacons: iBeacon, Eddystone UID, URL, TLM (battery, temperature) and EID
- sensors: BTHome v2 (unencrypted), the ATC1441 and pvvx firmware of Xiaomi thermometers, RuuviTag (formats 3
  and 5), Govee H5072/H5074/H5075/H5101/H5102/H5174/H5177 thermometers (recognized by their names)
- the header of Xiaomi MiBeacon (its values are usually encrypted)
- what kind of message Apple (Find My, AirPods, Handoff, ...) and Microsoft devices send, Google Fast Pair,
  Exposure Notification; for Apple's Nearby Info also what the device is doing (locked, screen on, call, driving)
- the manufacturer of any other manufacturer data, by its company ID

Everything else is shown as raw bytes.

## Privacy

No full device address is stored or reaches the app. The root helper hands over only the last two bytes of each
address, a checksum of five characters made from it (the same for a device every time, so that its history can be
followed, but too short to give the address back), and the advertisement with every copy of the address in it
replaced by `xx`. Values made from such bytes show `?`.

## The week-long log

The helper listens all the time and keeps a week in `/data/minible/ble.db` (SQLite, root only) on the Echo, for
questions like "which devices were here when":

- `seen(minute, key, address, n, rssi_min, rssi_max, rssi_sum)`: per device and minute (Unix time / 60) how often
  and how strongly it was heard
- `payload(key, address, hex, first, last, n, rssi_max)`: every distinct advertisement in runs, one row per run
  with when it was first and last heard and its strongest signal (how close the device came): a value sent only once (a scale after weighing) is kept, the repeats in between cost
  nothing, and the end of a run shows when a device stopped sending it or left. After 5 minutes of silence the same
  advertisement starts a new run.
- `status(time, status)`: when the radio was off or the scan failed, so that "not seen" can be told from "not
  listening"

It is written every 15 minutes (sparing the flash; the app still sees everything up to now). On the Echo the scan is passive (`hardware/echo-show-5-gen2/scripts/passive-ble.sh`): it
only listens and sends nothing; the names some devices give only on request are missing then. In the background the scan runs at the balanced duty cycle, at full speed while minible
is on the screen.

## How it gets the data

An app receives BLE scan results only while the location setting is on, which the Echo Show keeps off. A root
helper scans instead and hands the advertisements over a local socket:
[`hardware/echo-show-5-gen2/blescan`](../hardware/echo-show-5-gen2/blescan/), installed with
`hardware/echo-show-5-gen2/scripts/install-blescan.sh`. Without it, minible shows "no helper".

How individuals, households, habits and anomalies are worked out, with every threshold: [THEORY.md](THEORY.md).
A tap on any device opens everything known about it.

Everything about the helper, the log and the passive-scan patch: [BLE.md](../hardware/echo-show-5-gen2/BLE.md).

## Building

`sh build.sh` builds `minible.apk` (see the top-level README); `sh test.sh` runs the decoder tests on the PC.
