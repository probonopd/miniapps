# minible: theory of operation

## Objective

From one stationary receiver that only listens, tell:

- **individuals**: which devices belong to one person, and when that person is here;
- **households**: which persons belong together (they sleep here) and which fixed devices (TVs, lamps, speakers)
  switch with them;
- **anomalies**: what is unusual now against each device's or person's own routine;
- and, from the routines, **what to expect next** ("usually leaves at 08:30").

Everything is computed on the device, from anonymous data: no full device address exists outside the root helper,
nothing leaves the Echo. All devices are treated alike, whoever they belong to.

## What one receiver can know

- **That a device is sending, and how strongly it arrives.** Signal strength (RSSI) depends on distance, walls,
  bodies and the device's own transmit power. It gives a rough band (this room, elsewhere in the home, a
  neighbor's), never a position or a direction.
- **What the device says about itself** in its advertisements: its kind (Apple, Windows, Samsung, Google Fast Pair,
  lights, beacons, sensors), sometimes its name, model, state ("screen on", "watch on wrist"), measured values.
- **Not who it belongs to.** That has to be inferred from behavior over days.

Phones and most accessories change their address every few minutes; the Linker joins the addresses of one device
where the evidence allows (bytes they keep across the change, or a new address of the same kind starting right after
the old one ended with a similar signal). One address is always one device, however long it was away.

## Pipeline

```
advertisements -> helper (mask addresses, log per minute, sessions, payload runs)
               -> app: decode -> link addresses into devices -> classify -> coverage
               -> statistics: together, households, appliances, habits, anomalies, motion
               -> interpretation in plain words
```

### 1. Coverage: only listened time counts

The log can stop listening: an outage, a crash, a Bluetooth restart, Android's 30-minute scan limit (BLE.md). Such
time must not look like every device leaving and coming back together. A minute counts as **listened** when at
least 5 devices were heard in it (dozens are heard at a busy place) and its neighbors were listened too, since a
gap's edge minutes are only partly listened. Every statistic below is computed over listened minutes only. An
arrival or departure counts only when the 3 minutes on each side of it were listened. Nobody is "missing" while the
log is not listening.

### 2. Classification

- **Category** by what the device says: phones and computers, watches and headphones, trackers, home and lights,
  sensors, beacons, unknown.
