/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLDevice.h"
#import "FLSchedule.h"
#import <GNUstepBase/GNUstep.h>
#import <time.h>
#import <stdio.h>

const NSTimeInterval FLDeviceStaleInterval = 150.0;

static const NSUInteger FLActivityLimit = 500;
static const NSUInteger FLDataValueLimit = 300;

@implementation FLActivityEntry

+ (FLActivityEntry *)entryWithDate: (NSDate *)date text: (NSString *)text problem: (BOOL)problem
{
  FLActivityEntry *entry = AUTORELEASE([FLActivityEntry new]);

  entry->_date = RETAIN(date);
  entry->_text = [text copy];
  entry->_problem = problem;
  return entry;
}

- (void)dealloc
{
  RELEASE(_date);
  RELEASE(_text);
  [super dealloc];
}

- (NSDate *)date { return _date; }
- (NSString *)text { return _text; }
- (BOOL)isProblem { return _problem; }

@end

/* minitv's timestamps: ISO 8601 in UTC, to the second. */
static NSDate *
FLDateFromISO(id value)
{
  struct tm tm;
  int y, mo, d, h, mi, s;

  if (![value isKindOfClass: [NSString class]]
      || sscanf([value UTF8String], "%d-%d-%dT%d:%d:%d", &y, &mo, &d, &h, &mi, &s) != 6)
    {
      return nil;
    }
  memset(&tm, 0, sizeof(tm));
  tm.tm_year = y - 1900;
  tm.tm_mon = mo - 1;
  tm.tm_mday = d;
  tm.tm_hour = h;
  tm.tm_min = mi;
  tm.tm_sec = s;
  return [NSDate dateWithTimeIntervalSince1970: (NSTimeInterval)timegm(&tm)];
}

static NSString *
FLOneLine(NSString *text, NSUInteger limit)
{
  NSMutableString *line = [NSMutableString stringWithString: text];

  [line replaceOccurrencesOfString: @"\r" withString: @"" options: 0 range: NSMakeRange(0, [line length])];
  [line replaceOccurrencesOfString: @"\n" withString: @" " options: 0 range: NSMakeRange(0, [line length])];
  if ([line length] > limit)
    {
      return [[line substringToIndex: limit] stringByAppendingString: @"..."];
    }
  return line;
}

@implementation FLDevice

- (id)initWithTopic: (NSString *)topic
{
  self = [super init];
  if (self != nil)
    {
      _topic = [topic copy];
      _messages = [NSMutableDictionary new];
      _activity = [NSMutableArray new];
    }
  return self;
}

- (void)dealloc
{
  RELEASE(_topic);
  RELEASE(_messages);
  RELEASE(_activity);
  RELEASE(_lastResult);
  [super dealloc];
}

- (NSString *)topic { return _topic; }

- (void)setMessage: (FLMessage *)message forSuffix: (NSString *)suffix
{
  if (message == nil)
    {
      [_messages removeObjectForKey: suffix];
    }
  else
    {
      [_messages setObject: message forKey: suffix];
    }
}

- (void)removeAllMessages
{
  [_messages removeAllObjects];
}

- (FLMessage *)messageForSuffix: (NSString *)suffix
{
  return [_messages objectForKey: suffix];
}

- (NSArray *)suffixes
{
  return [[_messages allKeys] sortedArrayUsingSelector: @selector(compare:)];
}

- (NSDictionary *)status
{
  return [[_messages objectForKey: @"status"] JSONDictionary];
}

- (NSDictionary *)state
{
  return [[_messages objectForKey: @"state"] JSONDictionary];
}

- (FLDeviceKind)kind
{
  NSDictionary *status = [self status];

  if ([[status objectForKey: @"state"] isKindOfClass: [NSString class]])
    {
      return FLDeviceKindTelevision;
    }
  if ([[status objectForKey: @"online"] isKindOfClass: [NSNumber class]])
    {
      return FLDeviceKindCall;
    }
  return FLDeviceKindGeneric;
}

- (NSString *)displayName
{
  id name = [[self settings] objectForKey: @"device_name"];

  if (![name isKindOfClass: [NSString class]] || [name length] == 0)
    {
      name = [[self status] objectForKey: @"name"];
    }
  if (![name isKindOfClass: [NSString class]] || [name length] == 0)
    {
      name = [_topic lastPathComponent];
    }
  return name;
}

