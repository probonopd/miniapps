# TV power control

How to put this TV into standby, wake it, power it off, reboot it, and read its
power state. These are standard Android power controls; this file records which
ones work on this device (PEAQ AI PONT, MediaTek Google TV, Android 14) and how
to reach them over minitunnel.

## Reach and privilege

The set is a `user` build, bootloader locked, not rooted (`adb root` is
refused). Two command channels exist through minitunnel, and they differ in
what they may do:

- adb shell channel (`minitunnel <name> shell ...`, or `minitunnel <name> adb
  ...`): runs as uid 2000 (`shell`, SELinux `shell:s0`). The `com.android.shell`
  package holds `REBOOT`, `DEVICE_POWER`, `INJECT_EVENTS` and `WAKE_LOCK`, all
  granted. This is the channel for power control.
- exec channel (`minitunnel <name> run ...`): runs as the minitunnel app uid
  (`u0_a145`, `untrusted_app`). It has none of those permissions and cannot
  reach the input or power services, so it cannot control power.

An ordinary app has the same ceiling as the exec channel: minitv runs its
Home Assistant `cmd/shell` as its own app uid, so a power control wired inside
minitv cannot inject keys or call PowerManager directly. Routing power control
through the shell-uid path (the adb shell channel, or a PC `adb`) is the only
way on this device.

Nothing below needs root. Restarting only the Android runtime does, and is not
possible here (see the last section).

| Action | Command (adb shell channel) | Root | Here |
|---|---|---|---|
| Read power state | `dumpsys power` / `dumpsys display` | no | yes |
| Standby (soft-off) | `input keyevent 223` (or `26`, or `svc power forcesuspend`) | no | yes |
| Wake from standby | `input keyevent 224` (or `26`) | no | yes |
| Power off | `svc power shutdown` | no | yes |
| Reboot device | `adb reboot` / `svc power reboot` | no | yes |
| Restart Android runtime only | `stop; start` | yes | no |

Verified on the device: the permission grants, the presence of every command,
and the state read. The standby, off and reboot commands were not triggered
live (to avoid interrupting what was playing); the granted permissions mean the
shell channel is allowed to run them.

## Read the current power state

```
minitunnel <name> shell 'dumpsys power | grep mWakefulness='
```

`mWakefulness=Awake` (on), `Dozing` (ambient/doze), or `Asleep` (standby). The
screen state is:

```
minitunnel <name> shell 'dumpsys display | grep -iE "mScreenState|mState="'
```

## Standby (soft-off): enter and exit

Soft-off is Android "sleep": the panel and backlight go off, the system stays
powered and resumes in about a second. It is what the remote power button does.

Enter standby:

```
minitunnel <name> shell 'input keyevent 223'
```

`223` is `KEYCODE_SLEEP`. `input keyevent 26` (`KEYCODE_POWER`) toggles
sleep/wake like the remote button; `input keyevent 177` is `KEYCODE_TV_POWER`.
`svc power forcesuspend` forces suspend ignoring wakelocks (deeper; use only if
a wakelock holds the set awake).

Exit standby (wake):

```
minitunnel <name> shell 'input keyevent 224'
```

`224` is `KEYCODE_WAKEUP`. Confirm with `mWakefulness=` as above.

## Power off (full shutdown)

```
minitunnel <name> shell 'svc power shutdown'
```

`reboot -p` does the same. After this the set is off, and only the remote power
button (or HDMI-CEC) can turn it back on: adb/minitunnel cannot wake a
powered-off set.

## Reboot the device

```
minitunnel <name> adb reboot
```

or, equivalently, over the shell:

```
minitunnel <name> shell 'svc power reboot'
```

`svc power reboot <reason>` passes a reboot reason. A full reboot restarts
Android and the device; adb/minitunnel returns about a minute later.

## Restart only the Android runtime (not available here)

`stop; start` restarts the Android framework (zygote and system_server) without
a kernel reboot, which is faster than a full reboot. It writes the `ctl.*` init
properties, so it needs root, which this locked `user` device does not allow.
There is no non-root API for a framework-only restart; use a full reboot.
