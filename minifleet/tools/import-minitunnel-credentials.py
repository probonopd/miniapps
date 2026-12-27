#!/usr/bin/env python3
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: BSD-2-Clause
#
# Fills Fleet's settings file from the devices that minitunnel has pinned on this computer
# (~/.config/minitunnel/devices/*.json, the "broker" object: host, port, user, password, tls, cafile).
# Values are copied, never printed: the files hold the broker login.

import glob
import json
import os
import sys

SOURCE = os.path.expanduser("~/.config/minitunnel/devices/*.json")
TARGET_DIR = os.path.expanduser("~/Library/ApplicationSupport/Fleet")
TARGET = os.path.join(TARGET_DIR, "mqtt.conf")
KEYS = ("host", "port", "user", "password", "tls", "cafile")


def main():
    paths = sorted(glob.glob(SOURCE))
    if not paths:
        sys.exit("no minitunnel device files found")
    logins = []
    for path in paths:
        with open(path, encoding="utf-8") as f:
            broker = json.load(f).get("broker")
        if not isinstance(broker, dict) or not broker.get("host"):
            sys.exit("%s: no broker in it" % os.path.basename(path))
        logins.append({k: broker.get(k) for k in KEYS})
    # One login only can go into the settings file: refuse to pick one silently.
    if any(login != logins[0] for login in logins):
        sys.exit("the device files name different brokers or logins; write %s by hand" % TARGET)
    login = logins[0]
    lines = ["# Fleet broker settings. Holds a password: keep the mode at 0600."]
    lines.append("host=%s" % login["host"])
    if not isinstance(login["port"], int):
        sys.exit("the device files name no port; write %s by hand" % TARGET)
    lines.append("port=%d" % login["port"])
    lines.append("user=%s" % (login["user"] or ""))
    lines.append("password=%s" % (login["password"] or ""))
    lines.append("tls=%s" % ("off" if login["tls"] is False else "on"))
    if login["cafile"]:
        lines.append("cafile=%s" % login["cafile"])
    for line in lines:
        if "\n" in line or "\r" in line:
            sys.exit("a value contains a line break; it cannot be stored")
    os.makedirs(TARGET_DIR, mode=0o700, exist_ok=True)
    # Created with its final mode, so the password is never readable by others, not even briefly.
    # A leftover of an earlier run could have any mode or be a link to elsewhere: never written into.
    if os.path.lexists(TARGET + ".new"):
        os.unlink(TARGET + ".new")
    fd = os.open(TARGET + ".new", os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    os.chmod(TARGET + ".new", 0o600)
    os.replace(TARGET + ".new", TARGET)
    print("wrote %s from %d device file(s) (values not shown)" % (TARGET, len(paths)))


if __name__ == "__main__":
    main()
