/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLCommand.h"
#import <GNUstepBase/GNUstep.h>

/* minitv's Speech.TEXT_MAX. */
static const NSUInteger FLSpeechTextLimit = 1000;

static NSString *
FLTrimmed(NSString *text)
{
  return [(text != nil ? text : (NSString *)@"")
           stringByTrimmingCharactersInSet: [NSCharacterSet whitespaceAndNewlineCharacterSet]];
}

static void
FLSetProblem(NSString **problem, NSString *text)
{
  if (problem != NULL)
    {
      *problem = text;
    }
}

/* For a line of status: no line breaks, and not the whole of a long text. */
static NSString *
FLOneLineOfText(NSString *text)
{
  NSString *line = [[text componentsSeparatedByString: @"\n"] componentsJoinedByString: @" "];

  return [line length] > 60 ? [[line substringToIndex: 60] stringByAppendingString: @"..."] : line;
}

/* minitv's own test for cmd/play: a scheme, "://", and no blank after it. */
static BOOL
FLLooksLikeAddress(NSString *text)
{
  NSRange mark = [text rangeOfString: @"://"];
  NSCharacterSet *letters = [NSCharacterSet characterSetWithCharactersInString:
    @"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"];
  NSCharacterSet *notScheme = [[NSCharacterSet characterSetWithCharactersInString:
    @"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+.-"] invertedSet];
  NSString *scheme;

  if (mark.location == NSNotFound || mark.location == 0 || NSMaxRange(mark) >= [text length])
    {
      return NO;
    }
  scheme = [text substringToIndex: mark.location];
  if (![letters characterIsMember: [scheme characterAtIndex: 0]]
      || [scheme rangeOfCharacterFromSet: notScheme].location != NSNotFound)
    {
      return NO;
    }
  return [text rangeOfCharacterFromSet: [NSCharacterSet whitespaceAndNewlineCharacterSet]].location == NSNotFound;
}

@implementation FLCommand

+ (FLCommand *)commandForDevice: (FLDevice *)device suffix: (NSString *)suffix text: (NSString *)text retained: (BOOL)retained
{
  FLCommand *command;
  NSData *payload = [text dataUsingEncoding: NSUTF8StringEncoding];

  if (device == nil || payload == nil)
    {
      /* Callers pass whatever is selected; without a device there is no topic to build. */
      return nil;
    }
  command = AUTORELEASE([FLCommand new]);
  command->_topic = [[NSString alloc] initWithFormat: @"%@/%@", [device topic], suffix];
  command->_payload = [payload copy];
  command->_retained = retained;
  return command;
}

/* A command of the TV app: never retained, because the device runs a retained command again when it starts. */
+ (FLCommand *)commandForDevice: (FLDevice *)device suffix: (NSString *)suffix text: (NSString *)text
{
  return [self commandForDevice: device suffix: suffix text: text retained: NO];
}

/* Sets what the command does in the user's words; returns the command, so that a builder ends with it. */
- (FLCommand *)described: (NSString *)words
{
  ASSIGNCOPY(_words, words);
  return self;
}

- (void)dealloc
{
  RELEASE(_topic);
  RELEASE(_payload);
  RELEASE(_words);
  [super dealloc];
}

- (NSString *)topic { return _topic; }
- (NSData *)payload { return _payload; }
- (BOOL)isRetained { return _retained; }

- (NSString *)plainDescriptionForDevice: (FLDevice *)device
{
  /* A publish to a topic the user typed has no words of ours; what they typed is what they know it by. */
  return _words != nil ? _words : [self summaryForDevice: device];
}

- (NSString *)summaryForDevice: (FLDevice *)device
{
  NSString *suffix = [_topic substringFromIndex: [[device topic] length] + 1];
  NSString *text = AUTORELEASE([[NSString alloc] initWithData: _payload encoding: NSUTF8StringEncoding]);

  if ([text length] > 80)
    {
      text = [[text substringToIndex: 80] stringByAppendingString: @"..."];
    }
  text = [[text componentsSeparatedByString: @"\n"] componentsJoinedByString: @" "];
  return [text length] > 0 ? [NSString stringWithFormat: @"%@ %@", suffix, text] : suffix;
}