/* When the device last reported. A state that arrived while we listened is timed by this computer's clock,
   so that a wrong clock on the device does not make it look dead. A retained one can be days old, and only
   the device's own time (in its telemetry) can tell. */
- (NSDate *)lastReportDate
{
  FLMessage *state = [_messages objectForKey: @"state"];
  FLMessage *telemetry = [_messages objectForKey: @"telemetry"];
  NSDate *told = FLDateFromISO([[telemetry JSONDictionary] objectForKey: @"time"]);

  if (state != nil && ![state isRetained])
    {
      return [state date];
    }
  if (told != nil)
    {
      return told;
    }
  if (state != nil)
    {
      return [state date];
    }
  return [[_messages objectForKey: @"status"] date];
}

/* A last will can overtake the "online" of the connection that replaced it: the broker sends the will of a
   connection that died without a goodbye only when its keep-alive runs out, and nothing sets the status
   right afterwards. A report that came in live after such a status proves that the device is there. */
- (BOOL)statusIsStale
{
  FLMessage *status = [_messages objectForKey: @"status"];
  FLMessage *state = [_messages objectForKey: @"state"];

  return [[[self status] objectForKey: @"state"] isEqual: @"offline"]
    && state != nil && ![state isRetained]
    && [[state date] compare: [status date]] == NSOrderedDescending;
}

- (FLAvailability)callAvailability
{
  id online = [[[_messages objectForKey: @"call/status"] JSONDictionary] objectForKey: @"online"];

  if (![online isKindOfClass: [NSNumber class]])
    {
      return FLAvailabilityUnknown;
    }
  return [online boolValue] ? FLAvailabilityOnline : FLAvailabilityOffline;
}

- (NSString *)reachableCallTopic
{
  if ([self callAvailability] == FLAvailabilityOnline)
    {
      return [_topic stringByAppendingString: @"/call"];
    }
  if ([self kind] == FLDeviceKindCall && [[[self status] objectForKey: @"online"] boolValue])
    {
      return _topic;
    }
  return nil;
}

- (FLAvailability)availabilityAtDate: (NSDate *)now
{
  NSDictionary *status = [self status];

  switch ([self kind])
    {
      case FLDeviceKindTelevision:
        {
          NSString *state = [status objectForKey: @"state"];

          if ([state isEqualToString: @"offline"] && ![self statusIsStale])
            {
              return FLAvailabilityOffline;
            }
          if (![state isEqualToString: @"online"] && ![self statusIsStale])
            {
              return FLAvailabilityUnknown;
            }
          if ([now timeIntervalSinceDate: [self lastReportDate]] > FLDeviceStaleInterval)
            {
              return FLAvailabilityStale;
            }
          return FLAvailabilityOnline;
        }
      case FLDeviceKindCall:
        return [[status objectForKey: @"online"] boolValue] ? FLAvailabilityOnline : FLAvailabilityOffline;
      default:
        return FLAvailabilityUnknown;
    }
}

- (NSString *)summaryAtDate: (NSDate *)now
{
  FLAvailability availability = [self availabilityAtDate: now];

  if ([self kind] == FLDeviceKindGeneric)
    {
      return FLOneLine([[_messages objectForKey: @"status"] text], 80);
    }
  if (availability == FLAvailabilityOffline)
    {
      id reason = [[self status] objectForKey: @"reason"];

      if ([reason isKindOfClass: [NSString class]] && [reason length] > 0)
        {
          return [NSString stringWithFormat: _(@"Offline - %@"), reason];
        }
      return _(@"Offline");
    }
  if (availability == FLAvailabilityStale)
    {
      int minutes = (int)([now timeIntervalSinceDate: [self lastReportDate]] / 60.0);

      if (minutes >= 120)
        {
          return [NSString stringWithFormat: _(@"No update for %d h"), minutes / 60];
        }
      return [NSString stringWithFormat: _(@"No update for %d min"), minutes];
    }
  if ([self kind] == FLDeviceKindCall)
    {
      return _(@"Ready for calls");
    }
  if (availability == FLAvailabilityOnline)
    {
      NSDictionary *state = [self state];
      NSString *channel = [self currentChannel];

      if ([[state objectForKey: @"power"] isEqual: @"standby"] || [[state objectForKey: @"screen"] isEqual: @"standby"])
        {
          return _(@"Standby");
        }
      if ([[state objectForKey: @"call"] isKindOfClass: [NSNumber class]] && [[state objectForKey: @"call"] boolValue])
        {
          return _(@"In a video call");
        }
      if ([channel length] > 0)
        {
          id station = [state objectForKey: @"station"];

          if ([self isOnRadio] && [station isKindOfClass: [NSString class]] && [station length] > 0)
            {
              return [NSString stringWithFormat: @"%@ - %@", channel, station];
            }
          return channel;
        }
      return _(@"On");
    }
  return @"";
}

