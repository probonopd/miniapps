#!/usr/bin/env python3
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: BSD-2-Clause
#
# A fake `minitunnel` for Fleet's tests: it speaks minitunnel/LOGIN-CONTRACT.md (`list` and
# `NAME set-login [--test-only]`) and does nothing else. It connects to nothing and changes nothing.
#
# The user name of the login it is handed picks what it plays, words joined by "-":
#   ok                 every step succeeds (the default for any other name)
#   fail STEP          that step fails, the device keeps the old login (exit 1)
#   partly             the device has the new login, the "record" step fails (exit 3)
#   usage              refuses the input (exit 2, a line on standard error)
#   garbage            a line that is not in the contract
#   noresult           ends after "trial" without a result line
#   mismatch           result "ok" with exit status 1
#   silent             the commit is sent, the device answers no more: result "unknown" (exit 4)
#   slow               half a second per step, so that a test can act in the middle
#   graceful           on SIGTERM: fails the running step, says "unchanged", exits 1
# FAKE_MINITUNNEL_RECORD names a file that gets the arguments and the input, for the test to check.

import json
import os
import signal
import sys
import time

STEPS = ["local", "connect", "store", "probe", "trial", "confirm", "live", "commit", "record", "callapp"]
DEVICES = [("living", "tv/living"), ("echo", "tv/echo"), ("beamer", "projector/attic")]


def say(*fields):
    sys.stdout.write("\t".join(fields) + "\n")
    sys.stdout.flush()


def main():
    args = sys.argv[1:]
    if args == ["list"]:
        for name, topic in DEVICES:
            print("%-16s %s  SHA256:fake-%s" % (name, topic, name))
        print("broken: devices/broken.json: unexpected end of JSON input")
        return 0
    if len(args) not in (2, 3) or args[1] != "set-login" or args[2:] not in ([], ["--test-only"]):
        sys.stderr.write("minitunnel: usage: minitunnel NAME set-login [--test-only]\n")
        return 2
    test_only = len(args) == 3
    text = sys.stdin.read()
    record = os.environ.get("FAKE_MINITUNNEL_RECORD")
    if record:
        with open(record, "w", encoding="utf-8") as f:
            json.dump({"args": args, "input": text}, f)
    try:
        login = json.loads(text)
    except ValueError:
        login = None
    if not isinstance(login, dict) or not isinstance(login.get("port"), int) or not isinstance(login.get("tls"), bool) \
            or not all(isinstance(login.get(k), str) for k in ("server", "user", "password", "passphrase")):
        sys.stderr.write("minitunnel: set-login: the input is not a login\n")
        return 2
    if args[0] not in [name for name, _ in DEVICES]:
        sys.stderr.write("minitunnel: no device %s\n" % args[0])
        return 1
    words = login["user"].split("-")
    if "usage" in words:
        sys.stderr.write("minitunnel: set-login: port out of range\n")
        return 2
    failing = words[words.index("fail") + 1] if "fail" in words[:-1] else None
    delay = 0.5 if "slow" in words else 0
    running = [None]

    def stopped(signum, frame):
        say("step", running[0], "fail", "stopped")
        say("result", "unchanged", "Stopped; the device uses the old login.")
        os._exit(1)

    if "graceful" in words:
        signal.signal(signal.SIGTERM, stopped)
    for step in STEPS:
        if test_only and step in ("commit", "record", "callapp"):
            say("step", step, "skip", "test only")
            continue
        running[0] = step
        say("step", step, "run", "")
        time.sleep(delay)
        if step == failing:
            say("step", step, "fail", "refused by the fake")
            say("result", "unchanged", "The %s step failed; the device uses the old login." % step)
            return 1
        if step == "commit" and "silent" in words:
            say("result", "unknown", "The device answered on neither login.")
            return 4
        if step == "record" and "partly" in words:
            say("step", step, "fail", "cannot write the device file")
            say("result", "changed-partly", "The device uses the new login; this computer's device file is not updated.")
            return 3
        if step == "callapp":
            say("step", step, "skip", "no call app on this device")
        else:
            say("step", step, "ok", "%s:%d" % (login["server"], login["port"]) if step == "local" else "")
        if step == "local" and "garbage" in words:
            say("progress", "50%")
        if step == "trial" and "noresult" in words:
            return 1
    if "mismatch" in words:
        say("result", "ok", "Done.")
        return 1
    say("result", "ok", "All checks passed; nothing was changed." if test_only else "The device uses the new login.")
    return 0


sys.exit(main())