+ (FLCommand *)setChannel: (NSString *)nameOrNumber device: (FLDevice *)device problem: (NSString **)problem
{
  NSString *text = FLTrimmed(nameOrNumber);

  if ([text length] == 0)
    {
      FLSetProblem(problem, _(@"Choose a channel."));
      return nil;
    }
  return [[self commandForDevice: device suffix: @"set/channel" text: text] described: [NSString stringWithFormat: _(@"Channel %@"), text]];
}

+ (FLCommand *)setVolume: (NSInteger)percent device: (FLDevice *)device problem: (NSString **)problem
{
  if (percent < 0 || percent > 100)
    {
      FLSetProblem(problem, _(@"The volume is a number from 0 to 100."));
      return nil;
    }
  return [[self commandForDevice: device suffix: @"set/volume" text: [NSString stringWithFormat: @"%d", (int)percent]] described: [NSString stringWithFormat: _(@"Volume %d %%"), (int)percent]];
}

+ (FLCommand *)play: (NSString *)address device: (FLDevice *)device problem: (NSString **)problem
{
  NSString *text = FLTrimmed(address);

  if (!FLLooksLikeAddress(text))
    {
      FLSetProblem(problem, _(@"Enter a complete address, like https://example.org/video."));
      return nil;
    }
  return [[self commandForDevice: device suffix: @"cmd/play" text: text] described: [NSString stringWithFormat: _(@"Play %@"), text]];
}

+ (FLCommand *)goHomeOnDevice: (FLDevice *)device
{
  return [[self commandForDevice: device suffix: @"cmd/home" text: @""] described: _(@"Go to TV")];
}

+ (FLCommand *)radioStationWithID: (NSString *)identifier name: (NSString *)name device: (FLDevice *)device
{
  if ([identifier length] == 0)
    {
      /* An empty cmd/radio means "to the radio", which is not what was asked for. */
      return nil;
    }
  return [[self commandForDevice: device suffix: @"cmd/radio" text: identifier]
           described: [NSString stringWithFormat: _(@"Radio station %@"), name]];
}

+ (FLCommand *)turnOn: (BOOL)on device: (FLDevice *)device
{
  return [[self commandForDevice: device suffix: on ? @"cmd/on" : @"cmd/off" text: @""]
           described: on ? _(@"Turn on") : _(@"Turn off")];
}

+ (FLCommand *)showMessage: (NSString *)text device: (FLDevice *)device problem: (NSString **)problem
{
  NSString *trimmed = FLTrimmed(text);

  if ([trimmed length] == 0)
    {
      FLSetProblem(problem, _(@"Enter a message."));
      return nil;
    }
  if ([trimmed hasPrefix: @"{"])
    {
      id json = nil;

      NS_DURING
        {
          json = [NSJSONSerialization JSONObjectWithData: [trimmed dataUsingEncoding: NSUTF8StringEncoding]
                                                 options: 0
                                                   error: NULL];
        }
      NS_HANDLER
        {
          json = nil;
        }
      NS_ENDHANDLER
      if (![json isKindOfClass: [NSDictionary class]])
        {
          FLSetProblem(problem, _(@"A message that starts with { must be a complete JSON object."));
          return nil;
        }
    }
  return [[self commandForDevice: device suffix: @"cmd/message" text: trimmed] described: [NSString stringWithFormat: _(@"Message \"%@\""), FLOneLineOfText(trimmed)]];
}

/* The text with the options as the JSON object the device takes, or nil when none of them is set. */
+ (NSString *)objectWithText: (NSString *)text options: (FLMessageOptions *)options
{
  NSMutableDictionary *object = [NSMutableDictionary dictionaryWithDictionary: [options dictionary]];
  NSData *data;

  if ([object count] == 0)
    {
      return nil;
    }
  [object setObject: text forKey: @"text"];
  data = [NSJSONSerialization dataWithJSONObject: object options: 0 error: NULL];
  return AUTORELEASE([[NSString alloc] initWithData: data encoding: NSUTF8StringEncoding]);
}

