# Bluetooth LE reception on the Echo Show 5 (2nd gen)

What the Echo can receive over Bluetooth LE, how [minible](../../minible/) gets it, how it is kept for a week, and
how the Bluetooth stack was patched so that the Echo only listens. Found and done on 2026-12-01.

## 1. Summary

- The Echo's Bluetooth chip (MediaTek, through `/dev/stpbt`) receives BLE advertisements well: at home about 45
  devices and 700 advertisements in 15-30 s, 50-70 devices per minute, 130-140 addresses in 5 minutes.
- Apps cannot get scan results here: since Android 6 a scan delivers results to an app only with the location
  setting on, and this Echo keeps location off. A root helper (`blescan/`) scans instead and hands the results to
  minible over a local socket.
- No full device address is stored or shown anywhere: see [section 4](#4-privacy).
- Android 7 scans **actively**: it answers every device that offers a scan response with a scan request (about 17
  per second here, from a random address). Neither Android's API nor Amazon's layer can change that. A two-byte
  patch of the Bluetooth stack makes it **passive**: the Echo then sends nothing at all. `/system` keeps Amazon's
  original; a patched copy in `/data` is bind-mounted over it at every boot (`scripts/passive-ble.sh`,
  `passivebt/`).
- The Echo does not advertise anything itself (no advertising command in the HCI log).

## 2. Components

| Part | Where | What |
|---|---|---|
| `BleScan` | `blescan/BleScan.java`, run as `/system/framework/blescan.jar` | root helper: scans, masks addresses, serves the abstract socket `minible`, answers log queries |
| `BleLog` | `blescan/BleLog.java` | the week-long SQLite log `/data/minible/ble.db` |
| init service | `blescan/blescan.rc`, `blescan/blescan.sh` | starts the helper at boot in the `su` SELinux domain |
| installer | `scripts/install-blescan.sh` | builds the jar, pushes jar, script and rc file to `/system` |
| passive patch | `scripts/passive-ble.sh` | makes the patched copy of the device's own `bluetooth.default.so` in `/data/minible`, installs passivebt, `--revert` |
| passivebt | `passivebt/passivebt.rc`, `passivebt/passivebt.sh` | at `post-fs-data`: bind-mounts the copy over the original if the original is still the build it was made from |
| app | [`minible/`](../../minible/) | near, history, households, values, list, details; decoder, linker and statistics (THEORY.md) |

### 2.1 Why root, and why app_process

`BluetoothLeScanner` works from a plain `app_process` program as root (uid 0 passes the permission checks, and
uid 0 gets results with the location setting off), with two steps that are not obvious:

1. `Looper.prepareMainLooper()` before anything else: the scanner delivers its callbacks through a Handler.
2. `ActivityThread.systemMain()` (by reflection) before the first scan. Without it the scanner hands the
   Bluetooth service a null "op package name", and `startScan` fails inside the binder call with
   `NullPointerException: Name can't be null` (logcat tag `Binder`). On API 25 `BluetoothLeScanner` has no
   `mOpPackageName` field and only the constructor `(IBluetoothManager)`, so the name cannot be set any other way;
   it comes from `ActivityThread.currentOpPackageName()`.

The same `systemMain()` step is what `MicPipe` needs for `AudioRecord` (see MIC-AND-HOTWORD.md).

### 2.2 Why the su domain

The init service starts in `adbd`'s SELinux domain (permissive on this boot image, like `echowake`), and
`blescan.sh` switches to `u:r:su:s0` with `runcon`. The reason is the app side: minible runs as an untrusted app,
and the only rule that lets apps connect to a root process's socket is the one [jdwpallow](jdwpallow/) adds
(`allow appdomain su:unix_stream_socket connectto`). Nothing lets apps connect to `adbd`.

### 2.3 The socket protocol

Abstract Unix socket `minible`, one JSON object per line.

From the helper:

```
{"k": "ab3cd", "a": "6C:34", "c": 1, "r": -71, "d": "0201061aff4c00..."}   an advertisement
{"s": "scanning"}                                                          a status: scanning, scanning (background),
                                                                           bluetooth off, scan failed <code>
{"sessions": [[key, short address, type, first, last, rssi max, n, hex], ...]}   answer to a query
```

- `k`: five base32 characters of the SHA-256 of the 6 address bytes (25 bits): the same for a device every time,
  too short to give the address back.
- `a`: the last two address bytes.
- `c`: the two top bits of the address: 3 static random, 1 resolvable private, 0 non-resolvable private (the last
  two change every few minutes). A public address can look like any of them; Android 7 does not tell the address
  type in scan results.
- `r`: RSSI in dBm.
- `d`: the advertisement (AD structures, padding removed) in hex, every copy of the address bytes in it (in either
  byte order) replaced by `xx`.

To the helper: `{"q": "sessions", "since": <Unix seconds>}`. The answer lists per device its sessions (runs of
minutes with gaps of at most 5 minutes) with the strongest signal and the latest advertisement.

### 2.4 Scan modes

| Who is connected | Android scan mode | What the HCI log shows (interval/window) |
|---|---|---|
| nobody (background) | `SCAN_MODE_BALANCED` | 5000/2000 ms when active, 5000/5000 ms when passive |
| minible | `SCAN_MODE_LOW_LATENCY` | 11.25/11.25 ms (continuous) |

Duplicate filtering is off (`hci le set scan enable 1, duplicate filtering 0` in logcat), so every advertisement
is reported, not only the first per device.

Android 7 turns a scan that has run for 30 minutes into an *opportunistic* one, which receives results only while
some other app scans (the scan timeout in the Bluetooth app's `ScanManager`). The stack keeps counting results for
it (`dumpsys bluetooth_manager`: "Current scan duration", "Total number of results"), but they no longer reach the
helper. Seen on 2026-12-01: a scan started at 16:38, the last advertisement arrived at 17:08, and nothing after
that until the helper was restarted. The helper therefore restarts its scan every 25 minutes (`RESTART_MS` in
`BleScan.java`). Restarting more often would run into the other limit of Android 7: more than five scan starts
within 30 seconds block the app's scans for a while.

### 2.5 The log

`/data/minible/ble.db` (SQLite, directory mode 700, root only), pruned to 7 days once an hour. A changed schema
raises `VERSION` in `BleLog.java`; an older database is then started anew. About 6.6 MB a day of data, so about
45-50 MB after a week, where it stays (freed pages are reused).

Writing spares the Echo's eMMC (8 GB, not replaceable; its own wear estimate read 0-10 % used on 2026-12-02). The
first version wrote every minute, updated every open advertisement run in place and kept two indexes on the changing
"last seen" column: about 31 MB written per hour (`write_bytes` in `/proc/PID/io`) for 0.3 MB of data per hour.
Now:

- one transaction every 15 minutes, with finished minutes only (each minute's row is written once);
- an advertisement run is written once, when it has ended (5 minutes of silence); one that goes on longer is saved
  every hour, so that a crash loses at most that much of it;
- a write-ahead log instead of the rollback journal (appends, no copy of every changed page) with
  `synchronous = NORMAL`;
- one index on `payload` (`key`, for a device's details) instead of two that every update rewrote;
- the app's queries (once a minute while it is open) see what is still only in memory: it is written inside a
  transaction that is rolled back, so the flash never sees it.

On termination: init stops a service with SIGKILL, and an `app_process` program gets no shutdown broadcast. So the
helper writes everything when `sys.shutdown.requested` appears (Android sets it at the start of every shutdown and
reboot, many seconds before processes are killed), and `install-blescan.sh` creates `/data/minible/flush` and waits
until the helper has written and removed it before it stops the service. A crash or a power cut loses at most 15
minutes; the app counts them as not listened (THEORY.md, coverage), so they never look like devices leaving.

| Table | Rows | Purpose |
|---|---|---|
| `seen(minute, key, address, type, n, rssi_min, rssi_max, rssi_sum)` | per device and minute | who was here when, how strongly |
| `payload(key, address, hex, first, last, n, rssi_max)` | per distinct advertisement and run | every value that was sent, even once; a run ends after 5 minutes of silence |
| `status(time, status)` | per change | when the radio was off, to tell "not seen" from "not listening" |
| `weighins(scale_time, time, member, user_type, weight, flag)` | per weigh-in the scale stored | the weight history (section 11); never pruned |
| `scalebattery(time, state)` | per scale session | the scale's battery state (0 ok, 1 low, 2 very low); never pruned |

Repeats between the first and the last advertisement of a run cost nothing; the end of a run shows when a device
stopped sending it or left.

Reading it from a PC (it holds no full addresses):

```bash
adb shell 'cat /data/minible/ble.db > /data/local/tmp/ble.db'
adb pull /data/local/tmp/ble.db
adb shell rm /data/local/tmp/ble.db
```

## 3. What is around (2026-12-01, at home)

In 5 minutes, before any change of the scan: 134 addresses. 50 Apple Find My (AirTags, iPhones), about 44 other
Apple messages (Nearby Info, Handoff, AirPods, AirPlay), 6 Windows PCs (Microsoft Connected Devices beacons), 5
Samsung, 4 Google Fast Pair (two JBL Live 770NC headphones), 1 Mi Smart Band 4, 5 Govee lights (H60C1, H6022,
H6046, H619A, H60A6: model and state bytes only, under company ID 0x8843, which nobody was assigned), 3 iBeacons (two
with Estimote's UUID), an e-bike ("Fiido_X"), 17 that send nothing identifiable, and one Xiaomi MiBeacon (product
0x59FF, encrypted: its values need the device's bindkey).

No thermometer, scale or BTHome sensor was in range. Sensors broadcast their values in the advertisement itself,
not in the scan response, so passive scanning loses none of them.

## 4. Privacy

- The helper is the only place where full addresses exist, in memory, for the moment of one scan result. Neither
  the socket, nor the log, nor the app, nor any tool here ever sees one.
- `xx` masking: Mi Band, Ruuvi, ATC thermometers and others repeat their address in their data.
- The five-character key is the same for a device every time (that is what makes "when was it here" possible);
  25 bits are not enough to get the address back, but enough to check a known address against it.
- The HCI snoop log used for the checks below does hold full addresses: it was read only by a counting script
  that prints none, and deleted on the device and the PC right after.

## 5. Active scanning, and why it matters

Seen in the HCI log (2.5 minutes, minible connected, before the patch):

| | |
|---|---|
| `LE Set Scan Parameters` | type **active**, own address type **random** (set once with `LE Set Random Address`) |
| advertisements received | 4,908 `ADV_NONCONN_IND`, 2,569 `ADV_IND` |
| scan responses received | **2,569**: exactly one per scannable advertisement |
| advertising commands | none |

So the Echo sent a scan request for every scannable advertisement it heard, about 17 per second, each one telling
the devices around that an Echo (with a random address) is there. What active scanning gains: the scan response,
which is mostly a name or extra manufacturer data. What it does not gain: sensor values, beacon IDs, anything a
device broadcasts anyway.

### 5.1 No setting for it

- Android 7's API has no scan type (`ScanSettings` has only the mode, i.e. duty cycle).
- The stack is AOSP Bluedroid (`/system/lib/hw/bluetooth.default.so`) with Amazon's "BTPM" layer on top
  (`libbtpm_core.so`, `libbtpm_jni.so`, `com.android.bluetooth.amznbtpolicymgr.AmazonBtPolicyManagerAdapter` in
  `/system/app/Bluetooth/Bluetooth.apk`). Both scan paths, Android's `gattSetScanParametersNative(III)` and
  Amazon's `leSetScanParameters(III)` / `btpmLeSetScanParametersNative(III)`, take the client, the interval and the
  window, no type.
- `/system/etc/bluetooth/bt_stack.conf` holds only log and trace switches; no system property is read for it.
- In the native code, `BTM_BleSetScanParams(client_if, interval, window, scan_mode, cb)` takes a mode, and the
  callers always pass 1 (`BTM_BLE_SCAN_MODE_ACTI`).

## 6. The patch

### 6.1 What it changes

| | |
|---|---|
| File | `/system/lib/hw/bluetooth.default.so`, 1,342,060 bytes |
| Original SHA-256 | `18f9e41b6af5cbbf88d5c9a32b491faa60e3a2d4a306375c64850669a54038e7` |
| Patched SHA-256 | `51bbd503505fa89429b0db23d2a8c63064ecd530c1543379d05f4e92063809e7` |
| Function | `BTM_BleSetScanParams` (found by its log string, see 6.3) |
| Address | `0xa4468` (Thumb), file offset `0xa0468` (the first LOAD segment maps offset 0 to address `0x4000`) |
| Before | `1f 46` = `mov r7, r3` (keeps the `scan_mode` argument) |
| After | `00 27` = `movs r7, #0` (scan mode 0, passive) |

```
a4454:  stmdb   sp!, {r4, r5, r6, r7, r8, lr}
a4458:  sub     sp, #8
a445a:  mov     r8, r0          client_if
a445c:  ldr     r0, [pc, #300]
a445e:  mov     r4, r1          scan_interval
a4460:  ldr     r6, [sp, #32]   callback
a4462:  add     r0, pc
a4464:  movw    r1, #0x4c8c
a4468:  mov     r7, r3          scan_mode   <- patched to: movs r7, #0
a446a:  mov     r5, r2          scan_window
...
a44b4:  cmp     r7, #2
...
a452c:  cmp     r7, #1          only 0 (passive) and 1 (active) are accepted
a452e:  bhi.n   ...
```

`movs` sets the flags where `mov` does not; nothing reads them before the next compare (`cmp r0, #4` at `a4470`).

The function stores the mode in the stack's state (`btm_cb.ble_ctr_cb.inq_var.scan_type`). From there it goes
into the `LE Set Scan Parameters` command, and into the decision in `btm_ble_update_inq_result` whether to hold a
connectable device's advertisement back until its scan response arrives. With the patch both say passive, so every
advertisement is reported at once.

### 6.2 The first attempt, and why it was wrong

The first patch (`0x92d52`, `mov r7, r0` -> `movs r7, #0`) sat in the function that builds the HCI command
itself: it found the command by its bytes (`0x0b 0x20 0x07`, opcode `0x200B` and parameter length 7) and forced
the scan type byte there. The HCI log looked right (type passive, one scan response in 75 s), but the stack still
believed it scanned actively, so it held back every `ADV_IND` (connectable) advertisement, waiting for a scan
response that never came. Every connectable device vanished: Govee lights, Mi Band, Windows PCs, Apple Nearby
Info. Only non-connectable advertisements were reported (about half the devices per minute). Seen in minible's
log from 15:55 to 16:03 on 2026-12-01, then reverted. Lesson: check the result where it is used, not only on the
wire.

### 6.3 How it was found

1. Pull `bluetooth.default.so` (stripped: no symbols) and disassemble it on the PC:
   `arm-linux-gnueabihf-objdump -d -M force-thumb bluetooth.default.so`.
2. The function's log strings are still in the file (`BTM_BleSetScanParams` at file offset `0x128a17`). Position
   independent code loads a string as `ldr rN, [pc, #imm]` followed by `add rN, pc`: string address = literal +
   address of the `add` + 4. Searching all such pairs for the string's address found the function at `0xa4454`.
3. Its arguments follow AOSP's signature; `r3` (the 4th argument) is the mode, and the range check
   `cmp r7, #1; bhi` confirms it.

### 6.4 Installing, checking, undoing

```bash
./scripts/passive-ble.sh
./scripts/passive-ble.sh --revert
```

`/system` keeps Amazon's original. The script:

- hashes the real file in `/system` on the PC (the Echo has no `sha256sum`). It reads it through a read-only bind
  mount of `/system` itself, because the library's own path shows the patched copy once that is mounted;
- patches only the build with the original SHA-256 above, and refuses any other (an update would bring another
  build, with other offsets);
- keeps the original on the PC (`backup-bluetooth/bluetooth.default.so.orig`, ignored by git: it is Amazon's file
  and not ours to publish);
- writes the patched copy to `/data/minible/bluetooth.default.so.passive` (owner root, mode 644, label
  `system_file`: the Bluetooth process may only map files labelled like the stack it replaces) and the SHA-1 of
  the original and of the copy to `/data/minible/bluetooth.default.so.sha1` (the Echo has `sha1sum`);
- installs `passivebt.sh` and `passivebt.rc` (an init service at `post-fs-data`, in `adbd`'s permissive domain
  like jdwpallow), runs it once, and restarts Bluetooth: disable, kill `com.android.bluetooth` (a new process is
  needed to load the library from the mount; disabling alone keeps the old one), enable;
- checks which file the new process has mapped: the device number in `/proc/PID/maps` (hex) must be `/data`'s
  (decimal in `/proc/self/mountinfo`), here `b3:10` = `179:16`.

At every boot `passivebt` mounts the copy before the Bluetooth process starts, but only when the original's SHA-1
is still the one recorded and the copy's is intact; otherwise it logs why (`logcat -s passivebt`) and the
original stays in use. `--revert` removes the copy and the hashes, unmounts and restarts Bluetooth.

Pitfalls met on the way:

- Writing a library that a running process has mapped kills that process: Bluetooth must be off and its process
  gone before the file or the mount under it changes.
- toybox `mount` cannot remount a bind mount of a single file read only ("Device or resource busy"); the copy
  stays a read-write mount, it is root's alone.
- No `awk` on the Echo: `cut` instead.
- An earlier version of this script patched `/system` itself; the script puts the original back first when it
  finds that state.

Checked on 2026-12-01: after a reboot `passivebt` had run, the stack was mapped from `/data`, Bluetooth was on, and
`sha1sum` of the real `/system` file (through the bind mount of `/system`) was the original's.

### 6.5 How it was checked

The HCI snoop log is switched on in `bt_stack.conf` (`BtSnoopLogOutput=true`; `BluetoothAdapter.configHciSnoopLog`
is refused by this stack) and takes effect at the next Bluetooth start. It is written to
`/data/misc/bluetooth/logs/btsnoop_hci.log`. A counting script read the commands and events (no addresses
printed):

| | before | first attempt | patch |
|---|---|---|---|
| scan type set | active | passive | passive |
| scan responses | 2,569 in 147 s | 1 in 75 s | **0 in 167 s** |
| `ADV_IND` reported to apps | yes | **no** | yes |
| devices per minute in the log | 45-74 | 23-41 | 49-69 |

Right after Bluetooth starts, the stack sets active parameters once through another path and enables the scan for
a moment, before minible's scan sets passive ones; no scan response was received in that moment.

### 6.6 Risks

- The patch is tied to one build of the stack; Fire OS updates are blocked on this unit (see section 9 of
  DOCUMENTATION.md), and the script refuses any other build.
- `/system` is not changed (apart from our own `passivebt` files). Removing the copy, or any update of the
  stack, brings back active scanning at the next boot, never a broken stack.
- Passive scanning loses the scan responses: some names (some devices only show up as their kind) and extra data
  of the few devices that send it only on request.

## 7. Linking devices that change their address

Phones and many accessories change their address every few minutes on purpose. minible's `Linker` joins the
addresses of one device into a track, as far as the evidence allows:

1. **Token** (Becker et al., "Tracking Anonymized Bluetooth Devices", PoPETs 2019): bytes some devices keep across
   the change. A Windows beacon's last 23 bytes (about an hour), an iPhone's Handoff counter and data (until the
   user acts). Equal tokens within 15 minutes join; different tokens never join.
2. **Timing**: the old address goes quiet and the new one starts within 60 s, same kind of advertisement, same
   identity (name or beacon ID, or none), strongest signal within 10 dB, both addresses of the rotating types.

A guess, not a proof: two phones of one kind that rotate at the same moment can swap tracks.

Apple's Nearby Info is decoded after github.com/furiousMAC/continuity (`messages/nearby_info.md`): what the device
is doing (locked, screen on, call, driving, watch on wrist) and a few flags; that project marks some bits
uncertain. Projects with related ideas: ESPresense and Bermuda (distance from RSSI, smoothing, timeouts),
andrewjfreyer/monitor (arrival/departure debouncing), Home Assistant's `private_ble_device` (exact resolution of a
device's rotating addresses with its identity key, which needs pairing and full addresses).

What minible makes of the log (individuals, households, appliances, habits, anomalies): [THEORY.md](../../minible/THEORY.md).

## 8. Setting it up on another unit

On a rooted cronos with [jdwpallow](jdwpallow/) installed (apps may connect to the helper only through its rule):

```bash
sh ../../minible/build.sh              # the app, and the build inputs the helper's build uses
./scripts/install-blescan.sh           # the helper and its init service; reboot once
adb install -r ../../minible/minible.apk
./scripts/passive-ble.sh               # optional: passive scanning
```

The Bluetooth radio must be on (`privacy-hardening.sh` keeps it on unless `--disable-bluetooth`). Check:
`adb shell getprop init.svc.blescan` says `running`, `ls /data/minible` shows `ble.db`, minible's header says
`scanning`.

## 9. Asking the log

Pull it as in [2.5](#25-the-log), then for example with `sqlite3 ble.db`. Times are Unix seconds; `minute` is
seconds / 60. The file holds what was written up to the last 15-minute write; the app sees the rest too.

Which devices were heard in the last hour, how often and how strongly:

```sql
SELECT key, address, sum(n) AS adverts, max(rssi_max) AS strongest,
       datetime(min(minute) * 60, 'unixepoch', 'localtime') AS first,
       datetime(max(minute) * 60, 'unixepoch', 'localtime') AS last
FROM seen WHERE minute >= (strftime('%s', 'now') - 3600) / 60
GROUP BY key ORDER BY strongest DESC;
```

Which devices heard regularly in the half hour before stopped in the last two minutes:

```sql
SELECT key, address, datetime(max(last), 'unixepoch', 'localtime') AS last
FROM payload GROUP BY key
HAVING max(last) < strftime('%s', 'now') - 120
   AND key IN (SELECT key FROM seen
               WHERE minute >= (strftime('%s', 'now') - 1920) / 60
               GROUP BY key HAVING count(*) >= 5);
```

When was a device near (by its key), minute by minute:

```sql
SELECT datetime(minute * 60, 'unixepoch', 'localtime'), n, rssi_max, rssi_sum / n AS rssi_avg
FROM seen WHERE key = 'ab3cd' ORDER BY minute;
```

Was the radio listening at all (gaps in `seen` mean "not heard" only when no `bluetooth off` is in between):

```sql
SELECT datetime(time, 'unixepoch', 'localtime'), status FROM status ORDER BY time;
```

Two cautions:

- A disappearance is often an address change: a phone's old key ends and a new key of the same kind starts within
  a minute. minible's Linker joins those (section 7); a plain query does not. Decoding the `hex` of `payload`
  (minible's `Decoder`, also usable on a PC: `minible/test.sh` shows how to compile it without Android) tells the
  kind.
- Restarts of Bluetooth (by `passive-ble.sh`, a reboot, switching the radio) leave gaps of half a minute or more
  for every device.

## 10. Running for years without maintenance

What grows, and where it stops:

| What | Limit |
|---|---|
| `seen`, `payload`, `status` in `ble.db` | 7 days, pruned once an hour; SQLite reuses the freed pages, so the file stays at its size after a week (24 MB on 2026-12-15) |
| `weighins`, `scalebattery` in `ble.db` | kept for good: a few rows a day, some kilobytes a year |
| `ble.db-wal` | checkpointed by SQLite (about 0.5 MB) |
| `/data/minitunnel/tunnel.log` | 512 KB, then it becomes `tunnel.log.1` (one old file kept) |
| logcat | Android's ring buffer |

What heals itself:

- the helper (`blescan`), minitunnel: init restarts them when they end;
- scan failures ("scan failed 2" at a scan restart): retried after 60 s;
- Android's Bluetooth stack stuck on the scale: restarted automatically (section 11.4);
- a stuck scale: the Echo says so once; only taking out its batteries helps (section 11.4).

## 11. The Xiaomi S200 scale

The helper reads the weigh-ins of a Xiaomi Body Composition Scale S200 over a short connection, announces the
weight with a beep and speech, keeps them in `weighins`, and publishes them over MQTT. The protocol is in
[S200-PROTOCOL.md](S200-PROTOCOL.md); the code is `blescan/S200.java` (sessions), `blescan/MiBeacon.java`
(broadcasts), `blescan/Recovery.java` (Bluetooth restarts). Its BLE key and login token come from minible's
settings and are kept in `/data/minible/keys` and `/data/minible/tokens` (root only), never in the repository.

### 11.1 When it connects

Only on an event, never on a timer, one session at a time:

- after a weigh-in the scale asks for a connection: its frames carry the "solicited" bit (frame control 0x0200,
  frames 0x5B10) for minutes. A session starts once it has asked for 20 s without a status frame (object 0x6623):
  before each status burst (every few hours) it asks for some seconds too, and then it takes no connection;
- a weigh-in broadcast (object 0x4E16, with the weight) starts one too, and is announced at once. The scale sent
  one only once in two weeks, so it cannot be the only trigger;
- by hand: `touch /data/minible/readscale` reads the scale at its next frame (it is quiet for minutes after a
  session; the request waits).

Not on the frame counter: it goes up in status bursts as well. That trigger connected during status bursts, every
such session failed, and one left the scale stuck (2026-12-15).

### 11.2 A session

Scanning pauses, the helper connects, logs in with the token, reads every stored weigh-in (6.1), stores them and
writes the log through to flash, then acknowledges them (6.2), and the scale deletes them, as the Xiaomi app does.
It reads the battery state (7.6), disconnects and waits for the disconnect before it closes the connection
(closing at once left the link up and kept the scale awake). Then scanning goes on. A session takes about 4 s. The
result is in the status line (`status` table, minible's header), e.g.
`scale: read 3 stored weigh-ins, acknowledged 3, battery ok`.

Why acknowledge: the scale keeps asking for a connection while it holds weigh-ins nobody acknowledged; without it
the helper read the same weigh-ins every 30 s (2026-12-15). Weigh-ins that could not be written to flash are not
acknowledged and stay on the scale. A session also starts only when the scale's frame counter has moved on since
the last one (a weigh-in moves it).

The clock is not set: after each set the scale saved its newest weigh-in again under the new time and asked for a
connection to hand it over, which made a loop of sessions and announced weigh-ins that nobody made (2026-12-15).

A weighing that ends while a session is connected comes as a finished event (5.4) instead: the scale does not store
it then, so it is logged, published and announced from that event. On connecting the scale also sends its last
weigh-in again as finished; any weigh-in is announced only when it is at most 3 minutes old, so that an old one is
never said again (a helper that has just started does not remember what it said).

The scale keeps some weigh-ins twice, a fixed time apart (74 s on 2026-12-15): two of the same weight within
2 minutes count as one weighing in MQTT and in minible (the table keeps both).

### 11.3 MQTT

Through minitunnel's gateway (no connection of its own): `<device topic>/scale`, retained, after each new weigh-in
or battery reading and after every reconnect:

```json
{"battery": "ok", "weighins": [{"time": 1790000000, "weight": 72.35, "battery": "ok"}, ...]}
```

The 10 newest weighings, newest first, `time` in Unix seconds, `weight` in kg; each with the battery state of the
session that read it. On the Echo itself it can be read without the broker login through the gateway (a root
client on `@minitunnel-mqtt` that subscribes to the topic).

### 11.4 When it does not work

| Symptom | Cause | What happens |
|---|---|---|
| status `scale silent since a failed connection at HH:MM: possibly stuck` | the scale's Bluetooth hangs after a failed connection (seen 2026-12-15, 11 h) | the Echo says once: "Die Waage hängt. Bitte die Batterien zehn Sekunden herausnehmen." Take the batteries out for 10 s; the scale keeps its weigh-ins |
| status `scale: no connection: no answer from the stack in 20 s` | Android's Bluetooth stack gives no answer at all to connection attempts to the scale (seen 2026-12-13 to 12-15, every attempt) | after 2 such sessions in a row the helper restarts Android's Bluetooth process and then itself (`Recovery`), at most once in 6 hours; init starts the helper again and it connects only 60 s later |
| status `scale: no connection: status N, state M` | the stack answered with an error | logged; the next weigh-in tries again |
| weigh-ins missing in MQTT | no session since | `touch /data/minible/readscale` |

The Bluetooth restart by hand: `touch /data/minible/restartbt` (the same path as the automatic one; the time of the
last restart is that of `/data/minible/btrestarted`). Tested on 2026-12-15: the Bluetooth process and the helper
came back within 10 s, minitunnel's gateway had the helper again 3 s later, scanning resumed.

Why the helper restarts itself too: a scan started before the Bluetooth process was replaced hears nothing from the
new one (seen 2026-12-15).

### 11.5 Scale only (the default), or all devices

By default the helper listens to the scale alone: the stack hands over Xiaomi frames only (a scan filter on service
data 0xFE95), and the helper drops every frame that is not the scale's before it is logged or sent to minible.
minible then shows the scale and nothing else. Collecting what all the devices around send (other people's phones
and watches among them) has to be switched on: mode `all`. When it is switched off again, the log of other devices
ages out within its 7 days.

- by hand: `echo all > /data/minible/scanmode` (or `scale`, the same as no file), then restart the helper
  (`stop blescan; start blescan`);
- over MQTT: publish `scale` or `all` to `<device topic>/set/blescan` (retained, so that it holds after restarts as
  well); the helper keeps it in `/data/minible/scanmode` and switches at once;
- the mode in force: `<device topic>/blescan/mode` (retained), and in the status line ("..., scale only").

## 12. Open points

- One Xiaomi device (MiBeacon, product 0x59FF, strong signal, so probably inside) sends encrypted values. Reading
  them needs its bindkey (from the Xiaomi cloud); MiBeacon v5 is AES-CCM with that key.
- Own devices could be recognized exactly through their changing addresses with the identity key exchanged in
  pairing (how Home Assistant's `private_ble_device` does it). Untested whether this stack reports the resolved
  identity in scan results.
- Distance: RSSI only. Projects like ESPresense and Bermuda turn it into meters (reference power about -59 to -65
  dBm at 1 m, path loss exponent 2.7 to 3, smoothing over 10 to 20 readings, ignoring jumps faster than walking
  speed); not done here.
- Right after Bluetooth starts the stack scans actively for a moment through another path than
  `BTM_BleSetScanParams` (two active `LE Set Scan Parameters` with an enable in between, before minible's or the
  helper's scan sets passive ones).
- Names that devices send only in their scan response are missing with passive scanning.
