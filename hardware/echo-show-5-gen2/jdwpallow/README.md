# jdwpallow

Keeps the Echo reachable: without it, its log and adb wear down over days until only a power cycle helps.

## What was wrong

Found on 2026-11-29, after the Echo had answered neither adb (TCP 5555 accepted, adb "offline") nor minitunnel ("did
not answer") and was power cycled:

- The previous run's kernel log (`/data/system/dropbox/SYSTEM_LAST_KMSG@*`, also `/sys/fs/pstore/console-ramoops`)
  ends on 2026-11-21 at 13:02 after 408,512 s (4.7 days) of uptime, with no panic and no oops.
- From that day on the dropbox holds only `Log.main@*.lost` and `Log.events@*.lost` entries: logd was losing logs.
  `/data/minitunnel/tunnel.log` has nothing from the 21st until the power cycle.
- The kernel log of that run is full of one denial, at the audit rate limit, with `audit_lost=2815602` at its end:

  ```
  avc: denied { connectto } for pid=... comm="JDWP" path=006A6477702D636F6E74726F6C
      scontext=u:r:<app domain>:s0... tcontext=u:r:su:s0 tclass=unix_stream_socket
  ```

  The path is `\0jdwp-control`, adbd's socket for debuggable processes.

The cause: the rooted boot image (`../INSTALL-LOG.md`) sets `ro.debuggable=1` and runs adbd as root in the SELinux
domain `su`. With `ro.debuggable=1` zygote makes every app debuggable, so every app (and system_server) has a JDWP
thread that tries to connect to `@jdwp-control` once a second. The apps' domains are enforcing (only `su` and `adbd`
are permissive) and have no rule for `su`: every attempt is refused and logged, from boot on (252 in the first 150 s
after the power cycle, from 13 domains: Amazon's apps, platform, system, untrusted and privileged apps, radio,
bluetooth, system_server and others). Over days that wore down logd and, with it, adb; that the refusals alone stop
adb is a strong lead, not proven.

## The fix

Stock Android allows exactly this connection on debuggable builds (apps may connect to adbd's `jdwp-control`). Here
adbd is `su`, so the rule names `su`:

```
allow { appdomain system_server } su:unix_stream_socket connectto;
```

That is 24 rules on this policy (23 types with the attribute `appdomain`, and `system_server`). Each JDWP thread then
connects once and stays connected: nothing is refused, nothing is logged. What else the rule opens: only processes in
`su` can be reached, which are adbd and the shells started through adb (`echowake`'s `MicPipe` runs in `su` but has
no socket); minitunnel runs in `adbd` and is not affected; the firewall is not touched.

The boot image stays as it is:

- `jdwpallow.c` (built on the PC with libsepol) reads the binary policy the Echo runs (`/sys/fs/selinux/policy`) and
  adds the rule for every type of the given attributes and types: `jdwpallow IN OUT appdomain system_server`.
- On the Echo, `/system/etc/jdwpallow/base.policy` (the policy as booted) and `patched.policy` (with the rule),
  `/system/bin/jdwpallow.sh` and `/system/etc/init/jdwpallow.rc`. The service runs at `post-fs-data`, before zygote
  starts the apps, in `adbd`'s domain (permissive, may load a policy; init may not).
- `jdwpallow.sh` loads `patched.policy` only when the running policy is byte for byte `base.policy`. After a new boot
  image it loads nothing and logs why (`logcat -s jdwpallow`), so a stale policy is never loaded.
- The kernel takes a policy only in one single write: `cat` writes in pieces and is refused (`Invalid argument`), so
  the script uses `dd ... bs=1048576`. A policy the kernel refuses changes nothing: the booted one stays.

Checked on the PC with a semantic comparison (libsepol): the patched policy has the same 1423 types and 66 classes,
12,287 instead of 12,263 rules, and no existing rule changed. Writing the policy back without changes gives the
same rules; the bytes differ only in the order of symbol names (hash table order).

## Install, check, undo

```
scripts/install-jdwpallow.sh     # needs gcc and libsepol-dev (static libsepol.a) on the PC
```

It builds `jdwpallow`, pulls the running policy, patches it, installs the files, loads the patched policy and checks
that the policy changed and that the refusals stop. Installing again needs a reboot first (then the booted policy is
the base again).

Check after a boot: `dmesg | grep "SELinux: .* rules"` shows 12263 (init, at about 1.7 s) and then 12287 (`dd`, at
about 5 s); `dmesg | grep -c 'avc: denied { connectto } .*tcontext=u:r:su:s0'` stays 0.

Undo: `mount -o rw,remount /system; rm /system/etc/init/jdwpallow.rc`, then reboot.

## Tested (2026-11-29)

- Loaded by hand: the refusals stood at 2,320 and stayed there for the following minute, and `audit_lost` stopped
  growing (before: about 1.7 refusals per second plus the rate-limited losses).
- After a reboot: the patched policy was loaded at 5.2 s, before zygote; after 204 s, 0 JDWP refusals and 57 JDWP
  connections to adbd (`grep -c jdwp /proc/net/unix`).
- Other refusals remain (94 in the first 204 s, `audit_lost` about 1,100): they are not the JDWP loop and were not
  looked into.
- adb over the LAN and minitunnel work as before. adbd serves one network client at a time: while a PC holds a LAN
  adb connection, a minitunnel session fails with `adb connect 127.0.0.1:<port>: failed to connect`; `adb
  disconnect` first.