+ (FLCommand *)showMessage: (NSString *)text
                   options: (FLMessageOptions *)options
                    device: (FLDevice *)device
                   problem: (NSString **)problem
{
  NSString *trimmed = FLTrimmed(text);
  NSString *object;

  if ([options validationProblem] != nil)
    {
      FLSetProblem(problem, [options validationProblem]);
      return nil;
    }
  /* The device refuses a longer text to speak; one that is only shown has no such limit. */
  if ([options mode] != nil && ![[options mode] isEqualToString: @"text"] && [trimmed length] > FLSpeechTextLimit)
    {
      FLSetProblem(problem, _(@"A text to speak can have 1000 characters at most."));
      return nil;
    }
  object = [self objectWithText: trimmed options: options];
  if (object == nil)
    {
      return [self showMessage: text device: device problem: problem];
    }
  if ([trimmed length] == 0)
    {
      FLSetProblem(problem, _(@"Enter a message."));
      return nil;
    }
  return [[self commandForDevice: device suffix: @"cmd/message" text: object] described: [NSString stringWithFormat: _(@"Message \"%@\" (%@)"), FLOneLineOfText(trimmed), [options summary]]];
}

+ (FLCommand *)clearMessageOnDevice: (FLDevice *)device
{
  return [[self commandForDevice: device suffix: @"cmd/message" text: @""] described: _(@"Clear message")];
}

+ (FLCommand *)videoCall: (NSString *)room device: (FLDevice *)device problem: (NSString **)problem
{
  NSString *text = FLTrimmed(room);

  if ([text length] == 0 || [[text lowercaseString] isEqualToString: @"hangup"])
    {
      FLSetProblem(problem, _(@"Enter the room of the video call."));
      return nil;
    }
  return [[self commandForDevice: device suffix: @"cmd/jitsi" text: text] described: [NSString stringWithFormat: _(@"Join video call %@"), text]];
}

+ (FLCommand *)endVideoCallOnDevice: (FLDevice *)device
{
  return [[self commandForDevice: device suffix: @"cmd/jitsi" text: @"hangup"] described: _(@"Leave video call")];
}

+ (FLCommand *)call: (NSString *)contact device: (FLDevice *)device problem: (NSString **)problem
{
  NSString *text = FLTrimmed(contact);

  if ([text length] == 0 || [[text lowercaseString] isEqualToString: @"hangup"])
    {
      FLSetProblem(problem, _(@"Enter whom to call."));
      return nil;
    }
  return [[self commandForDevice: device suffix: @"cmd/call" text: text] described: [NSString stringWithFormat: _(@"Call %@"), text]];
}

+ (FLCommand *)commandWithTopic: (NSString *)topic JSONObject: (NSDictionary *)object
{
  FLCommand *command;
  NSData *payload = object != nil ? [NSJSONSerialization dataWithJSONObject: object options: 0 error: NULL] : (NSData *)nil;

  if (topic == nil || payload == nil)
    {
      return nil;
    }
  command = AUTORELEASE([FLCommand new]);
  command->_topic = [topic copy];
  command->_payload = [payload copy];
  return command;
}

+ (FLCommand *)callOffer: (NSDictionary *)offer toCallTopic: (NSString *)callTopic
{
  return [[self commandWithTopic: [callTopic stringByAppendingString: @"/offer"] JSONObject: offer]
           described: _(@"Call from this computer")];
}

+ (FLCommand *)endCallWithID: (NSString *)identifier callTopic: (NSString *)callTopic
{
  return [[self commandWithTopic: [NSString stringWithFormat: @"%@/bye/%@", callTopic, identifier]
                      JSONObject: [NSDictionary dictionary]]
           described: _(@"End the call from this computer")];
}

+ (FLCommand *)hangUpOnDevice: (FLDevice *)device
{
  return [[self commandForDevice: device suffix: @"cmd/call" text: @"hangup"] described: _(@"Hang up")];
}

+ (FLCommand *)setScreenOn: (BOOL)on device: (FLDevice *)device
{
  return [[self commandForDevice: device suffix: @"cmd/screen" text: on ? @"on" : @"off"] described: (on ? _(@"Screen on") : _(@"Screen off"))];
}

+ (FLCommand *)reloadPlaylistOnDevice: (FLDevice *)device
{
  return [[self commandForDevice: device suffix: @"cmd/reload-playlist" text: @""] described: _(@"Reload playlist")];
}

+ (FLCommand *)shell: (NSString *)command device: (FLDevice *)device problem: (NSString **)problem
{
  NSString *text = FLTrimmed(command);

  if ([text length] == 0)
    {
      FLSetProblem(problem, _(@"Enter a command."));
      return nil;
    }
  return [[self commandForDevice: device suffix: @"cmd/shell" text: text] described: [NSString stringWithFormat: _(@"Run %@"), FLOneLineOfText(text)]];
}

