/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>
#import "Testing.h"
#import "FLCommand.h"
#import "t_FLHelpers.h"

static NSString *
Text(FLCommand *c)
{
  return [[[NSString alloc] initWithData: [c payload] encoding: NSUTF8StringEncoding] autorelease];
}

int
main(void)
{
  NSAutoreleasePool *pool = [NSAutoreleasePool new];
  FLDevice *d = [[[FLDevice alloc] initWithTopic: @"tv/living"] autorelease];
  FLCommand *c;
  NSString *problem = nil;
  NSUInteger i;

  UseEnglish();

  c = [FLCommand setVolume: 35 device: d problem: &problem];
  PASS_EQUAL([c topic], @"tv/living/set/volume", "volume goes to set/volume");
  PASS_EQUAL(Text(c), @"35", "as a plain number");
  PASS(![c isRetained], "and is not retained");
  problem = nil;
  PASS([FLCommand setVolume: 101 device: d problem: &problem] == nil && problem != nil, "volume above 100 is refused");
  PASS([FLCommand setVolume: -1 device: d problem: &problem] == nil, "volume below 0 is refused");

  c = [FLCommand setChannel: @"Das Erste" device: d problem: &problem];
  PASS_EQUAL([c topic], @"tv/living/set/channel", "channel goes to set/channel");
  PASS_EQUAL(Text(c), @"Das Erste", "by name");
  PASS([FLCommand setChannel: @"  " device: d problem: &problem] == nil, "an empty channel is refused");

  c = [FLCommand play: @" https://example.org/a.m3u8 " device: d problem: &problem];
  PASS_EQUAL([c topic], @"tv/living/cmd/play", "play goes to cmd/play");
  PASS_EQUAL(Text(c), @"https://example.org/a.m3u8", "trimmed");
  problem = nil;
  PASS([FLCommand play: @"example.org" device: d problem: &problem] == nil && problem != nil,
       "an address without a scheme is refused here already, as the device would");
  PASS([FLCommand play: @"http://a b" device: d problem: &problem] == nil, "an address with a blank is refused");

  PASS_EQUAL([[FLCommand goHomeOnDevice: d] topic], @"tv/living/cmd/home", "home");
  PASS_EQUAL([[FLCommand reloadPlaylistOnDevice: d] topic], @"tv/living/cmd/reload-playlist", "reload playlist");
  c = [FLCommand setScreenOn: NO device: d];
  PASS([[c topic] isEqual: @"tv/living/cmd/screen"] && [Text(c) isEqual: @"off"], "screen off");
  c = [FLCommand setScreenOn: YES device: d];
  PASS_EQUAL(Text(c), @"on", "screen on");

  c = [FLCommand showMessage: @"Dinner is ready" device: d problem: &problem];
  PASS([[c topic] isEqual: @"tv/living/cmd/message"] && [Text(c) isEqual: @"Dinner is ready"], "message");
  PASS([FLCommand showMessage: @"" device: d problem: &problem] == nil, "an empty message is refused");
  c = [FLCommand showMessage: @"{not json" device: d problem: &problem];
  PASS(c == nil, "a message that starts like JSON but is none is refused: the device would show the braces");
  {
    NSString *longText = [@"" stringByPaddingToLength: 1001 withString: @"x" startingAtIndex: 0];
    FLMessageOptions *o = [FLMessageOptions options];

    PASS([FLCommand showMessage: longText options: o device: d problem: &problem] != nil,
         "a long text can be shown");
    [o setMode: @"both"];
    PASS([FLCommand showMessage: longText options: o device: d problem: &problem] == nil,
         "but more than 1000 characters cannot be spoken");
    [o setMode: @"speech"];
    c = [FLCommand showMessage: @"Hello" options: o device: d problem: &problem];
    PASS([[c topic] isEqual: @"tv/living/cmd/message"], "a message that is only spoken is a message too");
  }

  c = [FLCommand radioStationWithID: @"s24939" name: @"One FM" device: d];
  PASS([[c topic] isEqual: @"tv/living/cmd/radio"] && [Text(c) isEqual: @"s24939"] && ![c isRetained],
       "a radio station is chosen by its id");
  PASS_EQUAL([c plainDescriptionForDevice: d], @"Radio station One FM", "and told by its name");
  PASS([FLCommand radioStationWithID: @"" name: @"x" device: d] == nil, "no id, no command: an empty one would only switch to the radio");
  c = [FLCommand turnOn: NO device: d];
  PASS([[c topic] isEqual: @"tv/living/cmd/off"] && [[c payload] length] == 0 && ![c isRetained], "turning off is cmd/off");
  PASS_EQUAL([[FLCommand turnOn: YES device: d] topic], @"tv/living/cmd/on", "turning on is cmd/on");

  c = [FLCommand videoCall: @"FamilyRoom" device: d problem: &problem];
  PASS([[c topic] isEqual: @"tv/living/cmd/jitsi"] && [Text(c) isEqual: @"FamilyRoom"], "video call");
  c = [FLCommand endVideoCallOnDevice: d];
  PASS([[c topic] isEqual: @"tv/living/cmd/jitsi"] && [Text(c) isEqual: @"hangup"], "end video call");
  c = [FLCommand call: @"Moto" device: d problem: &problem];
  PASS([[c topic] isEqual: @"tv/living/cmd/call"] && [Text(c) isEqual: @"Moto"], "call");
  PASS([FLCommand call: @"hangup" device: d problem: &problem] == nil, "nobody is called hangup: that word ends the call");
  c = [FLCommand hangUpOnDevice: d];
  PASS([[c topic] isEqual: @"tv/living/cmd/call"] && [Text(c) isEqual: @"hangup"], "hang up");

  c = [FLCommand shell: @"uptime" device: d problem: &problem];
  PASS([[c topic] isEqual: @"tv/living/cmd/shell"] && [Text(c) isEqual: @"uptime"], "shell");
  PASS([FLCommand shell: @" " device: d problem: &problem] == nil, "an empty shell command is refused");

  c = [FLCommand setSetting: @"footer" value: [NSNumber numberWithBool: YES] device: d problem: &problem];
  PASS([[c topic] isEqual: @"tv/living/set/footer"] && [Text(c) isEqual: @"on"], "a switch is set with on");
  c = [FLCommand setSetting: @"footer" value: [NSNumber numberWithBool: NO] device: d problem: &problem];
  PASS_EQUAL(Text(c), @"off", "and off");
  {
    FLMessage *m = Msg(@"tv/living/config", @"{\"footer\":true,\"n\":1}", YES);
    c = [FLCommand setSetting: @"footer" value: [[m JSONDictionary] objectForKey: @"footer"] device: d problem: &problem];
    PASS_EQUAL(Text(c), @"on", "a true that came from the device is a switch");
    c = [FLCommand setSetting: @"n" value: [[m JSONDictionary] objectForKey: @"n"] device: d problem: &problem];
    PASS_EQUAL(Text(c), @"1", "a 1 that came from the device is a number");
  }
  c = [FLCommand setSetting: @"footer_seconds" value: [NSNumber numberWithInt: 8] device: d problem: &problem];
  PASS_EQUAL(Text(c), @"8", "a number is set as a number");
  c = [FLCommand setSetting: @"device_name" value: @"Living Room" device: d problem: &problem];
  PASS_EQUAL(Text(c), @"Living Room", "a text is set as it is");
  c = [FLCommand setSetting: @"schedule" value: [NSArray array] device: d problem: &problem];
  PASS_EQUAL(Text(c), @"[]", "a list is set as JSON");
  PASS_EQUAL([c plainDescriptionForDevice: d], @"Schedule: 0 messages", "a schedule is told by its size, not as JSON");
  PASS([FLCommand setSetting: @"a/b" value: @"x" device: d problem: &problem] == nil, "a key cannot reach another topic");
  PASS([FLCommand setSetting: @"#" value: @"x" device: d problem: &problem] == nil, "nor be a wildcard");

  c = [FLCommand setPlaylist: @"#EXTM3U\n#EXTINF:-1,One\nhttp://x\n" device: d problem: &problem];
  PASS_EQUAL([c topic], @"tv/living/set/playlist", "playlist");
  PASS([FLCommand setPlaylist: @"\n" device: d problem: &problem] == nil, "an empty playlist is refused");

  {
    NSArray *want = [NSArray arrayWithObjects: @"standby", @"wake", @"deep-standby", @"power-off", @"reboot", nil];
    PASS_EQUAL([FLCommand powerActions], want, "the power actions are the five the TV topics name");
    for (i = 0; i < [want count]; i++)
      {
        NSString *action = [want objectAtIndex: i];
        NSString *topic = [@"tv/living/cmd/" stringByAppendingString: action];
        c = [FLCommand power: action device: d problem: &problem];
        PASS([[c topic] isEqual: topic] && ![c isRetained], "power %s", [action UTF8String]);
      }
    PASS([FLCommand power: @"explode" device: d problem: &problem] == nil, "an unknown power action is refused");
  }

  c = [FLCommand publishText: @"600" toSuffix: @"config/interval" retained: YES device: d problem: &problem];
  PASS([[c topic] isEqual: @"tv/living/config/interval"] && [c isRetained], "a free message can be retained when asked");
  c = [FLCommand publishText: @"" toSuffix: @"cmd/reboot" retained: NO device: d problem: &problem];
  PASS(c != nil && [[c payload] length] == 0, "a free message may be empty");
  PASS([FLCommand publishText: @"x" toSuffix: @"" retained: NO device: d problem: &problem] == nil, "but needs a topic");
  PASS([FLCommand publishText: @"x" toSuffix: @"a/+/b" retained: NO device: d problem: &problem] == nil, "without wildcards");
  PASS([FLCommand publishText: @"x" toSuffix: @"a/#" retained: NO device: d problem: &problem] == nil, "of either kind");
  PASS([FLCommand publishText: @"x" toSuffix: @"/a" retained: NO device: d problem: &problem] == nil, "and no empty level");
  PASS([FLCommand publishText: @"x" toSuffix: @"a//b" retained: NO device: d problem: &problem] == nil, "anywhere");
  PASS([FLCommand publishText: @"x" toSuffix: @"status" retained: YES device: d problem: &problem] == nil,
       "the status is the device's own: writing it would fake or remove the device");
  {
    FLDevice *tv = [[[FLDevice alloc] initWithTopic: @"tv/den"] autorelease];

    [tv setMessage: Msg(@"tv/den/status", @"{\"state\":\"online\"}", YES) forSuffix: @"status"];
    PASS([FLCommand publishText: @"{}" toSuffix: @"state" retained: YES device: tv problem: &problem] == nil,
         "what a TV publishes about itself cannot be overwritten from here");
    PASS([FLCommand publishText: @"" toSuffix: @"config" retained: YES device: tv problem: &problem] == nil,
         "nor removed");
    c = [FLCommand publishText: @"all" toSuffix: @"set/blescan" retained: YES device: tv problem: &problem];
    PASS(c != nil && [c isRetained], "below set/ and cmd/ a TV takes free messages");
    PASS([FLCommand publishText: @"1" toSuffix: @"cmd/say-prefetch" retained: NO device: tv problem: &problem] != nil,
         "of both kinds");
  }
  PASS([FLCommand setVolume: 35 device: nil problem: &problem] == nil, "no device, no command");
  PASS([FLCommand goHomeOnDevice: nil] == nil, "also for the commands that cannot fail otherwise");
  c = [FLCommand setVolume: 35 device: d problem: &problem];
  PASS_EQUAL([c summaryForDevice: d], @"set/volume 35", "the summary names topic and payload");
  PASS_EQUAL([c plainDescriptionForDevice: d], @"Volume 35 %", "in words for the user it names what was asked for");
  {
    FLMessageOptions *o = [FLMessageOptions options];

    [o setMode: @"both"];
    [o setShowSeconds: [NSNumber numberWithInt: 30]];
    PASS_EQUAL([[FLCommand showMessage: @"Dinner is ready" options: o device: d problem: NULL] plainDescriptionForDevice: d],
               @"Message \"Dinner is ready\" (On screen and spoken, 30 s)", "a message is told with its text and options, not as JSON");
    PASS_EQUAL([[FLCommand showMessage: @"Hi" options: nil device: d problem: NULL] plainDescriptionForDevice: d],
               @"Message \"Hi\"", "without options only the text");
    PASS_EQUAL([[FLCommand clearMessageOnDevice: d] plainDescriptionForDevice: d], @"Clear message", "clearing in words");
    PASS_EQUAL([[FLCommand setScreenOn: NO device: d] plainDescriptionForDevice: d], @"Screen off", "the screen in words");
    PASS_EQUAL([[FLCommand publishText: @"1" toSuffix: @"cmd/home" retained: NO device: d problem: NULL] plainDescriptionForDevice: d],
               @"cmd/home 1", "a topic the user typed is told as typed");
  }

  [pool release];
  return 0;
}
