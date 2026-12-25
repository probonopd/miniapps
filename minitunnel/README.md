# minitunnel

adb to a device anywhere (a root shell, app installs, file copies), without a server of our own: the device and the
PC find each other through the MQTT broker the device's minitv already uses, and then talk directly through both
routers, encrypted. How it works and why it is safe: [DESIGN.md](DESIGN.md).

```
minitunnel keygen [--no-passphrase]            once per PC
minitunnel provision NAME --serial SERIAL      once per device, over USB or the home LAN
minitunnel NAME shell [command...]
minitunnel NAME install APK...
minitunnel NAME push LOCAL REMOTE / pull REMOTE LOCAL
minitunnel NAME adb ARGS...
minitunnel NAME forward                        keep one tunnel open for several adb commands
minitunnel NAME self-update BINARY             replace minitunnel on the device, through the tunnel
```

## Install on the PC

Take `minitunnel-VERSION-OS-ARCH` from the [releases](https://github.com/probonopd/miniapps/releases) (`uname -sm`
tells which one; `x86_64` is `amd64`, `aarch64` is `arm64`, `armv7l` is `arm`), make it executable and put it in the
`PATH` as `minitunnel`. It needs `adb`.

## Build

```
make            # build/minitunnel (PC), build/minitunnel-armv7 and -arm64 (devices); static, no cgo
make pc         # dist/minitunnel-OS-ARCH for Linux, FreeBSD and OpenBSD, as in the releases
make test       # unit tests and an end-to-end test through minicall's local test broker
```

Go 1.24 as installed; `GOTOOLCHAIN=local` keeps Go from downloading another version. Dependencies (pion WebRTC,
the Eclipse MQTT client, golang.org/x/crypto and x/term) are pinned in `go.sum`.

## A device

Echo Show: `hardware/echo-show-5-gen2/scripts/install-minitunnel.sh` puts the binary to `/system/bin`, the init
service (its own uid 2970, not root; init creates `/data/minitunnel`) and that uid into the firewall's allow list.
Reboot once (init reads new services only at boot), then `minitunnel provision NAME --serial ADDRESS:5555` from the
PC in the same LAN. The device's log: `logcat -s minitunnel` and `/data/minitunnel/tunnel.log` (at most 512 KB, then
it becomes `tunnel.log.1`, one old file kept: the devices run for years unattended).

A rooted device whose system partition stays untouched (Magisk, adb as the shell user with `su`, e.g. the HY310
projectors): `magisk/install.sh SERIAL` installs a Magisk module instead, whose loop runs minitunnel with the same
uid 2970 (`serve --uid 2970 --gids 2970,3003`) and restarts it when it ends; reboot once, then `minitunnel provision`
as above (it uses `su` when adb is not root). `self-update` does not work there yet: install a new version with
`magisk/install.sh` over the home LAN, or push it through a tunnel and reboot.

A device without root (Android 11 or newer, e.g. a Google TV): the app in `android/` runs minitunnel as an ordinary
app and leads the tunnels to Wireless debugging instead of port 5555. It turns Wireless debugging on at every boot and
WLAN connection, because Android turns it off each time, and follows its port, a new one each time. Pair the PC with
the device first (Developer options, Wireless debugging), and allow debugging on that WLAN permanently. Then:

```
sh android/build.sh
adb install -r android/minitunnel.apk
adb shell pm grant org.minitunnel android.permission.WRITE_SECURE_SETTINGS
adb shell am start-foreground-service -n org.minitunnel/.TunnelService     # once, or reboot
minitunnel provision NAME --serial ADDRESS:PORT --app --broker-from OTHER --topic TOPIC
```

`--broker-from` takes the broker login of a device already pinned on this PC; `TOPIC` must be the new device's own.
minitv reaches its MQTT through this app too. Installed after it, minitv gets in once minitunnel starts again (a
reboot does it). On Android 14, minitv shows once that it was made for an older Android version: close that with OK;
after Back it comes again.

