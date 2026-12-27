# minitunnel: design and security plan

Status: agreed with the owner (2026-11-15), being built. Decisions: tunnels are logged on the device only; relay
through the broker only when asked for (`--relay`); the passphrase on the owner key is optional.

## Goal

From the owner's PC, anywhere on the Internet, reach the adb of a device (Echo Show, projector, TV box) that
stands behind somebody else's router, to get a root shell, install or update our apps and copy files:

```
minitunnel wohnzimmer shell
minitunnel wohnzimmer install minitv.apk
minitunnel wohnzimmer push local remote / pull remote local
minitunnel wohnzimmer adb <any adb arguments>
deploy.sh wohnzimmer minitv minicall      # build and install, one or more devices
```

Constraints from the owner: no server of our own; use what minicall already uses, the MQTT broker for finding
each other and a direct, encrypted connection between the two ends; adb (not a separate SSH server) on the device
side.

## How it works, in one paragraph

On the device a small service (`minitunnel serve`) keeps one outgoing TLS connection to the MQTT broker the
device's minitv already uses, and listens there for connection requests. On the PC, `minitunnel <device> ...`
publishes a signed request. Both ends gather their addresses with STUN (as minicall does), exchange them signed
through the broker, punch a direct UDP path through both routers (ICE) and open an encrypted WebRTC data channel
(DTLS, SCTP) over it. The device end connects that channel to its own adb on `127.0.0.1:5555`, nothing else; the
PC end offers it as a local TCP port, and the ordinary `adb` client connects there. When no direct path can be
found, the same bytes go end-to-end encrypted through the broker instead (relay mode, slower).

The device never listens on the network for this, and nothing is opened on any router.

## What is protected, and against whom

What is at stake: a root shell on devices in other people's homes (camera, microphone, everything on them), and,
through them, a foothold in those home networks.