- (BOOL)statusFlag: (NSString *)key
{
  id value = [[self status] objectForKey: key];

  /* The flags come with the "online" status. A device that is there behind a stale "offline" never got to
     say them, so nothing is ruled out here; it refuses what it cannot do. */
  if ([self statusIsStale])
    {
      return YES;
    }
  return [value isKindOfClass: [NSNumber class]] && [value boolValue];
}

- (BOOL)supportsPlay { return [self statusFlag: @"url"]; }
- (BOOL)supportsShell { return [self statusFlag: @"shell"]; }
- (BOOL)supportsVideoCall { return [self statusFlag: @"jitsi"]; }
- (BOOL)supportsSpeech { return [self statusFlag: @"speech"]; }
- (void)noteResult: (FLMessage *)message
{
  ASSIGN(_lastResult, message);
}

- (NSArray *)schedule
{
  id schedule = [[self settings] objectForKey: @"schedule"];

  return [schedule isKindOfClass: [NSArray class]] ? schedule : (id)nil;
}

- (NSDictionary *)resultOfCommand: (NSString *)command after: (NSDate *)date
{
  FLMessage *message = _lastResult;
  id result = [message JSONValue];

  if ([result isKindOfClass: [NSDictionary class]] && [[result objectForKey: @"command"] isEqual: command]
      && [[message date] compare: date] != NSOrderedAscending)
    {
      return result;
    }
  return nil;
}

- (BOOL)supportsPowerButton { return [self statusFlag: @"off"]; }

- (NSArray *)scheduleActions
{
  id list = [[self status] objectForKey: @"schedule_actions"];
  NSMutableArray *actions = [NSMutableArray array];
  NSUInteger i;

  /* Unlike the flags, a stale status rules these out: an entry the device cannot run is refused together
     with the whole list it comes in. */
  if (![list isKindOfClass: [NSArray class]])
    {
      return actions;
    }
  for (i = 0; i < [list count]; i++)
    {
      if ([[list objectAtIndex: i] isKindOfClass: [NSString class]])
        {
          [actions addObject: [list objectAtIndex: i]];
        }
    }
  return actions;
}

- (BOOL)supportsScheduleAction: (NSString *)action
{
  return [action isEqualToString: FLScheduleActionMessage] || [[self scheduleActions] containsObject: action];
}

- (BOOL)isTurnedOn
{
  return ![[[self state] objectForKey: @"power"] isEqual: @"standby"];
}

- (NSArray *)radioStations
{
  id list = [[_messages objectForKey: @"radio/stations"] JSONValue];
  NSMutableArray *stations = [NSMutableArray array];
  NSUInteger i;

  if (![list isKindOfClass: [NSArray class]])
    {
      return nil;
    }
  for (i = 0; i < [list count]; i++)
    {
      id entry = [list objectAtIndex: i];

      if ([entry isKindOfClass: [NSDictionary class]]
          && [[entry objectForKey: @"id"] isKindOfClass: [NSString class]] && [[entry objectForKey: @"id"] length] > 0
          && [[entry objectForKey: @"name"] isKindOfClass: [NSString class]])
        {
          [stations addObject: entry];
        }
    }
  return stations;
}

/* By the address, not the name: a playlist can call its radio channel anything. */
- (BOOL)isOnRadio
{
  id list = [[_messages objectForKey: @"channels"] JSONValue];
  NSString *channel = [self currentChannel];
  NSUInteger i;

  if (![list isKindOfClass: [NSArray class]] || [channel length] == 0)
    {
      return NO;
    }
  for (i = 0; i < [list count]; i++)
    {
      id entry = [list objectAtIndex: i];

      if ([entry isKindOfClass: [NSDictionary class]] && [[entry objectForKey: @"name"] isEqual: channel]
          && [[entry objectForKey: @"url"] isEqual: @"radio:"])
        {
          return YES;
        }
    }
  return NO;
}

- (NSString *)currentStationID
{
  id station = [[self state] objectForKey: @"station_id"];

  return [station isKindOfClass: [NSString class]] ? station : (id)@"";
}
- (BOOL)hasPlaylist { return [_messages objectForKey: @"playlist"] != nil; }