What differs: the shell is adb's `shell` user, not root; the PC's adb key must be paired with the device, a second
factor besides the owner key; with Ethernet plugged in, WLAN must
stay switched on with a saved network in reach (Android runs Wireless debugging only while on a WLAN; the app asks
Android to join one, and the tunnels still use Ethernet); switched off by hand, Wireless debugging comes back when a
tunnel needs it; `self-update` does not work, install the new APK instead. The off switch is
`adb shell am force-stop org.minitunnel` (until the app is started again; it does not start at boot then) or
uninstalling it. Its log: `logcat -s minitunnel`.

Off switch on the device: `touch /data/minitunnel/disabled`. Revoking a PC: remove its line from
`/data/minitunnel/authorized_keys` (a running tunnel of that key closes within a minute).

## Keys, backup, a new PC, a new device

Two kinds of keys (details: [DESIGN.md](DESIGN.md), 1.):

| Key | Where | What it does |
|---|---|---|
| owner key | the PC: `~/.config/minitunnel/owner.key` | the devices let in whoever holds it (it is in their `authorized_keys`) |
| device key | the device: `/data/minitunnel/device.key` | proves to the PC that it talks to that device (its public half is pinned in the PC's devices file) |

### What to back up on the PC

Both files in `~/.config/minitunnel/`, and nothing else is needed to reach the devices from another PC:

| File | Contains | Protect it as |
|---|---|---|
| `owner.key` | your owner key (without a passphrase, if `keygen --no-passphrase` made it) | root access to every device that lets it in |
| `devices/NAME.json`, one per device | where the device is (broker, topic, broker login) and its pinned public key | the broker password |

Keep the backup encrypted (a password manager, an encrypted stick). Besides: the `minitunnel` program (or this
source folder, to build it) and `adb`.

### Using another PC

1. Copy both into `~/.config/minitunnel/` on the new PC, same layout, then make them readable only by you
   (minitunnel refuses a key that others can read):
   ```
   chmod 700 ~/.config/minitunnel ~/.config/minitunnel/devices
   chmod 600 ~/.config/minitunnel/owner.key ~/.config/minitunnel/devices/*.json
   ```
2. `minitunnel list` shows the devices; `minitunnel NAME shell` works from anywhere.

Or give the new PC its own owner key (`minitunnel keygen`) and provision each device once from it in the device's
LAN: then each PC has its own key, and one can be revoked without the other.

### Replacing a device (new hardware)

A device key cannot and need not be recovered: it belongs to that hardware and never leaves it. The new device
gets a new one:

1. Set the new device up as usual (on the Echo: root, firewall, minitv with its MQTT settings), install
   minitunnel over USB or its LAN (`hardware/echo-show-5-gen2/scripts/install-minitunnel.sh`), reboot once.
2. From a PC in the device's LAN (or over USB), under the same name:
   ```
   minitunnel provision NAME --serial ADDRESS:5555
   ```
   This puts your owner key on the new device, pins its new key and overwrites `devices/NAME.json`.
3. Back up `devices/NAME.json` again, and copy it to the other PCs that use the device.

This needs the device's LAN or USB once, on purpose: keys are never set up through the Internet. Copying the old
device key to the new hardware would work technically, but is not advised: that copy would let anyone pose as the
device.

### A lost or stolen PC (or owner key)

On every device it reached, remove its line from `/data/minitunnel/authorized_keys` (the lines name the PC; the
fingerprint is in the device log for every tunnel it opened). A running tunnel of that key closes within a minute;
from then on the key opens nothing. From another PC: `minitunnel NAME shell`, then edit the file as root. Then
change the broker password too: the devices file of the lost PC contains it.

### Checking a fingerprint

`minitunnel list` shows each device's pinned key (`SHA256:...`); the device logs its own at every start
(`logcat -s minitunnel`, `/data/minitunnel/tunnel.log`). Each tunnel in the device log names the owner key that
opened it.

## Updating minitunnel

On the device, through a tunnel, from anywhere:

```
make
minitunnel wohnzimmer self-update build/minitunnel-armv7
```

What happens: the PC pushes the binary and its SHA-256 through the tunnel and starts the device's update service
(`minitunnel_upd`, root, run by init) and the tunnel ends. That service checks the checksum (computed by the
installed minitunnel, not by the new one), checks that the new binary runs, keeps the old one as
`/system/bin/minitunnel.prev`, installs the new one under a new name and renames it into place, and restarts
minitunnel. The new minitunnel counts as up only when it is connected to the broker and has written its own
checksum to `/data/minitunnel/healthy`; if that does not happen within 90 s, the update service puts the old binary
back and restarts it. The PC then opens a new tunnel and says "updated: NAME runs <checksum>" or "not updated".
Its log on the device: `logcat -s minitunnel-update`. About 30 s and two tunnels; with a rollback about 2 minutes.

On the PC: just replace the binary (`make`).

Without the update service, do not try it by hand through a tunnel: tested, `cp` over the running binary fails
("Text file busy"), and `stop minitunnel; start minitunnel` in the tunnel's shell ends the tunnel, and that shell
with it, before `start` runs: minitunnel then stays stopped, and only the home LAN, USB or a reboot of the device
brings it back. Over the home LAN or USB, `hardware/echo-show-5-gen2/scripts/install-minitunnel.sh` installs a new
version too (it also updates the init file and the update script, which `self-update` does not).

## Tested (2026-11-16, Echo Show 5 gen2, EMQX Cloud)

- Unit tests: every refusal of DESIGN.md (stranger key, forged sender, swapped offer, replay, stale or future time,
  other device, signature from elsewhere, session ids that could steer topics), owner key files.
- 8 MB each way through the encrypted channel; the end-to-end test through a local broker: owner gets in, stranger
  gets no answer, a device with an unpinned key is not believed, off switch, busy, key removal closes a tunnel,
  idle limit.
- The device is never left busy: lease tests (a stuck tunnel is taken over after three minutes and closed), a PC
  killed with SIGKILL mid-tunnel (device free again after 9 s), the service killed with SIGKILL on the Echo (init
  restarts it, it reconnects to the broker).
- On the Echo through the real broker: root shell, 5 MB push and pull byte-identical, `adb install` of minicall
  (7 MB, 9 s), logcat; a second tunnel refused as busy; a stranger's key not answered; every tunnel in the device
  log with key, duration and bytes.

- Updating itself through the tunnel: to a new build (30 s, the device confirms the new checksum), to a broken
  build (the device rolls back by itself after 90 s, the tunnel works again with the old one), back to the regular
  build. The naive way (by hand through the tunnel) left minitunnel stopped, as described above.

Not yet tested: a PC in another network than the device (here both were in the same LAN, so the direct path was
trivial), relay through the broker (`--relay`, not built yet), the projector.

## Used by minicall (babyphone)

minicall carries this program in its APK (`libminitunnel.so`) and runs it to sign and check babyphone requests,
with the same keys format and signing as the tunnels but under their own purpose (`minicall babyphone v1`), so a
signature for one never counts for the other:

```
minitunnel call-key --key FILE                    the device's own key (made at the first call), prints its public half
minitunnel call-sign --key FILE --to TOPIC        stdin: the offer; stdout: the signed request
minitunnel call-verify --to TOPIC --trusted KEY   stdin: a signed request; stdout: the offer and its nonce, or exit 1
```

How to set it up as a user: minicall's README, Babyphone.

## Things to know

- **The Echo's adbd serves one network client at a time.** While a PC is connected to it over the LAN
  (`adb connect ADDRESS:5555`), a tunnel opens but adb through it stays "offline". `adb disconnect ADDRESS:5555`
  first. Away from home this does not come up.
- Android 7's init drops services whose name has more than 16 characters, without a message: hence
  `minitunnel_upd`.
- On Android the binary sets its own DNS (from `net.dns1`...) and CA certificates (`/system/etc/security/cacerts`):
  a static Linux build would not find either.
- Broker traffic is small: one signed request and one answer of about 2 to 3 KB per tunnel; the data never goes
  through the broker.
