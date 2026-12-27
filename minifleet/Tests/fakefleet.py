#!/usr/bin/env python3
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: BSD-2-Clause
#
# A fake fleet for Fleet's tests: the test broker of minicall (minicall/tests/minibroker.py) on the loopback
# interface, with a handful of invented devices that publish what the real ones publish and answer commands
# as they do. Nothing here touches a real broker or a real device.
#
#   fakefleet.py PORT [LOGFILE]
#
# Every message a client publishes is appended to LOGFILE as one JSON line {"topic", "payload", "retain"}, so
# a test can check what the app sent. SIGUSR1 makes a new device appear (tv/garage); SIGUSR2 takes tv/living
# offline the way a lost connection does.

import asyncio
import json
import os
import re
import signal
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
BROKER = os.path.join(HERE, "..", "..", "minicall", "tests", "minibroker.py")

# The broker script starts itself on a fixed port on all interfaces when run; its last line is left out so
# that it can be served here on the loopback interface and a port of the test's choice.
source = open(BROKER, encoding="utf-8").read()
marker = "asyncio.run(main())"
if source.count(marker) != 1:
    sys.exit("minibroker.py changed: its start line was not found")
broker = {"__name__": "minibroker"}
exec(compile(source.replace(marker, ""), BROKER, "exec"), broker)
publish_to_clients = broker["deliver"]

LOG = None
PLAYLIST = "#EXTM3U\n#EXTINF:-1,One\nhttp://streams.invalid/one.m3u8\n#EXTINF:-1,Two\nhttp://streams.invalid/two.m3u8\n" \
    "#EXTINF:-1,Three\nhttp://streams.invalid/three.m3u8\n"


def iso(t=None):
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(t if t is not None else time.time()))


def check_schedule(entries):
    """As minitv Settings.checkSchedule: None when the device would take it, else what is wrong."""
    if not isinstance(entries, list):
        return "schedule: not a JSON array"
    if len(entries) > 20:
        return "schedule: 20 entries at most"
    for i, o in enumerate(entries):
        where = "schedule[%d]: " % i
        if not isinstance(o, dict):
            return where + "not an object"
        text = o.get("text", "")
        if not isinstance(text, str) or not text.strip() or len(text) > 500:
            return where + "text 1 to 500 characters"
        for key in ("from", "to"):
            if not re.fullmatch(r"([01]?\d|2[0-3]):[0-5]\d", str(o.get(key, ""))):
                return where + key + " as HH:mm"
        every = o.get("every", 0)
        if not isinstance(every, int) or isinstance(every, bool) or every < 1 or every > 1440:
            return where + "every 1 to 1440 minutes"
        if "enabled" in o and not isinstance(o["enabled"], bool):
            return where + "enabled true or false"
        # A text the fake device refuses, so that a refusal can be seen in the app.
        if "REFUSE" in text:
            return where + "refused for the test"
    return None