- (NSDictionary *)settings
{
  return [[_messages objectForKey: @"config"] JSONDictionary];
}

- (NSArray *)channelNames
{
  id list = [[_messages objectForKey: @"channels"] JSONValue];
  NSMutableArray *names = [NSMutableArray array];
  NSUInteger i;

  if (![list isKindOfClass: [NSArray class]])
    {
      return names;
    }
  for (i = 0; i < [list count]; i++)
    {
      id entry = [list objectAtIndex: i];
      id name = [entry isKindOfClass: [NSDictionary class]] ? [entry objectForKey: @"name"] : nil;

      if ([name isKindOfClass: [NSString class]] && [name length] > 0)
        {
          [names addObject: name];
        }
    }
  return names;
}

- (NSString *)currentChannel
{
  id channel = [[self state] objectForKey: @"channel"];

  return [channel isKindOfClass: [NSString class]] ? channel : (id)@"";
}

- (NSInteger)volume
{
  id volume = [[self state] objectForKey: @"volume"];

  return [volume isKindOfClass: [NSNumber class]] ? [volume integerValue] : -1;
}

- (id)stateValueForKey: (NSString *)key
{
  return [[self state] objectForKey: key];
}

- (NSArray *)dataRows
{
  NSMutableArray *rows = [NSMutableArray array];
  NSArray *suffixes = [self suffixes];
  NSUInteger i, j;

  for (i = 0; i < [suffixes count]; i++)
    {
      NSString *suffix = [suffixes objectAtIndex: i];
      FLMessage *message = [_messages objectForKey: suffix];
      id value = [message JSONValue];

      if (value == nil)
        {
          [rows addObject: [NSDictionary dictionaryWithObjectsAndKeys: suffix, @"topic", @"", @"key",
                                         FLOneLine([message text], FLDataValueLimit), @"value", nil]];
          continue;
        }
      value = FLFlattenedJSON(value);
      for (j = 0; j < [value count]; j++)
        {
          NSArray *pair = [value objectAtIndex: j];

          [rows addObject: [NSDictionary dictionaryWithObjectsAndKeys: suffix, @"topic",
                                         [pair objectAtIndex: 0], @"key",
                                         FLOneLine([pair objectAtIndex: 1], FLDataValueLimit), @"value", nil]];
        }
    }
  return rows;
}

- (NSString *)description
{
  /* What accessibility and UI test tools read for a row of the device list. */
  return [NSString stringWithFormat: @"%@ (%@)", [self displayName], _topic];
}

- (NSArray *)activity
{
  return _activity;
}

- (NSString *)screenDescription
{
  NSDictionary *state = [self state];
  id display = [state objectForKey: @"display"];
  id screen = [state objectForKey: @"screen"];
  NSString *lit, *picture;

  if ([[state objectForKey: @"power"] isEqual: @"standby"] || [screen isEqual: @"standby"])
    {
      return _(@"Standby");
    }
  if (![display isKindOfClass: [NSString class]])
    {
      return @"";
    }
  lit = [display isEqual: @"on"] ? _(@"On") : _(@"Off");
  if (![screen isKindOfClass: [NSString class]] || [screen isEqual: @"ok"] || [screen length] == 0)
    {
      return lit;
    }
  /* The kinds the TV app reports (MainActivity report()); a new one is shown as the device names it. */
  picture = [[NSDictionary dictionaryWithObjectsAndKeys:
    _(@"HDMI input"), @"hdmi",
    _(@"tuner"), @"tuner",
    _(@"tuner not found"), @"tuner-not-found",
    _(@"radio, no picture"), @"radio",
    _(@"waiting for the picture"), @"no-picture-yet",
    _(@"no picture"), @"red-no-picture",
    _(@"no internet connection"), @"yellow-no-internet", nil] objectForKey: screen];
  return [NSString stringWithFormat: @"%@ - %@", lit, picture != nil ? picture : (NSString *)screen];
}

- (NSUInteger)activitySerial
{
  return _activitySerial;
}

- (void)addActivity: (NSString *)text problem: (BOOL)problem date: (NSDate *)date
{
  _activitySerial++;
  [_activity addObject: [FLActivityEntry entryWithDate: date text: text problem: problem]];
  if ([_activity count] > FLActivityLimit)
    {
      [_activity removeObjectAtIndex: 0];
    }
}

@end
