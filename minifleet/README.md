# Fleet

A GNUstep/Gershwin app that shows and steers the miniapps devices over MQTT (libmosquitto). English and German.

- Finds all devices on the broker by itself, nothing is configured per device
- Connected only while its window is open
- Linux and FreeBSD

## Devices

- A device is any topic with a retained `<topic>/status`; an empty retained status removes it
- Other topics belong to the device with the longest matching topic above them
- Name: `device_name` from `<topic>/config`, else `name` from the status, else the last topic level

| Kind | Recognized by status | Shown |
|---|---|---|
| Television ([minitv](../minitv/)) | `{"state": "online"\|"offline", ...}` | online, standby, channel, video call, offline reason; "No update" after 150 s without a report |
| Call ([minicall](../minicall/)) | `{"online": true\|false, "name": ...}` | ready for calls or offline |
| Generic | anything else | status text |

## What it can do

A tab appears only where the device has something for it.

| Tab | Shown for | Content |
|---|---|---|
| Now | television | channel, volume, screen on/off, message (shown, spoken or both), play address, call / hang up, video call join / leave, go to TV, reload playlist, power |
| Schedule | devices whose config has `schedule` | what the device does by itself every day (messages; radio for some minutes and turning off where the device can): list, add, edit, duplicate, remove, switch on/off, send now |
| Settings | devices with `<topic>/config` | view and change settings (the schedule has its own tab) |
| Playlist | devices with `<topic>/playlist` | view, edit, send to the device |
| Shell | television | run a command and see its output |
| Data | all | every value the device published; publish to any topic below it |
| Activity | all | sent commands, results, errors and other live messages (last 500) |

