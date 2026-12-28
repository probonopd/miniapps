/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>
#import "Testing.h"
#import "FLFleet.h"
#import "t_FLHelpers.h"

static NSArray *
Topics(FLFleet *fleet)
{
  return [[fleet devices] valueForKey: @"topic"];
}

int
main(void)
{
  NSAutoreleasePool *pool = [NSAutoreleasePool new];
  FLFleet *fleet = [[FLFleet new] autorelease];
  FLDevice *tv, *call, *reader;
  NSArray *want;
  NSDate *now = [NSDate date];

  UseEnglish();

  /* --- discovery: nothing is known in advance --- */
  PASS([[fleet devices] count] == 0, "an empty fleet has no devices");
  Feed(fleet, @"tv/living/state", @"{\"channel\":\"One\",\"volume\":35,\"picture\":true}");
  PASS([[fleet devices] count] == 0, "a state alone does not make a device");
  Feed(fleet, @"tv/living/status", @"{\"state\":\"online\",\"since\":1,\"url\":true,\"shell\":false,\"jitsi\":true,\"speech\":true}");
  want = [NSArray arrayWithObject: @"tv/living"];
  PASS_EQUAL(Topics(fleet), want, "a status topic makes a device");
  tv = [fleet deviceWithTopic: @"tv/living"];
  PASS([tv messageForSuffix: @"state"] != nil, "a message that came before the status is handed to the device");
  PASS([tv kind] == FLDeviceKindTelevision, "a status with a state is a TV");
  PASS_EQUAL([tv currentChannel], @"One", "the channel is read from the state");
  PASS([tv volume] == 35, "the volume is read from the state");
  PASS([tv supportsPlay] && ![tv supportsShell] && [tv supportsVideoCall] && [tv supportsSpeech],
       "the features are the status flags");

  Feed(fleet, @"homeassistant/sensor/tv_living/volume/config", @"{\"name\":\"Volume\"}");
  PASS([[fleet devices] count] == 1, "topics without a status are no device");

  Feed(fleet, @"reader/status", @"awake until 12:00");
  Feed(fleet, @"reader/telemetry", @"{\"battery_pct\":80,\"wlan\":{\"rssi_dbm\":-60}}");
  Feed(fleet, @"reader/config/interval", @"600");
  reader = [fleet deviceWithTopic: @"reader"];
  PASS(reader != nil && [reader kind] == FLDeviceKindGeneric, "a status in an unknown format is a generic device");
  PASS([reader availabilityAtDate: now] == FLAvailabilityUnknown, "whose availability is not guessed");
  PASS_EQUAL([reader summaryAtDate: now], @"awake until 12:00", "and whose status text is shown as it is");
  PASS([reader messageForSuffix: @"config/interval"] != nil, "deeper topics belong to the device");

  /* --- the call app of a device is part of that device (minicall: it lives at <device topic>/call) --- */
  PASS([tv callAvailability] == FLAvailabilityUnknown, "a TV without a call app says nothing about calls");
  Feed(fleet, @"tv/living/call/offer", @"{}");
  Feed(fleet, @"tv/living/call/status", @"{\"online\":true,\"name\":\"Living Room\"}");
  PASS([fleet deviceWithTopic: @"tv/living/call"] == nil, "the call app at <topic>/call is no device of its own");
  PASS([tv messageForSuffix: @"call/offer"] != nil && [tv messageForSuffix: @"call/status"] != nil,
       "its topics are the TV's");
  PASS([tv callAvailability] == FLAvailabilityOnline, "and the TV tells that it is ready for calls");
  Feed(fleet, @"tv/living/call/status", @"{\"online\":false,\"name\":\"Living Room\"}");
  PASS([tv callAvailability] == FLAvailabilityOffline, "or not");

  /* --- any other endpoint below a device is a device of its own --- */
  Feed(fleet, @"tv/living/moto/status", @"{\"online\":true,\"name\":\"Moto\"}");
  Feed(fleet, @"tv/living/moto/offer", @"{}");
  call = [fleet deviceWithTopic: @"tv/living/moto"];
  PASS(call != nil && [call kind] == FLDeviceKindCall, "a status with online is a call app");
  PASS([tv messageForSuffix: @"moto/offer"] == nil && [call messageForSuffix: @"offer"] != nil,
       "which has the topics below it");
  PASS_EQUAL([call displayName], @"Moto", "and is named by its status");
  PASS([call availabilityAtDate: now] == FLAvailabilityOnline, "online true is online");
  Feed(fleet, @"tv/livingroom/status", @"{\"state\":\"offline\",\"reason\":\"app stopped\"}");
  want = [NSArray arrayWithObjects: @"reader", @"tv/living", @"tv/living/moto", @"tv/livingroom", nil];
  PASS_EQUAL(Topics(fleet), want, "the list is in topic order and has one row per device");
  {
    FLFleet *other = AUTORELEASE([FLFleet new]);

    Feed(other, @"den/call/status", @"{\"online\":true,\"name\":\"Den\"}");
    PASS([other deviceWithTopic: @"den/call"] != nil, "a call app with no device above it is listed itself");
    Feed(other, @"den/status", @"{\"state\":\"online\"}");
    PASS([other deviceWithTopic: @"den/call"] == nil && [[other devices] count] == 1
         && [[other deviceWithTopic: @"den"] callAvailability] == FLAvailabilityOnline,
         "and joins its device when that turns up later");
    Feed(other, @"den/status", @"");
    PASS([other deviceWithTopic: @"den/call"] != nil, "and is listed again when the device is gone");
  }

  /* --- names and availability --- */
  PASS_EQUAL([tv displayName], @"living", "without a name the last part of the topic is shown");
  Feed(fleet, @"tv/living/config", @"{\"device_name\":\"Living Room TV\",\"footer\":true,\"footer_seconds\":8}");
  PASS_EQUAL([tv displayName], @"Living Room TV", "the device name from the settings wins");
  PASS([tv availabilityAtDate: now] == FLAvailabilityOnline, "online with a fresh state is online");
  PASS([tv availabilityAtDate: [now dateByAddingTimeInterval: FLDeviceStaleInterval + 5]] == FLAvailabilityStale,
       "online without a state report for too long is stale");
  PASS_EQUAL([tv summaryAtDate: now], @"One", "the summary of a running TV is its channel");
  {
    FLDevice *off = [fleet deviceWithTopic: @"tv/livingroom"];
    PASS([off availabilityAtDate: now] == FLAvailabilityOffline, "state offline is offline");
    PASS_EQUAL([off summaryAtDate: now], @"Offline - app stopped", "the summary of an offline TV says why");
    PASS(![off supportsPlay], "an offline status names no features");
  }
  Feed(fleet, @"tv/living/state", @"{\"channel\":\"\",\"power\":\"standby\",\"volume\":35}");
  PASS_EQUAL([tv summaryAtDate: now], @"Standby", "standby is shown");

  /* --- settings, channels, data --- */
  Feed(fleet, @"tv/living/channels", @"[{\"number\":0,\"name\":\"One\",\"url\":\"http://x\"},{\"number\":1,\"name\":\"Two\",\"url\":\"http://y\"}]");
  want = [NSArray arrayWithObjects: @"One", @"Two", nil];
  PASS_EQUAL([tv channelNames], want, "the channel names come from the channels topic");
  PASS_EQUAL([[tv settings] objectForKey: @"footer_seconds"], [NSNumber numberWithInt: 8], "the settings are the config topic");
  PASS(![tv hasPlaylist], "no playlist topic, no playlist");
  Feed(fleet, @"tv/living/playlist", @"#EXTM3U\n");
  PASS([tv hasPlaylist], "a playlist topic is a playlist");
  {
    NSArray *rows = [reader dataRows];
    NSDictionary *row = nil;
    NSUInteger i;

    for (i = 0; i < [rows count]; i++)
      {
        if ([[[rows objectAtIndex: i] objectForKey: @"key"] isEqual: @"wlan.rssi_dbm"])
          {
            row = [rows objectAtIndex: i];
          }
      }
    PASS(row != nil && [[row objectForKey: @"value"] isEqual: @"-60"] && [[row objectForKey: @"topic"] isEqual: @"telemetry"],
         "nested values are flattened into data rows");
  }

  /* --- live events --- */
  {
    NSUInteger before = [[tv activity] count];

    [fleet handleMessage: Msg(@"tv/living/result", @"{\"command\":\"cmd/play\",\"ok\":false,\"message\":\"not an address\"}", NO)];
    PASS([[tv activity] count] == before + 1, "a command reply is kept in the activity");
    PASS([[[tv activity] lastObject] isProblem], "a refused command is a problem");
    PASS([[[[tv activity] lastObject] text] rangeOfString: @"not an address"].location != NSNotFound, "with the device's words");
    [fleet handleMessage: Msg(@"tv/living/state", @"{\"channel\":\"Two\",\"volume\":40}", NO)];
    PASS([[tv activity] count] == before + 1, "the regular state report is no activity");
    PASS([tv volume] == 40, "but updates the state");
    [fleet handleMessage: Msg(@"tv/living/status", @"{\"state\":\"offline\",\"reason\":\"connection lost\"}", NO)];
    PASS([[tv activity] count] == before + 2, "going offline is activity");
  }

  /* --- what the screen does, in words --- */
  {
    FLDevice *words;

    Feed(fleet, @"tv/words/status", @"{\"state\":\"online\"}");
    words = [fleet deviceWithTopic: @"tv/words"];
    PASS_EQUAL([words screenDescription], @"", "nothing known, nothing said");
    Feed(fleet, @"tv/words/state", @"{\"display\":\"on\",\"screen\":\"ok\",\"power\":\"on\"}");
    PASS_EQUAL([words screenDescription], @"On", "a display that is on with a picture is just on");
    Feed(fleet, @"tv/words/state", @"{\"display\":\"off\",\"screen\":\"ok\",\"power\":\"on\"}");
    PASS_EQUAL([words screenDescription], @"Off", "off");
    Feed(fleet, @"tv/words/state", @"{\"display\":\"on\",\"screen\":\"yellow-no-internet\",\"power\":\"on\"}");
    PASS_EQUAL([words screenDescription], @"On - no internet connection", "what is wrong with the picture is said in words");
    Feed(fleet, @"tv/words/state", @"{\"display\":\"on\",\"screen\":\"hdmi\",\"power\":\"on\"}");
    PASS_EQUAL([words screenDescription], @"On - HDMI input", "also where the picture comes from");
    Feed(fleet, @"tv/words/state", @"{\"display\":\"on\",\"screen\":\"future-thing\",\"power\":\"on\"}");
    PASS_EQUAL([words screenDescription], @"On - future-thing", "a kind this app does not know is shown as it is");
    Feed(fleet, @"tv/words/state", @"{\"display\":\"off\",\"screen\":\"standby\",\"power\":\"standby\"}");
    PASS_EQUAL([words screenDescription], @"Standby", "standby wins");
    Feed(fleet, @"tv/words/status", @"");
  }

  /* --- one-shot messages are events, not state --- */
  {
    NSUInteger before = [[tv activity] count];

    [fleet handleMessage: Msg(@"tv/living/set/volume", @"50", NO)];
    PASS([tv messageForSuffix: @"set/volume"] == nil, "a command that passes by is not kept as data of the device");
    PASS([[tv activity] count] == before + 1, "but is activity: someone steered the device");
    PASS_EQUAL([[[tv activity] lastObject] text], @"Command: set/volume 50", "worded as a command");
    PASS([tv messageForSuffix: @"result"] == nil, "a command reply is not kept as data either");
    [fleet handleMessage: Msg(@"tv/living/set/blescan", @"all", YES)];
    PASS([tv messageForSuffix: @"set/blescan"] != nil, "a retained command is state on the broker and is shown");
  }

  /* --- staleness is measured on this computer's clock where it can be --- */
  {
    FLDevice *skewed;

    Feed(fleet, @"tv/skewed/status", @"{\"state\":\"online\"}");
    skewed = [fleet deviceWithTopic: @"tv/skewed"];
    Feed(fleet, @"tv/skewed/telemetry", @"{\"time\":\"2020-01-01T00:00:00Z\"}");
    Feed(fleet, @"tv/skewed/state", @"{\"volume\":1}");
    PASS([skewed availabilityAtDate: now] == FLAvailabilityStale, "a retained state is as old as the device says");
    [fleet handleMessage: Msg(@"tv/skewed/state", @"{\"volume\":2}", NO)];
    PASS([skewed availabilityAtDate: now] == FLAvailabilityOnline,
         "a state that just arrived is fresh, whatever the device's clock says");
  }

  /* --- the activity outlives the cap and a reconnect --- */
  {
    NSUInteger serial = [tv activitySerial];
    NSUInteger count, i;

    for (i = 0; i < 600; i++)
      {
        [tv addActivity: @"x" problem: NO date: now];
      }
    PASS([[tv activity] count] == 500, "the activity is capped");
    PASS([tv activitySerial] == serial + 600, "but its serial number still tells that something was added");
    count = [[tv activity] count];
    [fleet reset];
    PASS([[fleet devices] count] == 0, "reset forgets all devices");
    Feed(fleet, @"tv/living/status", @"{\"state\":\"online\"}");
    PASS([[[fleet deviceWithTopic: @"tv/living"] activity] count] == count,
         "a device that is there again after a reconnect has its activity back");
    PASS([[fleet deviceWithTopic: @"tv/living"] messageForSuffix: @"channels"] == nil, "but none of its old data");
    tv = [fleet deviceWithTopic: @"tv/living"];
    Feed(fleet, @"tv/living/moto/offer", @"{}");
    Feed(fleet, @"tv/living/moto/status", @"{\"online\":true,\"name\":\"Moto\"}");
  }

  /* --- a cleared status removes the device --- */
  Feed(fleet, @"tv/living/moto/status", @"");
  PASS([fleet deviceWithTopic: @"tv/living/moto"] == nil, "an empty status (cleared on the broker) removes the device");
  PASS([tv messageForSuffix: @"moto/offer"] != nil, "its topics fall back to the device above");

  /* --- the radio and its stations --- */
  {
    FLFleet *other = AUTORELEASE([FLFleet new]);
    FLDevice *set;
    NSArray *stations;

    Feed(other, @"tv/den/status", @"{\"state\":\"online\"}");
    Feed(other, @"tv/den/channels", @"[{\"number\":1,\"name\":\"One\",\"url\":\"http://x/1\"},{\"number\":2,\"name\":\"Radio\",\"url\":\"radio:\"}]");
    Feed(other, @"tv/den/state", @"{\"channel\":\"One\",\"power\":\"on\"}");
    set = [other deviceWithTopic: @"tv/den"];
    PASS([set radioStations] == nil, "a device that publishes no stations has none to offer");
    PASS(![set supportsPowerButton], "and one whose status does not say so cannot be turned off like with its button");
    Feed(other, @"tv/den/radio/stations", @"[{\"id\":\"s1\",\"name\":\"One FM\"},{\"id\":\"s2\",\"name\":\"Two\"},{\"name\":\"no id\"},7]");
    stations = [set radioStations];
    PASS([stations count] == 2 && [[[stations objectAtIndex: 1] objectForKey: @"name"] isEqual: @"Two"],
         "the stations are those the device published, with id and name; anything else is left out");
    PASS(![set isOnRadio], "a TV channel is not the radio");
    Feed(other, @"tv/den/state", @"{\"channel\":\"Radio\",\"station\":\"Two\",\"station_id\":\"s2\",\"power\":\"on\"}");
    PASS([set isOnRadio], "the channel whose address is radio: is the radio, whatever its name");
    PASS_EQUAL([set currentStationID], @"s2", "the station that plays is told by its id");
    PASS_EQUAL([set summaryAtDate: [NSDate date]], @"Radio - Two", "and named in the summary");
    Feed(other, @"tv/den/status", @"{\"state\":\"online\",\"off\":true}");
    PASS([set supportsPowerButton], "a status with off says the device can be turned off and on");
    PASS([set isTurnedOn], "power on is on");
    Feed(other, @"tv/den/state", @"{\"channel\":\"\",\"power\":\"standby\"}");
    PASS(![set isTurnedOn] && ![set isOnRadio], "power standby is off");
  }

  /* --- a last will that came after the device was back --- */
  {
    FLFleet *other = AUTORELEASE([FLFleet new]);
    FLDevice *echo;
    NSDate *soon = [NSDate dateWithTimeIntervalSinceNow: 5];

    Feed(other, @"tv/echo/status", @"{\"state\":\"offline\",\"reason\":\"connection lost\"}");
    Feed(other, @"tv/echo/state", @"{\"channel\":\"One\"}");
    echo = [other deviceWithTopic: @"tv/echo"];
    PASS([echo availabilityAtDate: soon] == FLAvailabilityOffline, "an offline status with an old retained state is offline");
    [other handleMessage: [FLMessage messageWithTopic: @"tv/echo/state"
                                              payload: [@"{\"channel\":\"One\"}" dataUsingEncoding: NSUTF8StringEncoding]
                                             retained: NO
                                                 date: [NSDate dateWithTimeIntervalSinceNow: 1]]];
    PASS([echo availabilityAtDate: soon] == FLAvailabilityOnline,
         "a device that reports after its offline status is online: the status is stale");
    PASS_EQUAL([echo summaryAtDate: soon], @"One", "and is described like any online device");
    PASS([echo statusIsStale], "the stale status is told");
    PASS([echo supportsSpeech] && [echo supportsPlay],
         "what it supports is in the status it never sent, so nothing is ruled out: the device answers itself");
    [other handleMessage: [FLMessage messageWithTopic: @"tv/echo/status"
                                              payload: [@"{\"state\":\"offline\",\"reason\":\"app stopped\"}" dataUsingEncoding: NSUTF8StringEncoding]
                                             retained: NO
                                                 date: [NSDate dateWithTimeIntervalSinceNow: 2]]];
    PASS([echo availabilityAtDate: soon] == FLAvailabilityOffline && ![echo statusIsStale],
         "an offline status after the last report is offline");
    PASS([echo availabilityAtDate: [NSDate dateWithTimeIntervalSinceNow: 4000]] == FLAvailabilityOffline, "and stays so");
  }

  [fleet reset];
  PASS([[fleet devices] count] == 0, "reset forgets all devices");
  {
    NSArray *filters = [NSArray arrayWithObject: @"+/+/#"];
    PASS_EQUAL([FLFleet subscriptionFilters], filters,
               "one filter: the multi-level wildcard also matches its parent level, a second filter would deliver twice");
  }

  PASS_EQUAL([FLFleet emptyTextWithProblem: nil connected: YES connecting: YES waiting: YES],
             @"Connecting...", "just connected, it does not claim that there are no devices");
  PASS_EQUAL([FLFleet emptyTextWithProblem: nil connected: YES connecting: YES waiting: NO],
             @"No device has reported yet.", "after waiting it says only what is known");
  PASS_EQUAL([FLFleet emptyTextWithProblem: @"down" connected: NO connecting: YES waiting: NO], @"down",
             "a connection problem is what is said");
  PASS_EQUAL([FLFleet emptyTextWithProblem: nil connected: NO connecting: YES waiting: NO],
             @"Connecting to the broker...", "not yet connected");

  [pool release];
  return 0;
}
