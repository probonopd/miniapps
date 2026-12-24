# minikeys

Shows what each key of a remote control, keyboard or game controller sends to an app: its name and number in Android,
its scan code, and the device it comes from. Useful before giving a key a function in an app, and to find out whether
a key reaches apps at all.

- The last 12 keys are on the screen, the newest at the top.
- Every key is also in the log: `adb logcat -s minikeys`.
- Hold Back for 2 seconds to leave. A short press is shown like any other key.
- It needs no permissions and stores nothing.

## Reading the result

| What you see | What it means |
|---|---|
| A name such as `KEYCODE_PROG_RED` | An app can use this key |
| `KEYCODE_UNKNOWN` | Android has no name for the key; an app can only tell it by its scan code |
| "from the system" | Android or the vendor's software produced the key itself, with scan code 0 |
| Nothing | The key does not reach apps: Android or the vendor's software handles it (often Home, Power and the app buttons), or it is not received at all |

Whether a key without a result is received at all shows `adb shell getevent -l`. The names there are the Linux kernel's
and can differ from what the app gets: on one TV the 1 of the remote is `KEY_BRIGHTNESS_MIN` there and `KEYCODE_1` in
the app.

## Building

`sh build.sh` makes `minikeys.apk`; see the [main README](../README.md) for what it needs. There is no native code, so
one APK runs on every processor, from Android 5 on.