- Messages: one field. Present chooses on screen, spoken or both (`mode`); below it how long the message stays (`show_seconds`, 0 to 3600, 0 = until a key is pressed), how often it is spoken (`repeat`, 1 to 10) and the pause between (`pause`, 0 to 60 s). These controls are part of the Now tab, the schedule editor and the Saved Messages window; there is no separate options dialog. Every control always holds a value: it starts with the device's own settings (`message_mode`, `message_seconds`, `speech_repeat`, `speech_pause`; for an unknown device what minitv ships with: on screen, 0, 1, 5), and all four values are sent with the message. A value the chosen presentation does not use is grayed. A number outside its range is refused with a line that says so, before anything is sent. Send publishes `cmd/message`, Clear ends the message and its voice (an empty `cmd/message`). A message is spoken with the device's voice
- Saved messages: the Saved menu on the Now tab picks a kept message or saves the typed one with its presentation; Device > Saved Messages... (Shift-Command-M) adds, edits (double-click), removes, reorders (drag) and sends them, and sets how the selected one is presented. They are kept in the user defaults, for all devices. A message saved by an earlier version without some value is shown, and sent, as the selected device presents it, and stays as it is until its presentation is changed
- Schedule: each entry is a message with the same presentation controls, a start time, an interval in minutes and an end time. The end shown is the last time it may still run (the device's `to` is the first minute that no longer runs; Fleet converts, and leaves entries alone that are not edited, including keys it does not know; an entry that leaves a presentation value unsaid is shown as the device presents it, and keeps leaving it unsaid until its presentation is changed, which writes all four values). A window may pass midnight; an end one minute before the start is the whole day. Every change is sent as the whole list (`<topic>/set/schedule`), made from the list the device has at that moment; if the list changed while the editor was open, Save says so first. A refusal by the device (`<topic>/result`) is shown in the editor or the status line. Limits as on the device: 20 entries, text 1 to 500 characters, interval 1 to 1440 minutes. "Next" is computed with this computer's clock
- Schedule actions: for a device whose status lists `schedule_actions` the editor has an Action pop-up: Message, "Radio for a while" (a station of the device's `radio/stations` and the minutes after which the device turns off) and "Turn off" (what `cmd/off` does). Each action is offered only if the device lists it; a device that lists none keeps the message-only editor. Such entries carry `action` and no `text`. An entry with an action Fleet does not know is listed and can be switched, duplicated and removed, not edited
- Play, playlist sending, shell, spoken messages and video call work only if the device's status says it supports them
- Radio: while the channel is the radio (address `radio:`), Station lists the stations the device publishes on `<topic>/radio/stations` and plays the chosen one (`cmd/radio` with its id); devices that publish no stations show no such row
- TV Turn Off / Turn On (`cmd/off`, `cmd/on`): what the power button on the device's own screen does; shown for devices whose status has `off`
- One row per device: the call app at `<topic>/call` is part of its device (its state is in the header line); any other endpoint below a device, such as a phone at `<topic>/moto`, is a device of its own
- A device whose retained status says offline but which reports live is shown as online, with a note: its last will overtook its `online` (see minitunnel's client id per start)
  (`url`, `shell`, `speech`, `jitsi`)
- Power (standby, wake, deep standby, power off, restart): `cmd/<action>`, carried out by the TV itself where its apps
  support the action; no computer is involved

## Calls and babyphone from this computer

"From here:" in the Now tab and the Device menu call a device's call app ([minicall](../minicall/)) as another
minicall device would: **Call** is a video call with this computer's camera and microphone, **Babyphone** shows the
device's camera and plays its microphone while nothing of this computer is sent and nothing changes on the
device's screen. One call at a time, in a window of its own; devices cannot call this computer. In a call, the
picture this computer sends is shown mirrored in the window's top right corner, as in the minicall app; **Show My
Picture** in the call window switches that off, and Fleet remembers it.

- A device takes both only from contacts it knows. Device > Set Up Calls... shows the two lines for its
  `minicall.conf` (or `/sdcard/minicall-add.conf`): `contact=NAME=mqtt:TOPIC` and `babyphone-key=NAME KEY`. Name and
  topic come from the host name (defaults `FLCallName`, `FLCallTopic` change them); the key is made at the first use
  and kept in `~/Library/ApplicationSupport/Fleet/call/babyphone.key`, for the user only.
- Fleet runs minicall's own call engine (`../minicall/helper`, built with `helper/build.sh host`, or
  `minicall-helper-<version>-linux-amd64` from a release, given to the build as `CALL_ENGINE=<file>`) as a child process
  and signs babyphone requests with `minitunnel`; both are copied into the application when it is built. Sound goes
  through SDL2, the picture through FFmpeg's libraries (H.264, libx264 for the camera), the camera is
  `/dev/video0` (default `FLCallCamera`).
- The call engine is a static Linux program for x86-64. On other systems Fleet builds and runs without it and says
  so when a call is started.
- The engine's log of the last call is `~/Library/ApplicationSupport/Fleet/call/helper.log`.

## Requirements

GNUstep (make, base, gui), pkg-config, libmosquitto 2.0 or newer, SDL2 and FFmpeg's libraries (libavcodec with
libx264, libavdevice, libavformat, libavutil, libswscale), and Go for minitunnel.

- Debian and derivatives: `apt install libmosquitto-dev pkg-config libsdl2-dev libavcodec-dev libavdevice-dev libavformat-dev libavutil-dev libswscale-dev golang`
- FreeBSD: `pkg install mosquitto pkgconf sdl2 ffmpeg go`

## Build, test, install

```
gmake
gnustep-tests --sequential Tests/Model
sudo gmake install GNUSTEP_INSTALLATION_DOMAIN=SYSTEM
```

The tests also need `python3`, `openssl` and `../minicall/tests/minibroker.py`. They run against a fake fleet on this
computer, never against a real broker.

## Changing a device's MQTT login

Device > Change MQTT Login... gives the selected device a new server, port, user name and password. Fleet only starts
`minitunnel NAME set-login` (the minitunnel inside the app, see `../minitunnel/LOGIN-CONTRACT.md`) and shows what it
reports: this computer first logs in with the new login itself, then the device tests it on a second connection, and
only a login proven in both directions is taken into use. "Test Only" runs the checks and changes nothing.

- The menu item is available for devices that minitunnel on this computer knows (`minitunnel list`, matched by topic)
- The password goes to the command on its standard input, never as an argument
- Cancel stops only where nothing is lost; while the device takes the new login into use it is not available
- Fleet's own login (Preferences) is not changed; change it when every device uses the new one
- When the command cannot tell which login the device has (it did not answer after the commit), Fleet says so: keep
  both logins at the broker and press Test Only once the device is reachable; minitunnel then asks the device

`Tests/real-set-login.sh` runs Fleet's reader of that command against the real `../minitunnel/build/minitunnel`, with
minitunnel's own test broker and a device on the loopback interface and a temporary configuration directory.

## Broker settings

Fleet opens Preferences at the first start. Enter server, port, user name, password and, if needed, a certificate
authority file, then Save. "Import..." reads them from a minitv `mqtt.conf` or a minitunnel device `.json`; nothing is
stored before Save.

They are stored in `~/Library/ApplicationSupport/Fleet/mqtt.conf`, mode 0600:

```
host=broker.example.org
port=8883
user=USER
password=PASSWORD
tls=on
cafile=/path/to/ca.pem
```

- `port` defaults to 8883, `tls` to on; without `cafile` the system certificates are used
- With TLS the certificate and host name are always verified
- `tls=off` is accepted only for a broker on this computer or in a private network
- The password is stored as plain text

Instead of typing, `tools/import-minitunnel-credentials.py` writes this file (replacing an existing one) from
`~/.config/minitunnel/devices/*.json` without printing any value. It stops if those files name different brokers or
logins.

## Safety

Commands act on real devices, at once.

- **Deep Standby** and **Power Off** ask first. This app cannot undo them: the device has to be woken or switched on
  by other means, for example its remote control or HDMI-CEC
- **Restart** asks first; whatever is playing stops
- **Standby**, shell commands, settings changes and sending a playlist do **not** ask
- Every publish in the Data tab asks first and names the full topic. It can send any command, including the power
  ones. For a TV it is limited to topics below `set/` and `cmd/`, so that what the TV reports cannot be overwritten
- Commands are not retained. Only a Data tab publish with "Retain" checked is; a retained command runs again each
  time the device starts
- Commands are sent with QoS 0: one that cannot be sent is reported and not sent later
- Anyone with the broker login can do all of this

## Limits

- Devices without a status topic are not found
- Topics of a single level are not received: the app subscribes to `+/+/#`, because the hosted broker refuses `#`
- The power buttons are shown for every TV, also for actions its apps do not carry out yet
- Command replies cannot be matched to the command that caused them
- Errors and results published while the window is closed are lost

## License

BSD-2-Clause