| Adversary | Can do today | Must not be able to do with minitunnel |
|---|---|---|
| Anyone on the Internet | nothing (devices are behind NAT, no open port) | anything: there is still no open port |
| Anyone with the broker login (it is on every TV and phone, and in minitv's config files) | send minitv commands (`cmd/message`, `cmd/shell` if `shell=on`) | open a tunnel, or learn anything from the tunnel traffic; at most delay or block it (denial of service) |
| The broker operator (EMQX / HiveMQ cloud) | read and change every MQTT message | the same as above: read nothing, change nothing undetected, only block |
| Someone on the path (café WLAN of the PC, the relatives' network, a mobile carrier) | | read or change the traffic, or take over a session |
| Someone who replays old requests | | open a tunnel or confuse a running one |
| A thief of the PC's key file | | use it without the owner noticing; it must be revocable from another PC or over USB |
| A thief of a device | the device itself (root via USB already today) | use the device's key to reach any other device |

Not in scope: someone with physical access to a device (USB adb is root there by design, see the Echo's
DOCUMENTATION.md), and a PC that is already taken over while the owner uses it.

## Security design

### 1. Identities and authorization: keys, not the broker login

The broker login proves nothing (it is on many devices). Every decision rests on Ed25519 keys instead.

- **Owner key** (one per PC): `minitunnel keygen` writes `~/.config/minitunnel/owner.key` (mode 0600, never
  leaves the PC; a passphrase is optional and encrypts the file with scrypt and ChaCha20-Poly1305) and prints the public key. Several PCs: several owner keys.
- **Device key**: generated on the device at the first start of the service, in its own data directory
  (`/data/minitunnel/`, mode 0700, owner the service's own user, see 4.). Never leaves the device.
- **On the device**, `/data/minitunnel/authorized_keys` lists the owner public keys allowed in. A request signed by
  any other key is dropped without answer. The file can only be changed from a shell on the device (USB, LAN
  adb, or an existing tunnel); there is no remote command to add keys.
- **On the PC**, `~/.config/minitunnel/devices` pins each device: name, broker settings, topic, and the device's
  public key. It is filled during provisioning (see 6.) over USB or LAN adb, never from the broker (no "trust on
  first use" over the Internet). Answers signed by another key are dropped.

### 2. Signaling through the broker: signed, fresh, bound to one session

Topics below the device's minitv topic (so the broker ACL the owner already has covers them):
`<topic>/tunnel/req` (PC to device) and `<topic>/tunnel/<session>/...` (both ways). Nothing is retained.

Every signaling message is a JSON object with a detached Ed25519 signature over all of its fields:

- `session`: 128 random bits, chosen by the PC;
- `time` and `nonce`: the device accepts a request only within 60 s of its own clock and remembers nonces for that
  window: a replayed request is dropped (devices sync time with NTP, which the Echo's firewall already allows);
- `to`: the device's public key, so that a request for one device is useless on another;
- the sender's DTLS certificate fingerprint and its ICE credentials and candidates.

Because the DTLS fingerprints travel inside signed messages, the encrypted channel can only be completed between
the two key holders: a broker or network attacker who swaps candidates or fingerprints breaks the signature, and
one who forwards the packets elsewhere cannot finish the DTLS handshake. This is how WebRTC is meant to be secured
when the signaling itself is authenticated.

### 3. The connection itself

- **Direct**: pion ICE with STUN (the same public STUN servers as minicall, configurable); no TURN server (none to
  run). UDP only, to the addresses ICE found.
- **Encryption**: DTLS 1.2 with ECDHE (pion's defaults, AES-GCM or ChaCha20), fresh keys per session, certificate
  fingerprints pinned from the signed signaling (2.). No unencrypted mode exists; there is no switch to turn
  encryption off.
- **Relay fallback** (when ICE fails, for example both ends behind symmetric NAT): the stream goes through the
  broker on `<topic>/tunnel/<session>/data`, end-to-end encrypted with the Noise protocol (`Noise_KK_25519_ChaChaPoly_BLAKE2s`:
  both static keys are already known and pinned, so it needs no extra trust), with sequence numbers and
  acknowledgments for reliability. The broker sees only sizes and timing. Relay mode is used only when asked for
  (`--relay` on the PC, after a direct connection failed), never by itself: it counts against the broker's
  traffic allowance.
- **Only adb**: the device end connects the channel to `127.0.0.1:5555` (in the app for devices without root: to the
  port of Wireless debugging, on loopback too) and nothing else. It is not a general
  proxy: no other ports, no other hosts, so a tunnel can never be used to reach the relatives' network.

### 4. Least privilege on the device

- The service does **not** run as root. It runs under its own Linux user (a fixed uid from the range Android leaves
  free for vendor use, in group `inet` for network sockets), started by an init `.rc` file like echoscreen.
  Being root gains nothing: adb on loopback already gives root to whoever is let through, and a bug in the
  service's own code (MQTT, ICE, DTLS parsing) then cannot act as root by itself.
- **Firewall** (Echo, amazonblock): that uid is added to the allow list for outgoing traffic (MQTT over TLS,
  STUN and the ICE UDP path). Loopback to adb is already allowed for everyone. Nothing incoming is opened.
- **adb on the devices**: the Echo's adbd on 5555 has no authentication of its own (an existing, documented
  decision for the LAN). The projectors run adbd with key authentication: there the PC's adb key must also be
  authorized on the device, a second factor on top of the tunnel. A device whose adb is not reachable on loopback
  is not supported (no fallback to anything else).

### 5. Limits, visibility, off switch

- One tunnel at a time per device, closed after 15 minutes without traffic and after 4 hours in any case.
- **The device can never stay busy**: the one tunnel holds a lease that its control loop renews every minute. A
  tunnel whose handler stops renewing (stuck after a dropped connection, a deadlock, a bug) loses the lease after
  three minutes; the next request closes it and takes over. A PC that dies frees the device as soon as the
  connection is found dead (about 10 s; tested by killing the PC side with SIGKILL). A crash of the service frees it
  too: init restarts it, and the lease lives only in memory.
- Requests that fail the signature or time check are counted and rate limited; the service never answers them,
  so they cost the attacker more than the device.
- **Every tunnel is logged on the device** (logcat, tag `minitunnel`, and `/data/minitunnel/tunnel.log`): the
  time, the owner key's fingerprint, direct or relayed, how long and how many bytes. Not on MQTT: everyone with
  the broker login would see it.
- **Off switch**: the file `/data/minitunnel/disabled` stops the service from answering any tunnel request (set and
  removed only from a shell on the device). `authorized_keys` empty has the same effect. The MQTT gateway (below)
  keeps running: switching remote access off must not cut the device's own apps from the broker.
- **Revocation**: removing a key from `authorized_keys` takes effect for the next request; a running tunnel of that
  key is closed within one minute (the service rereads the file).

### 6. Provisioning (once per device, over USB or the home LAN)

`minitunnel provision <name> <adb serial>`:

1. checks that the serial is a USB or LAN adb connection (refuses a tunnel connection: keys are never set up
   through the Internet);
2. pushes the binary and the `.rc` file, creates the service's user directory and `authorized_keys` with the PC's
   owner key;
3. copies the broker settings from the device's own minitv (`/data/data/org.minitv/files/mqtt.conf`: host, port,
   user, password, topic, cafile) into the service's directory, readable only by the service; nothing is printed;
4. starts the service, reads the device public key back over the same adb connection and pins it on the PC.

### 7. Secrets and supply chain

- The broker password on the device stays in the service's own 0600 file; on the PC the devices file holds it too
  (0600). The owner key is the only thing that opens tunnels, and it never leaves the PC.
- Built from source here (`go build`, `CGO_ENABLED=0`, static, `-trimpath`), dependencies pinned in `go.sum`
  (pion, golang.org/x/crypto, an MQTT client, flynn/noise), no prebuilt binaries downloaded. The binary for the
  device is installed only by provisioning or by the owner over a tunnel.
- Updates of minitunnel itself (`minitunnel <device> self-update`): pushed over a running tunnel with its SHA-256;
  a separate root service started by init (it outlives the tunnel that the restart ends) checks the checksum with
  the installed binary, keeps the old one as `minitunnel.prev`, swaps and restarts, and puts the old one back if the
  new one is not connected and healthy within 90 s. Tested on the Echo, including a broken update.

### 8. What it does not do (on purpose)

- No password logins, no "accept any key the first time", no remote adding of keys.
- No TURN or relay server of our own; the broker relay carries only end-to-end encrypted data.
- No access to anything but the device's own adb.
- No retained MQTT messages for tunnels, no tunnel events on MQTT, no command to start or stop a tunnel from Home
  Assistant. (The gateway's clients retain their own state; that is theirs, not the tunnel's.)

## MQTT gateway for the device's own apps (agreed with the owner 2026-12-04)

### Why

The broker is EMQX Cloud Serverless. Its free plan carries 1,000,000 connection minutes a month; one connection
that is always up uses 43,200 (30 days) to 44,640 (31 days). Without a gateway an Echo holds three connections
(minitv, minicall, minitunnel), so about 7 devices fit; with one connection per device, 22 do. The owner plans about
20 devices. When the free minutes or the free traffic (1 GB a month) run out, the broker stops for every device,
unless a spend limit above 0 is set in the EMQX console (recommended: a few dollars, "remind me and keep billing").
Limits that also apply to the shared connection: 10 publishes per second and 10 subscriptions per client.

minitunnel is on every managed device, holds a connection anyway and runs from boot on, independent of any app.
So it carries the other apps' MQTT too. One way for every app, no second code path: an app on a device without
minitunnel has no MQTT.

### How

`minitunnel serve` listens on the abstract Unix socket `@minitunnel-mqtt` on the device. Clients speak JSON, one
object per line, both ways:

| From the client | Meaning |
|---|---|
| `{"op":"hello","name":"minitv"}` | first line; the name goes into the log |
| `{"op":"pub","topic":T,"payload":S,"retain":B,"id":N}` | publish (QoS 1); with `id`, an `ack` follows |
| `{"op":"sub","topic":F}` | subscribe (QoS 1); matching messages come as `msg` |
| `{"op":"will","topic":T,"payload":S,"retain":B,"device":B}` | published by the gateway when this client goes away without `bye`; with `device`, also the will of the gateway's own broker connection |
| `{"op":"bye"}` | a clean end: no will |

| From the gateway | Meaning |
|---|---|
| `{"op":"hello","topic":D,"connected":B}` | D is the device topic (minitv's), the one source of it |
| `{"op":"state","connected":B}` | the broker connection went up or down; after up, a client sends its state again |
| `{"op":"msg","topic":T,"payload":S,"retain":B}` | a message for one of the client's subscriptions |
| `{"op":"ack","id":N,"ok":B,"error":S}` | the broker confirmed (or not) the publish with that id |

Payloads are UTF-8 text (all our apps send text or JSON).

Rules:

- **Without root** (the app in `android/`): an app cannot read Android's package list, so the app writes one at each
  start of the binary, `packages.list` in the service's directory, with only the apps signed with its own key. Both
  apps are built for targetSdk 27: from 28 on, Android 9 and newer keep apps from connecting to each other's sockets.
- **Who may connect**: the peer's uid (`SO_PEERCRED`) must be root (the device's own root helpers, such as blescan)
  or the uid of one of the packages in `config.json` (`gateway.packages`, default `org.minitv`). The service reads
  the uids from `/data/system/packages.list` while it is still root at its start, then drops to its own uid as
  before (on the Echo too, the way the Magisk module already starts it). A package installed later is accepted
  after the next start of the service (an app update keeps its uid).
- **Which topics**: below the device topic and below the Home Assistant discovery prefix (`gateway.discovery`,
  default `homeassistant`), nothing else, no wildcards in `pub`. Never `<device>/tunnel/...`: the tunnel's
  signaling stays out of reach of the apps, both ways.
- **The device's last will**: MQTT has one per connection. The gateway's connection carries the will a client
  marks as the device's (`device` true) (minitv's `<device>/status` "offline"); it is kept in `will.json` in the service's
  directory, so that it is in place from the first connect after a start. A client's own will is published by the
  gateway when that client disconnects without `bye`.
  The device's client id is the same at every start (it ends in a hash of the device key): after a reboot the
  broker drops the connection from before it when the new one logs in, and sends its will then, before minitv
  reports "online". With a new id at every start the will came when the old connection's keep-alive ran out, over
  the "online", and the status stayed "offline" while the device worked.
- **No queue**: while the broker is away, `pub` fails (ack with ok false); clients keep their state and send it
  again on `state` connected. Retained messages carry the state across.
- **Failure isolation**: each client is served by its own goroutine, which recovers from a panic and closes only
  that client; a client that does not read is closed when its queue (100 lines) is full. The tunnel code shares
  nothing with it but the broker connection.
- **Logging**: connects, refusals and errors of clients (not their messages) in logcat and `tunnel.log` (which
  rotates at 512 KB, one old file kept).

On the Echo the service runs in the SELinux domain `su` (before: `adbd`; both are permissive on this boot image):
apps may connect to sockets of `su` processes through the rule jdwpallow loads at boot, and to those of `adbd` not.
On the Magisk devices the service runs in Magisk's domain; whether apps may connect there is to be checked on the
projector before minitv moves there.

### Clients, in this order

1. blescan (root, Echo): `<device>/scale`, retained, after each new weigh-in or battery reading and after every
   `state` connected: `{"battery": "ok", "weighins": [{"time": unix seconds, "weight": kg, "battery": "ok"}, ...]}`,
   the 10 newest, newest first, empty weigh-ins left out; each with the battery state of the session that read it.
2. minitv: its whole MQTT (status, state, telemetry, discovery, set/cmd) goes through the gateway; its own
   connection, its MQTT library and the broker login in its `mqtt.conf` go. Its other settings stay there.
3. Later, if wanted: minicall (its signaling also subscribes; it would then need the gateway on phones too).

## Changing the broker login (`minitunnel NAME set-login`)

The login is on every device, so it has to be changeable without a visit, and a mistake must not cost the device:
its only way in from outside is the broker connection that the change replaces. `set-login` therefore never takes
the working connection away before the new one is proven. What the caller sees is in LOGIN-CONTRACT.md; the steps:

| Step | What happens | If it fails |
|---|---|---|
| local | the PC logs in with the new login, subscribes and publishes to itself on the device's topic; with the call app asked for, a user name or password that its settings cannot hold is refused here | nothing was sent |
| connect | a direct tunnel over the current login (no relay: the password travels in it), login channel | nothing changed |
| store | the device keeps the candidate in `broker.next.json`, not in its configuration | discarded |
| probe | the device connects with it on a second connection: name, TLS, login, subscribe, publish and receive | discarded |
| trial | the apps move to the second connection; the first keeps listening for tunnel requests | back at once |
| confirm | the PC, on the new login, asks the device (signed), which answers on the new connection | back at once |
| live | the device's app (minitv) is asked to report again, and a report counts only when the device names it as sent over the new connection and the PC got it through the new login; skipped without such an app | back at once |
| commit | `config.json` is replaced by one rename; the old login is then in no file of the device | old login, or the new and proven one |
| record | the PC's device file gets the new login (a note written before the commit says which change is open) | finished by the next command |
| callapp | minicall gets the login sealed (ECDH P-256, AES-GCM, a key pair per login) in an `am broadcast` to its own receiver by component name, through adb in the tunnel; it tries the login itself and the PC asks for the outcome; skipped when the device says it has no call app | reported; the device is reachable |

Rules the code keeps:

- A trial that is not committed within 300 s, or whose connection breaks, ends with the apps back on the old
  connection. A stop, crash or power cut before the rename leaves the old login (the candidate file is deleted at the
  next start), after it the new one.
- A trial never ends in a dead connection: when its time is up while the old connection is down and the new one
  works, it goes on (checked again every minute) until the old one is back or the owner commits or aborts.
- A PC that was cut off after all checks had passed (its note for the commit is written) finishes the change with
  its next command for the device: it commits a trial that is still running, or learns which login the device has.
- A change that nobody can finish ends at once: when the login channel closes before the PC has reached the device
  through the new login (the PC was stopped, or its tunnel broke), the device goes back and takes the next change.
  A PC that is stopped (SIGTERM, Ctrl-C) sends "abort" behind whatever request is still under way.
- The rename is the commit. When the directory cannot be flushed after it, the change still counts as committed
  (the file says "new", and so would the next start); the log says that a power cut may undo it.
- The device's own connection takes the apps back from the trial's only when it was made with the committed
  login: the old login's connection coming back in that moment changes nothing.
- The live step cannot tell the app's report from somebody else publishing the very same payload on the same
  topic in the same seconds: MQTT does not say who sent a message.
- The password is never on shared storage, in a command line or in a log, on the device or the PC. The call
  app's copy goes only to the package `org.minicall` (a broadcast by component name cannot be taken by another
  app, unlike a socket name or a provider authority) and sealed, since a broadcast is a command line; there is no
  local port on the PC that another program could use. Android 7 has no `content write`, so nothing can be fed
  to an app over stdin there.
- A proposal from `provision --app` that is damaged or cannot be a configuration is logged and dropped; the
  service starts with the configuration it has.
- A file that was replaced but whose directory could not be flushed counts as written everywhere (device key,
  will, candidate, configuration, proposal).
- The apps get the broker connection whether or not the login may subscribe to the tunnel requests; that
  subscription is tried again until it works.
- Only the connection the apps are on delivers to them, so no command arrives twice while two connections exist.
- After the commit the device makes its own connection again with the new login (its fixed client id, its last
  will); the trial's connection carries everything until that one is up.
- The topic cannot be changed, nor the certificate file. The commit is accepted only from the owner key that began
  the change, and only after its request arrived on the trial's connection.
- `--test-only` runs everything up to the commit and then goes back.
- Provisioning again keeps a login set this way (minitv's file still has the old one); `--reset-login` drops it.
  With `--app` the device decides (the app gives its configuration to nobody): the PC writes a proposal
  (`provision.json`), the service keeps its changed login when it takes it and answers in `provision.done`. A PC
  that does not have the kept login is told so and writes no device file.
- A wrong login is an error with its reason ("the broker refuses the login") in the log and on the PC, not an endless
  silent retry; a subscription the broker refuses is an error, not a success.

Not covered, and not coverable from here: a new login that is deleted, restricted or over its quota later; the old
login deleted at the broker while a device is off; the update of minitunnel that brings this feature. The way back
is adb over USB or the LAN, and `minitunnel provision NAME --serial ... --reset-login`.

## The remaining risk, said plainly

- Whoever holds an owner key file (and its passphrase, if it has one) has root on every device that lists it. Keep
  it on one or two PCs; a passphrase is recommended.
- The Echo's adb on the LAN (5555, no authentication) is unchanged by this: anyone in the relatives' LAN already has
  root on it today. minitunnel adds no new way in from the LAN; turning 5555 off is a separate decision, and would
  then make minitunnel the only network way in.
- The broker (or anyone with its login) can block tunnels. Getting a shell then needs the LAN or USB, as today.

## Parts and plan

| Part | What |
|---|---|
| `minitunnel/` | Go module: `cmd/minitunnel` (one binary: `serve`, `keygen`, `provision`, `<device> shell/install/push/pull/adb/self-update`), `internal/signal` (signed messages, replay check), `internal/link` (ICE, DTLS data channel, relay with Noise), `internal/broker`, `internal/gateway` (the apps' MQTT) |
| `minitunnel/deploy.sh` | builds our APKs (or takes release APKs) and installs them on the named devices through minitunnel |
| `hardware/echo-show-5-gen2/` | `.rc` file, firewall allow-list entry for the service's uid, documentation |
| projector | the same, once its adb on loopback and root for provisioning are checked |

Order of work:

1. Signaling with tests first: sign, verify, wrong key, replay, stale time, wrong device, tampered candidates or
   fingerprints (each must be refused).
2. Direct link between two processes on this PC through a local test broker (`minicall/tests/minibroker.py`),
   then across two networks (PC on the phone's hotspot, device at home).
3. adb through it: `adb shell`, `adb install` of minitv (50 MB) and minicall, `adb push/pull`.
4. Relay mode with Noise, tested by blocking UDP on the PC.
5. Limits, logging, off switch, revocation, each with a test.
6. Provisioning and the Echo integration (uid, firewall, init), then the projector.
7. `deploy.sh`, documentation, and a review of the whole against this document before the first commit.