+ (FLCommand *)setSetting: (NSString *)key value: (id)value device: (FLDevice *)device problem: (NSString **)problem
{
  NSCharacterSet *notKey = [[NSCharacterSet characterSetWithCharactersInString:
    @"abcdefghijklmnopqrstuvwxyz0123456789_-"] invertedSet];
  NSString *text;

  if ([key length] == 0 || [key rangeOfCharacterFromSet: notKey].location != NSNotFound)
    {
      FLSetProblem(problem, _(@"This setting cannot be changed from here."));
      return nil;
    }
  if ([value isKindOfClass: [NSArray class]] || [value isKindOfClass: [NSDictionary class]])
    {
      NSData *data = [NSJSONSerialization dataWithJSONObject: value options: 0 error: NULL];

      text = AUTORELEASE([[NSString alloc] initWithData: data encoding: NSUTF8StringEncoding]);
    }
  else if (FLIsBoolean(value))
    {
      text = [value boolValue] ? @"on" : @"off";
    }
  else
    {
      text = FLStringFromJSONScalar(value);
    }
  if (text == nil)
    {
      FLSetProblem(problem, _(@"This value cannot be sent."));
      return nil;
    }
  /* A schedule as JSON says nothing in the one line there is for it. */
  if ([key isEqualToString: @"schedule"] && [value isKindOfClass: [NSArray class]])
    {
      return [[self commandForDevice: device suffix: @"set/schedule" text: text]
               described: [NSString stringWithFormat: _(@"Schedule: %d messages"), (int)[value count]]];
    }
  return [[self commandForDevice: device suffix: [@"set/" stringByAppendingString: key] text: text] described: [NSString stringWithFormat: _(@"Setting %@: %@"), key, FLOneLineOfText(text)]];
}

+ (FLCommand *)setPlaylist: (NSString *)text device: (FLDevice *)device problem: (NSString **)problem
{
  if ([FLTrimmed(text) length] == 0)
    {
      FLSetProblem(problem, _(@"The playlist is empty."));
      return nil;
    }
  return [[self commandForDevice: device suffix: @"set/playlist" text: text] described: _(@"New playlist")];
}

+ (NSArray *)powerActions
{
  return [NSArray arrayWithObjects: @"standby", @"wake", @"deep-standby", @"power-off", @"reboot", nil];
}

+ (FLCommand *)power: (NSString *)action device: (FLDevice *)device problem: (NSString **)problem
{
  if (![[self powerActions] containsObject: action])
    {
      FLSetProblem(problem, _(@"This power action is not known."));
      return nil;
    }
  return [[self commandForDevice: device suffix: [@"cmd/" stringByAppendingString: action] text: @""] described: [NSString stringWithFormat: _(@"Power: %@"), action]];
}

+ (FLCommand *)publishText: (NSString *)text
                  toSuffix: (NSString *)suffix
                  retained: (BOOL)retained
                    device: (FLDevice *)device
                   problem: (NSString **)problem
{
  NSString *topic = FLTrimmed(suffix);
  NSArray *levels = [topic componentsSeparatedByString: @"/"];

  if ([topic length] == 0 || [levels containsObject: @""])
    {
      FLSetProblem(problem, _(@"Enter the topic below the device, like cmd/reboot."));
      return nil;
    }
  if ([topic rangeOfCharacterFromSet: [NSCharacterSet characterSetWithCharactersInString: @"+#"]].location != NSNotFound)
    {
      FLSetProblem(problem, _(@"A topic to publish to cannot contain + or #."));
      return nil;
    }
  if ([topic isEqualToString: @"status"])
    {
      FLSetProblem(problem, _(@"The status belongs to the device and cannot be written from here."));
      return nil;
    }
  if ([device kind] == FLDeviceKindTelevision && ![topic hasPrefix: @"set/"] && ![topic hasPrefix: @"cmd/"])
    {
      /* Everything else below a TV's topic is published by the TV (state, config, playlist, ...) or by its
         helpers: a message there would fake what the device reports, or remove it. */
      FLSetProblem(problem, _(@"A TV takes messages only below set/ and cmd/."));
      return nil;
    }
  return [self commandForDevice: device suffix: topic text: (text != nil ? text : (NSString *)@"") retained: retained];
}

@end