class Television:
    def __init__(self, topic, name, online=True, shell=True, url=True, radio=False, schedule=()):
        self.topic, self.online = topic, online
        self.flags = {"url": url, "shell": shell, "jitsi": True, "speech": True}
        self.state = {"channel": "One", "picture": True, "screen": "ok", "message": False, "message_mode": "text",
                      "stream_error": "", "call": False, "room": "", "speaking": False, "power": "on", "tv": True,
                      "display": "on", "volume": 35, "uptime_s": 4000, "last_key_s_ago": 120}
        self.config = {"device_name": name, "footer": True, "footer_seconds": 8, "header": True,
                       "header_mode": "picture", "header_seconds": 5, "clock": False, "guide": True,
                       "schedule": list(schedule), "speech": True, "speech_voice": "de-DE-KatjaNeural", "speech_volume": 80,
                       "jitsi_room": "", "message_mode": "text", "message_seconds": 0, "speech_repeat": 1,
                       "speech_pause": 5, "ivona": False, "ivona_voices": []}
        self.channels = ["One", "Two", "Three"]
        # A newer minitv: it tells its radio stations and takes cmd/radio with one of them, cmd/off and cmd/on.
        self.stations = []
        if radio:
            self.channels.append("Radio")
            self.flags["off"] = True
            self.stations = [{"id": "s1001", "name": "One FM"}, {"id": "s1002", "name": "Radio Two"},
                             {"id": "s1003", "name": "Jazz Three"}]
            self.state.update({"station": "", "station_id": ""})
        self.radio = radio
        self.playlist = PLAYLIST

    async def pub(self, suffix, value, retain=True):
        payload = value if isinstance(value, str) else json.dumps(value)
        await publish_to_clients(self.topic + "/" + suffix, payload.encode(), retain)

    async def report(self):
        self.state["uptime_s"] += REPORT_EVERY_S
        await self.pub("state", self.state)
        await self.pub("telemetry", {"time": iso(), "boot": iso(time.time() - self.state["uptime_s"]),
                                     "uptime_s": self.state["uptime_s"], "online_since": iso(time.time() - 3000),
                                     "channel": self.state["channel"], "url": "http://streams.invalid/one.m3u8",
                                     "watching_since": iso(time.time() - 600), "watching_s": 600,
                                     "previous_shutdown": {"time": iso(time.time() - 9000), "approximate": False,
                                                           "reason": "power off"},
                                     "last_error": None, "last_stream_error": None,
                                     "speech_cache": {"files": 3, "bytes": 120000}, "last_key": iso(time.time() - 120)})

    async def announce(self):
        if self.online:
            status = dict({"state": "online", "since": int(time.time()) - 3000, "previous_stop": "power off"}, **self.flags)
        else:
            status = {"state": "offline", "reason": "power off", "time": iso(time.time() - 7200)}
        await self.pub("status", status)
        await self.pub("config", self.config)
        await self.pub("channels", [{"number": i, "name": n, "zapp_id": None,
                                     "url": "radio:" if n == "Radio" else "http://streams.invalid/%d.m3u8" % i}
                                    for i, n in enumerate(self.channels)])
        if self.radio:
            await self.pub("radio/stations", self.stations)
        await self.pub("playlist", self.playlist)
        await self.report()

    @staticmethod
    def check(o):
        if "mode" in o and o["mode"] not in ("text", "speech", "both"):
            return "mode text, speech or both"
        for key, low, high in (("show_seconds", 0, 3600), ("repeat", 1, 10), ("pause", 0, 60)):
            if key in o and (type(o[key]) is not int or not low <= o[key] <= high):
                return "%s %d to %d" % (key, low, high)
        return None

    async def result(self, command, ok, message):
        await self.pub("result", {"command": command, "ok": ok, "message": message}, False)

    async def command(self, command, payload):
        if not self.online:
            return
        if command == "set/volume":
            self.state["volume"] = max(0, min(100, int(payload)))
            await self.report()
        elif command == "set/channel":
            name = self.channels[int(payload)] if payload.isdigit() else payload
            if name in self.channels:
                self.state["channel"] = name
                await self.report()
        elif command == "cmd/play":
            if not self.flags["url"]:
                await self.result(command, False, "disabled")
            elif "://" not in payload:
                await self.result(command, False, "not an address")
            else:
                self.state["channel"] = ""
                await self.report()
        elif command == "cmd/shell":
            if self.flags["shell"]:
                await self.pub("result", {"command": payload, "exit": 0, "output": "fake output of: " + payload + "\n"}, False)
            else:
                await self.result(command, False, "disabled")
        elif command == "cmd/radio":
            # As minitv: empty goes to the radio, else one of radio/stations by id or name.
            station = next((x for x in self.stations if payload in (x["id"], x["name"])), None)
            if payload and station is None:
                await self.result(command, False, "not one of radio/stations")
            else:
                self.state["channel"] = "Radio"
                if station:
                    self.state["station"], self.state["station_id"] = station["name"], station["id"]
                    await self.result(command, True, station["name"])
                await self.report()
        elif command in ("cmd/off", "cmd/on"):
            self.state["power"] = "standby" if command == "cmd/off" else "on"
            await self.result(command, True, command[4:])
            await self.report()
        elif command == "cmd/message":
            # As MessageSpec.check(): a text, or an object whose optional keys are in the device's ranges.
            problem, text = None, payload
            if payload.startswith("{"):
                try:
                    o = json.loads(payload)
                    text = str(o.get("text", "")).strip()
                    problem = self.check(o)
                except ValueError:
                    pass
            if problem:
                await self.result(command, False, problem)
            else:
                self.state["message"] = text != ""
                await self.report()
        elif command == "cmd/say":
            problem = None
            if payload.startswith("{"):
                try:
                    problem = self.check(json.loads(payload))
                except ValueError:
                    problem = "not a JSON object"
            await self.result(command, problem is None, problem or "speaking")
        elif command == "cmd/say-stop":
            await self.result(command, True, "stopped")
        elif command == "cmd/screen":
            if payload in ("on", "off"):
                self.state["display"] = payload
                await self.result(command, True, "screen " + payload)
                await self.report()
            else:
                await self.result(command, False, "payload must be off or on")
        elif command == "cmd/jitsi":
            hangup = payload in ("", "hangup")
            self.state["call"], self.state["room"] = not hangup, "" if hangup else payload
            await self.result(command, True, "hangup" if hangup else "https://meet.invalid/" + payload)
            await self.report()
        elif command == "cmd/call":
            await self.result(command, True, payload or "hangup")
        elif command == "set/playlist":
            self.playlist = payload
            await self.pub("playlist", payload)
            await self.result(command, True, "%d visible channels" % payload.count("#EXTINF"))
        elif command.startswith("set/") and command[4:] in self.config:
            key, old = command[4:], self.config[command[4:]]
            if isinstance(old, bool):
                if payload not in ("on", "off"):
                    await self.result(command, False, key + ": on or off")
                    return
                self.config[key] = payload == "on"
            elif isinstance(old, int):
                if not payload.lstrip("-").isdigit():
                    await self.result(command, False, key + ": a number")
                    return
                self.config[key] = int(payload)
            elif isinstance(old, list):
                try:
                    value = json.loads(payload)
                except ValueError:
                    value = None
                problem = check_schedule(value) if key == "schedule" else None
                if problem:
                    await self.result(command, False, problem)
                    return
                self.config[key] = value
            else:
                self.config[key] = payload
            await self.result(command, True, "ok")
            await self.pub("config", self.config)


