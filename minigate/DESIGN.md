# minigate: design and plan

Status: plan for review. Nothing is built yet.

## Goal

A Snom desk phone anywhere on the Internet calls the Echo Show (and the Echo calls the Snom), without a SIP
service and without router configuration, the way two minicall devices call each other: call setup over the MQTT
broker, then a direct, encrypted connection between the two homes. The Snom cannot do that itself (closed firmware,
no MQTT, no ICE), so a small gateway next to it does: one static binary on an Orange Pi Zero in the Snom's LAN.

```
Snom ──SIP + RTP (G.711), in its own LAN──> minigate ──MQTT (setup) + ICE/DTLS-SRTP (audio)──> Echo (minicall)
```

To minicall, minigate is just another device: the Echo has a contact `Snom=mqtt:<minigate's topic>` and calls it
or is called by it like the moto phone. To the Snom, minigate is its local SIP server (registrar) and the far end of
every call.

## What the person at the Snom sees

- Lift the handset, press one key ("Echo", a function key) or dial a short number: the Echo rings briefly and
  answers by itself (as for every minicall contact); talk.
- When the Echo calls (its "Snom" button, or minitv's `cmd/call`), the Snom rings like any call; lift the handset.
- Hang up on either side ends it on both. Busy, no answer, Echo offline: the Snom hears the usual tones.
- Audio only: the Snom has no camera. The Echo shows the caller's name instead of a picture (see 4.).

## Parts

One Go program, `minigate`, built static (`CGO_ENABLED=0`, `GOARCH=arm GOARM=7` for the Orange Pi Zero's
Allwinner H2+/H3; arm64 for the newer Zero 2/3), dependencies pinned in `go.sum`, `GOTOOLCHAIN=local`:

| Part | What | Library |
|---|---|---|
| MQTT side | minicall's signaling below its own topic: `T/offer`, `T/answer/ID`, `T/bye/ID`, `T/status` (retained, last will) | Eclipse paho (as minitunnel) |
| WebRTC side | one audio-only PeerConnection per call: ICE with STUN through both routers, DTLS-SRTP | pion (as minitunnel) |
| SIP side | registrar for the one Snom (digest login), user agent for INVITE / ACK / BYE / CANCEL, both directions | emiago/sipgo (pure Go) |
| Bridge | RTP between the Snom (plain RTP in the LAN) and the Echo (SRTP): G.711 packets passed through, no decoding | own, small |
| Config | `/etc/minigate.conf`: broker (as minitv/minicall), own topic, the Echo's topic and name, the Snom's SIP login | |

Codec: G.711 (PCMA, PCMU) on both legs, so audio is forwarded packet by packet: no codec library, no C, little
CPU. minicall loads G.711 next to Opus; that the Echo really accepts G.711 on its WebRTC path is the first thing to
verify (step 1). If it insists on Opus, the gateway needs an Opus encoder and decoder: libopus with cgo, still one
static binary (zig as the C compiler, musl), but no longer pure Go; a Snom that speaks Opus itself (newer firmware
of the D7xx series) would avoid even that.

## Security

What is at stake: the Echo answers its contacts automatically (camera and microphone on), and minicall's
babyphone opens them without a ring. The gateway must not become a way in.

1. **The Snom side stays in the LAN.** minigate listens for SIP and RTP only on the LAN interface and accepts SIP
   only from private addresses; no port is forwarded on any router (nothing needs one). The Snom registers with a
   user name and password (SIP digest); only the registered Snom may call, and calls to the Echo go only to the
   one configured Echo, so the gateway is no open SIP relay.
2. **The Internet side is the minicall route**: outgoing only (MQTT over TLS with the certificate checked, ICE),
   audio encrypted end to end with DTLS-SRTP between minigate and the Echo.
3. **minicall's signaling is not signed today.** Whoever has the broker login can publish an offer that claims
   to come from a contact's topic (`"from"`), and the Echo answers it, or opens the camera for a babyphone
   request. This is an existing weakness of minicall, not new with minigate, but minigate adds one more device
   with the broker login. Proposed as part of this work (step 6): sign minicall's offers and answers with Ed25519
   like minitunnel (each device's key pinned in the contacts of the other), so that the broker login alone no
   longer starts calls or the babyphone. Changes minicall on all devices and needs a decision.
4. **Least privilege on the Pi**: its own system user, a systemd unit with the usual hardening
   (`NoNewPrivileges`, `ProtectSystem=strict`, `PrivateTmp`, only `AF_INET`/`AF_INET6`), config file mode 0600.
   SIP on 5060 needs no root (`AmbientCapabilities=CAP_NET_BIND_SERVICE`, or 5062).
5. **Limits**: one call at a time, a time limit per call (setting), every call logged (who, how long, why it
   ended) to the journal.

## Steps

1. Check the Echo's side first, with a small Go test client from this PC through the broker (a few KB): an
   audio-only offer with G.711 only; the Echo must answer with PCMA or PCMU; the audio must play there (a tone)
   and come back (its microphone). Also: what the Echo's screen shows in a call without video.
2. MQTT and WebRTC side: minigate as a minicall device (status, offers in both directions, bye, busy, timeouts).
3. SIP side: registrar and user agent with sipgo; tested with a softphone on the PC (Linphone, baresip) before
   the Snom.
4. Bridge: RTP both ways, payload types mapped, the Echo's name as a still picture on its screen (optional: a few
   pre-encoded H.264 frames, no encoder needed), early media (ring tone) to the Snom while the Echo rings.
5. Package: `make` gives `build/minigate-armv7` and `-arm64`; `install.sh` for Armbian (user, unit, config);
   minicall's contact line for the Echo and the Snom's settings (registrar = the Pi, a function key) documented.
6. Signing minicall's signaling (if decided), in minicall and minigate together.
7. Real test: Snom in another network than the Echo; calls both ways, hang-ups, busy, Echo offline, Pi
   reboot, network change.

## Questions before step 1

- Which Orange Pi exactly (Zero with H2+, or Zero 2 / Zero 3), and which OS is on it (Armbian)?
- Which Snom model (and firmware), for G.711 or Opus?
- Signing minicall's signaling (Security 3.) now, as step 6, or later?