- **Role** by what that kind of device says about people (from the protocols, see BLE.md):
  - *person*: Apple Nearby Info and Handoff (sent by phones, watches, Macs in use), bands and watches, Windows
    laptops and phones;
  - *item*: Find My (sent by an item away from its owner's phone), tags, headphones;
  - *fixed*: lights, AirPlay receivers, desktop PCs, beacons, sensors;
  - *unknown*.
- **Fixed by behavior**: heard in 90 % or more of the listened minutes, over 6 listened hours at least. That covers
  a neighbor's TV or one's own lights whatever their kind.
- **Motion**: a stay that starts and ends 8 dB or more below its median signal **fades** (the device was carried
  in and out). One that starts and ends within 4 dB of it is **abrupt** (switched on or off, or a phone going to
  sleep). Two edges or more, with one kind outnumbering the other two to one, give a verdict. Only listened edges
  count, since an outage cuts a stay off at full strength too.

### 3. Individuals: devices that come and go together

For every pair of devices that are not fixed and were heard for 10 minutes or more:

- **shared events**: arrivals with arrivals and departures with departures within ±3 minutes. Moments when 30 % or
  more of all devices (and at least 3 others) change at once are left out: those are restarts, not people;
- **overlap**: the Jaccard index of the minutes both were heard;
- **phi**: the correlation of the two per-minute presence series over the listened minutes;
- **chance**: the highest phi of the same pair with one side shifted by whole days. Two devices both here every
  evening correlate by the daily rhythm alone; only a phi above every day-shifted one says more. This is the
  shuffling null of Crandall et al. (PNAS 2010).

Shared events must be **unlikely by chance**: with a and b events of one kind spread over T listened seconds,
about a·b·2·180/T coincidences happen anyway. A pair counts only when the Poisson probability of seeing as many or
more is below 0.05 divided by the number of pairs tested. With a hundred devices a few coincidences are certain
somewhere, and without this they chain everything into one group. A short log therefore yields few groups, which is
the honest answer.

A pair **comes and goes together** when it shares 2 events or more (70 % of the rarer one's, and unlikely by
chance), or overlaps 80 % or more over an hour (only once the log covers two days: in a short log everything that
was here all along overlaps). Once the log covers two days, its phi must also be 0.3 or more and beat chance by 0.1. Connected
pairs form a **group**: one person's phone, watch and headphones, or people who always move together. A person's
device alone, heard for an hour or more, is a group of its own.

### 4. Households

People of one household sleep there. Groups present on the same nights (22:00 to 06:00, 30 listened minutes of a
night at least) on 70 % of the nights either was here, over 3 nights at least, form one **household**. This follows
Eagle and Pentland (PNAS 2009): co-presence in the evenings and at night tells real ties from chance. A group alone
on 3 nights or more is a household of its own.

### 5. Appliances: what switches with whom

A fixed device that comes and goes (lights, TVs and speakers advertise only while powered) belongs to a group when
all of this holds:

- it is on in 50 % or more of the group's listened minutes;
- it is on in 20 % or less of the other minutes;
- it is on four times as often with the group as without;
- both counts reach an hour at least.

Lift against the overall share would not do: for a group here half the time it can never exceed 2. The **lag** is
the median time from the group's arrival to the device switching on. **Follows** counts how many of the device's
switch-ons came within 30 minutes after such an arrival: "TV 3F:B4 is on in 85 % of the minutes with group A,
otherwise 5 %, +4 min after arrival, switched on after it 6 of 7 times".

The arrivals used are the ones at which the group **approached**: its signal faded in (started 8 dB or more below
its usual level), as when someone walks in, rather than a phone waking up at full strength. Those are used when
there are 2 or more; otherwise all of its arrivals count. Over days this ties people to the TVs, lamps and speakers
they switch on. Devices that are always on (a lamp left plugged in and advertising) are fixed by behavior and tell
nothing.

### 6. Habits and prediction

Per group, separately for weekdays and weekends: the 90-minute window of the day holding arrivals (or departures)
on the most days. It counts as a **habit** when it holds 3 days or more and 60 % of the listened days of that kind.
Then the next densest window, so a morning and an evening habit can both be found. Each habit is reported as
median ± median deviation ("leaves at 08:30 ± 10 min, on 4 of 5 weekdays"). The next habit due today is the
**prediction**.

### 7. Anomalies

Against each group's own profile: the share of listened minutes per hour of the day it was here, once that hour was
listened on 3 days or more.

- **Unusual hour**: here now at an hour it is here in less than 5 % of the time.
- **Missing**: not here at an hour it is here in 80 % or more of the time. Only while the log listens.
- **New and near**: a device first heard in the last 30 minutes, at -65 dBm or stronger, once the log is a day old.

### 8. Who is home, per household

For each household: its groups heard now (within the last 2 minutes). If none is heard but one of the household's
appliances is on, someone **probably** is (a phone gone quiet while the TV runs). Otherwise nobody, with the time
the last one was heard.

### 9. People estimate

A lower bound: devices of the person role heard now, for 10 minutes or more, at -80 dBm or stronger (weaker is
taken for a neighbor's), and not fixed. One person often carries two such devices, and a locked phone may go quiet.

### 10. Interpretation

Plain-word readings, each from its evidence:

| Evidence | Reading |
|---|---|
| median signal ≥ -65 / -65 to -80 / < -85 dBm | in this room / elsewhere in the home / a neighbor's or outside |
| fades + person or item | carried in and out |
| abrupt + person | the phone sleeps or Bluetooth is off, not necessarily gone |
| abrupt + fixed | switched on and off |
| fades + fixed | more likely a neighbor's device with a varying signal |
| group here on 70 % of nights | probably sleeps here |
| group never here at night | visits, works here or passes by |
| appliance with group | probably switches it on (with its lag) |
| Find My | an item away from its owner's phone |
| Fast Pair, AirPods | headphones switched on |

## Limits

- **One receiver**: signal strength mixes distance and obstacles. A person in the next room and a neighbor through a
  thin wall can look alike; the bands are starting points.
- **Quiet devices**: locked iPhones send less, many Android phones send nothing unless an app advertises, and
  passive scanning misses names given only on request.
- **Address rotation**: the Linker is a guess. Two phones of one kind rotating at the same moment can swap.
- **Little data**: every statistic needs days. Thresholds are starting points from the cited work or plain
  judgment, to be tuned on the log; they are constants at the top of each class.

## Privacy and legal

- No full address is ever stored or shown (BLE.md section 4).
- Data stays on the Echo for 7 days; there is no export.
- A hashed address is pseudonymous, not anonymous, and presence patterns are hard to anonymize. Data protection
  authorities treat Wi-Fi and Bluetooth tracking as personal data processing; see the Spanish AEPD's guidance on
  Wi-Fi tracking (aepd.es). The household exemption of the GDPR (Art. 2(2)(c)) is read narrowly; see the CJEU in
  Ryneš (C-212/13). Analyzing devices beyond one's own household is observation of other people: keep it on the
  device, short-lived, and anonymous.

## Where in the code

| Step | Class |
|---|---|
| decoding | `Decoder`, `BtHome` |
| addresses into devices | `Linker` |
| category, role | `Category`, `Role` |
| listened time | `Coverage` |
| fixed, people estimate | `Presence` |
| motion | `Motion` |
| together, groups | `Together` |
| households, appliances | `Household` |
| habits, prediction | `Routine` |
| anomalies | `Anomaly` |
| plain-word readings | `Interpret` |
| putting it together, screens | `MainActivity` |

Host tests for all of it, with constructed data: `sh test.sh`.