# As a device has them: the end is the first minute that no longer runs, one entry is off, one has no id and
# a key the app does not know.
SCHEDULE = [
    {"id": "trinken", "text": "Bitte trinken", "from": "11:00", "to": "19:01", "every": 60, "mode": "speech"},
    {"id": "bettzeit", "text": "Bettzeit", "from": "21:00", "to": "05:00", "every": 30, "enabled": False,
     "mode": "both", "show_seconds": 0, "repeat": 2, "pause": 5},
    {"text": "Guten Morgen", "from": "08:00", "to": "08:01", "every": 60, "color": "red"},
]

TVS = {}
# Short, so that a test sees live reports soon after it connected.
REPORT_EVERY_S = 10


async def seed():
    for tv in (Television("tv/living", "Living Room", radio=True, schedule=SCHEDULE), Television("tv/kitchen", "Kitchen", online=False),
               Television("minitv-0a1b2c3d", "", shell=False, url=False)):
        TVS[tv.topic] = tv
        await tv.announce()
    r = publish_to_clients
    # A device whose last will overtook its "online" (the will of the connection before a restart came late): it
    # keeps reporting, and its retained status says offline.
    echo = Television("tv/echo", "Echo Show")
    TVS[echo.topic] = echo
    await echo.announce()
    await r("tv/echo/status", json.dumps(
        {"state": "offline", "reason": "connection lost (crash, power loss or network)"}).encode(), True)
    await r("tv/echo/call/status", json.dumps({"online": True, "name": "Echo Show"}).encode(), True)
    await r("tv/echo/moto/status", json.dumps({"online": True, "name": "Moto"}).encode(), True)
    await r("tv/living/call/status", json.dumps({"online": True, "name": "Living Room"}).encode(), True)
    await r("tv/living/scale", json.dumps({"weighins": [{"time": 1766000000, "weight": 12.5, "battery": "ok"},
                                                        {"time": 1766086400, "weight": 12.6, "battery": "ok"}],
                                           "battery": "ok"}).encode(), True)
    await r("tv/living/blescan/mode", b"scale", True)
    await r("reader/paper/status", b"awake, next wake 12:00", True)
    await r("reader/paper/telemetry", json.dumps({"time": iso(), "battery_pct": 81, "battery_status": "Discharging",
                                                  "wlan_rssi_dbm": -61, "uptime_s": 86000, "fw": "4.1"}).encode(), True)
    await r("reader/paper/config/interval", b"600", True)
    await r("reader/paper/display/text", b"Hello from the fake fleet", True)
    await r("homeassistant/sensor/tv_living/volume/config", json.dumps({"name": "Volume"}).encode(), True)


async def from_client(topic, payload, retain):
    """Stands in for the broker's deliver(): logs what a client published, passes it on, lets the devices react."""
    text = payload.decode("utf-8", "replace")
    if LOG:
        with open(LOG, "a", encoding="utf-8") as f:
            f.write(json.dumps({"topic": topic, "payload": text, "retain": bool(retain)}) + "\n")
    await publish_to_clients(topic, payload, retain)
    for tv in TVS.values():
        if topic.startswith(tv.topic + "/set/") or topic.startswith(tv.topic + "/cmd/"):
            await tv.command(topic[len(tv.topic) + 1:], text.strip())


async def add_garage():
    tv = Television("tv/garage", "Garage")
    TVS[tv.topic] = tv
    await tv.announce()


async def lose_living():
    TVS["tv/living"].online = False
    await publish_to_clients("tv/living/status", json.dumps(
        {"state": "offline", "reason": "connection lost (crash, power loss or network)"}).encode(), True)


async def main():
    global LOG
    port = int(sys.argv[1])
    LOG = sys.argv[2] if len(sys.argv) > 2 else None
    broker["deliver"] = from_client
    await seed()
    loop = asyncio.get_running_loop()
    loop.add_signal_handler(signal.SIGUSR1, lambda: asyncio.ensure_future(add_garage()))
    loop.add_signal_handler(signal.SIGUSR2, lambda: asyncio.ensure_future(lose_living()))
    server = await asyncio.start_server(broker["tcp"], "127.0.0.1", port)
    print("ready", flush=True)
    async with server:
        while True:
            await asyncio.sleep(REPORT_EVERY_S)
            for tv in list(TVS.values()):
                if tv.online:
                    await tv.report()


try:
    asyncio.run(main())
except KeyboardInterrupt:
    pass
