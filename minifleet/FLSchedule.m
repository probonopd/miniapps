/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLSchedule.h"
#import "FLMessageOptions.h"
#import <GNUstepBase/GNUstep.h>

const NSUInteger FLScheduleMaxEntries = 20;
const NSUInteger FLScheduleMaxTextLength = 500;
const int FLScheduleMaxEvery = 1440;
const int FLScheduleMaxMinutes = 1440;

NSString * const FLScheduleActionMessage = @"message";
NSString * const FLScheduleActionRadio = @"radio";
NSString * const FLScheduleActionOff = @"off";

static const int FLMinutesOfDay = 1440;

static void
FLScheduleSetProblem(NSString **problem, NSString *text)
{
  if (problem != NULL)
    {
      *problem = text;
    }
}

@implementation FLScheduleEntry

+ (FLScheduleEntry *)entry
{
  return [self entryWithDictionary: [NSDictionary dictionaryWithObjectsAndKeys: @"", @"text", @"09:00", @"from",
                                                  @"09:01", @"to", [NSNumber numberWithInt: 60], @"every", nil]];
}

+ (FLScheduleEntry *)entryWithDictionary: (NSDictionary *)dictionary
{
  FLScheduleEntry *entry = AUTORELEASE([self new]);

  [entry->_values setDictionary: dictionary];
  return entry;
}

+ (int)minuteOfTimeText: (NSString *)text
{
  NSString *trimmed = [text stringByTrimmingCharactersInSet: [NSCharacterSet whitespaceCharacterSet]];
  NSArray *parts = [[trimmed stringByReplacingOccurrencesOfString: @"." withString: @":"] componentsSeparatedByString: @":"];
  NSCharacterSet *notDigits = [[NSCharacterSet characterSetWithCharactersInString: @"0123456789"] invertedSet];
  NSString *hour = [parts objectAtIndex: 0];
  NSString *minute = [parts count] > 1 ? [parts objectAtIndex: 1] : (NSString *)@"00";

  if ([parts count] > 2 || [hour length] < 1 || [hour length] > 2 || [minute length] != 2
      || [hour rangeOfCharacterFromSet: notDigits].location != NSNotFound
      || [minute rangeOfCharacterFromSet: notDigits].location != NSNotFound
      || [hour intValue] > 23 || [minute intValue] > 59)
    {
      return -1;
    }
  return [hour intValue] * 60 + [minute intValue];
}

+ (NSString *)timeTextOfMinute: (int)minute
{
  return [NSString stringWithFormat: @"%02d:%02d", minute / 60, minute % 60];
}

- (id)init
{
  self = [super init];
  if (self != nil)
    {
      _values = [NSMutableDictionary new];
    }
  return self;
}

- (void)dealloc
{
  RELEASE(_values);
  [super dealloc];
}

- (id)copyWithZone: (NSZone *)zone
{
  return RETAIN([FLScheduleEntry entryWithDictionary: _values]);
}

- (NSDictionary *)dictionary
{
  return [NSDictionary dictionaryWithDictionary: _values];
}

- (NSString *)stringForKey: (NSString *)key
{
  id value = [_values objectForKey: key];

  return [value isKindOfClass: [NSString class]] ? value : (id)nil;
}

- (NSString *)identifier
{
  return [[self stringForKey: @"id"] length] > 0 ? [self stringForKey: @"id"] : (NSString *)nil;
}

- (void)setIdentifier: (NSString *)identifier
{
  [_values setObject: identifier forKey: @"id"];
}

- (NSString *)text
{
  return [self stringForKey: @"text"] != nil ? [self stringForKey: @"text"] : (NSString *)@"";
}

- (void)setText: (NSString *)text
{
  [_values setObject: text forKey: @"text"];
}

- (NSString *)action
{
  id action = [_values objectForKey: @"action"];

  if (action == nil)
    {
      return FLScheduleActionMessage;
    }
  /* Something that is no name is no action this app knows; it is shown as what it says. */
  return [action isKindOfClass: [NSString class]] ? action : [action description];
}

- (void)setAction: (NSString *)action
{
  if ([action isEqualToString: [self action]])
    {
      return;
    }
  [_values removeObjectsForKeys: [NSArray arrayWithObjects: @"action", @"text", @"mode", @"show_seconds", @"repeat",
                                          @"pause", @"speak", @"station", @"station_name", @"minutes", nil]];
  if ([action isEqualToString: FLScheduleActionMessage])
    {
      [_values setObject: @"" forKey: @"text"];
    }
  else
    {
      [_values setObject: action forKey: @"action"];
    }
}

- (BOOL)isMessage
{
  return [[self action] isEqualToString: FLScheduleActionMessage];
}

- (BOOL)hasKnownAction
{
  return [self isMessage] || [[self action] isEqualToString: FLScheduleActionRadio]
    || [[self action] isEqualToString: FLScheduleActionOff];
}

- (NSString *)stationID
{
  return [[self stringForKey: @"station"] length] > 0 ? [self stringForKey: @"station"] : (NSString *)nil;
}

- (NSString *)stationName
{
  return [[self stringForKey: @"station_name"] length] > 0 ? [self stringForKey: @"station_name"] : [self stationID];
}

- (void)setStationID: (NSString *)identifier name: (NSString *)name
{
  [_values setObject: identifier forKey: @"station"];
  [_values setObject: name forKey: @"station_name"];
}

- (int)minutes
{
  id minutes = [_values objectForKey: @"minutes"];

  return [minutes isKindOfClass: [NSNumber class]] ? [minutes intValue] : 0;
}

- (void)setMinutes: (int)minutes
{
  [_values setObject: [NSNumber numberWithInt: minutes] forKey: @"minutes"];
}

- (NSString *)whatSummary
{
  NSString *action = [self action];
  NSString *station;

  if ([self isMessage])
    {
      return [self text];
    }
  if ([action isEqualToString: FLScheduleActionOff])
    {
      return _(@"Turn off");
    }
  if (![action isEqualToString: FLScheduleActionRadio])
    {
      return [NSString stringWithFormat: _(@"%@ (this app cannot edit it)"), action];
    }
  station = [self stationName] != nil ? [self stationName] : (NSString *)_(@"no station");
  if ([self minutes] == 1)
    {
      return [NSString stringWithFormat: _(@"Radio: %@ for 1 minute, then off"), station];
    }
  return [NSString stringWithFormat: _(@"Radio: %@ for %d minutes, then off"), station, [self minutes]];
}

- (BOOL)isEnabled
{
  id enabled = [_values objectForKey: @"enabled"];

  return ![enabled isKindOfClass: [NSNumber class]] || [enabled boolValue];
}

- (void)setEnabled: (BOOL)enabled
{
  [_values setObject: [NSNumber numberWithBool: enabled] forKey: @"enabled"];
}

- (int)minuteForKey: (NSString *)key
{
  NSString *text = [self stringForKey: key];

  /* The device takes HH:mm only; the hour alone, which a person may type, is not what it keeps. */
  if (text == nil || [text rangeOfString: @":"].location == NSNotFound)
    {
      return -1;
    }
  return [FLScheduleEntry minuteOfTimeText: text];
}

- (int)fromMinute
{
  return [self minuteForKey: @"from"];
}

- (void)setFromMinute: (int)minute
{
  [_values setObject: [FLScheduleEntry timeTextOfMinute: minute] forKey: @"from"];
}

- (int)lastMinute
{
  int to = [self minuteForKey: @"to"];

  return to < 0 ? -1 : (to + FLMinutesOfDay - 1) % FLMinutesOfDay;
}

- (void)setLastMinute: (int)minute
{
  [_values setObject: [FLScheduleEntry timeTextOfMinute: (minute + 1) % FLMinutesOfDay] forKey: @"to"];
}

- (int)every
{
  id every = [_values objectForKey: @"every"];

  return [every isKindOfClass: [NSNumber class]] ? [every intValue] : 0;
}

- (void)setEvery: (int)minutes
{
  [_values setObject: [NSNumber numberWithInt: minutes] forKey: @"every"];
}

- (FLMessageOptions *)options
{
  FLMessageOptions *options = [FLMessageOptions optionsWithDictionary: _values];
  id speak = [_values objectForKey: @"speak"];

  /* The older way to say it, which the device still follows where there is no mode. */
  if ([options mode] == nil && [speak isKindOfClass: [NSNumber class]])
    {
      [options setMode: [speak boolValue] ? @"both" : @"text"];
    }
  return options;
}

- (void)setOptions: (FLMessageOptions *)options
{
  [_values removeObjectsForKeys: [NSArray arrayWithObjects: @"mode", @"show_seconds", @"repeat", @"pause", @"speak", nil]];
  [_values addEntriesFromDictionary: [options dictionary]];
}

/* How many minutes the window has; 0 when a time is broken. */
- (int)windowLength
{
  int from = [self fromMinute], to = [self minuteForKey: @"to"];

  if (from < 0 || to < 0)
    {
      return 0;
    }
  return from == to ? FLMinutesOfDay : (to - from + FLMinutesOfDay) % FLMinutesOfDay;
}

- (BOOL)isAroundTheClock
{
  return [self windowLength] == FLMinutesOfDay;
}

/* As the device decides it (MqttService.checkSchedule): inside the window, a whole number of intervals
   after its start. */
- (NSArray *)runMinutes
{
  NSMutableArray *runs = [NSMutableArray array];
  int length = [self windowLength], every = MAX([self every], 1), since;

  for (since = 0; since < length; since += every)
    {
      [runs addObject: [NSNumber numberWithInt: ([self fromMinute] + since) % FLMinutesOfDay]];
    }
  return runs;
}

- (NSDate *)nextRunAfterDate: (NSDate *)date
{
  NSCalendar *calendar = [NSCalendar currentCalendar];
  NSDateComponents *now = [calendar components: NSYearCalendarUnit | NSMonthCalendarUnit | NSDayCalendarUnit
                                     | NSHourCalendarUnit | NSMinuteCalendarUnit
                                      fromDate: date];
  int minute = (int)[now hour] * 60 + (int)[now minute];
  NSArray *runs = [self runMinutes];
  int best = -1;
  NSUInteger i;

  if (![self isEnabled] || [runs count] == 0)
    {
      return nil;
    }
  /* The minute that is now has run already, or is running: the next one is what is still to come. */
  for (i = 0; i < [runs count]; i++)
    {
      int ahead = ([[runs objectAtIndex: i] intValue] - minute + FLMinutesOfDay - 1) % FLMinutesOfDay + 1;

      if (best < 0 || ahead < best)
        {
          best = ahead;
        }
    }
  [now setHour: 0];
  [now setMinute: minute + best];
  return [calendar dateFromComponents: now];
}

- (NSString *)everyText
{
  int every = [self every];

  if (every == 1)
    {
      return _(@"Every minute");
    }
  if (every == 60)
    {
      return _(@"Every hour");
    }
  if (every % 60 == 0)
    {
      return [NSString stringWithFormat: _(@"Every %d hours"), every / 60];
    }
  return [NSString stringWithFormat: _(@"Every %d minutes"), every];
}

- (NSString *)whenSummary
{
  NSArray *runs = [self runMinutes];
  NSString *first, *last;

  if ([runs count] == 0)
    {
      return _(@"Never: its times are not times of the day");
    }
  first = [FLScheduleEntry timeTextOfMinute: [[runs objectAtIndex: 0] intValue]];
  last = [FLScheduleEntry timeTextOfMinute: [[runs lastObject] intValue]];
  if ([runs count] == 1)
    {
      return [NSString stringWithFormat: _(@"Every day at %@"), first];
    }
  if ([self isAroundTheClock])
    {
      return [NSString stringWithFormat: _(@"%@ around the clock, counted from %@ (%d times a day)"),
                       [self everyText], first, (int)[runs count]];
    }
  /* The last run, not the end of the window: that is the time someone will hear it. */
  if ([[runs lastObject] intValue] < [[runs objectAtIndex: 0] intValue])
    {
      return [NSString stringWithFormat: _(@"%@ from %@ to %@ the next day (%d times a day)"),
                       [self everyText], first, last, (int)[runs count]];
    }
  return [NSString stringWithFormat: _(@"%@ from %@ to %@ (%d times a day)"), [self everyText], first, last, (int)[runs count]];
}

- (NSString *)shortWhen
{
  NSArray *runs = [self runMinutes];
  NSString *first, *interval;

  if ([runs count] == 0)
    {
      return _(@"Never");
    }
  first = [FLScheduleEntry timeTextOfMinute: [[runs objectAtIndex: 0] intValue]];
  if ([runs count] == 1)
    {
      return first;
    }
  interval = [self every] == 60 ? _(@"hourly") : [NSString stringWithFormat: _(@"every %d min"), [self every]];
  if ([self isAroundTheClock])
    {
      return [NSString stringWithFormat: _(@"All day from %@, %@"), first, interval];
    }
  return [NSString stringWithFormat: @"%@ - %@, %@", first,
                   [FLScheduleEntry timeTextOfMinute: [[runs lastObject] intValue]], interval];
}

/* nil when what belongs to the entry's action is as the device takes it. */
- (NSString *)actionProblem
{
  NSString *text = [[self text] stringByTrimmingCharactersInSet: [NSCharacterSet whitespaceAndNewlineCharacterSet]];

  if (![self hasKnownAction])
    {
      return _(@"This app does not know what this entry does and cannot change it.");
    }
  if ([[self action] isEqualToString: FLScheduleActionRadio])
    {
      if ([self stationID] == nil)
        {
          return _(@"Choose a station.");
        }
      if ([self minutes] < 1 || [self minutes] > FLScheduleMaxMinutes)
        {
          return [NSString stringWithFormat: _(@"The radio plays for 1 to %d minutes."), FLScheduleMaxMinutes];
        }
    }
  if (![self isMessage])
    {
      return nil;
    }
  if ([text length] == 0)
    {
      return _(@"Type the message.");
    }
  if ([[self text] length] > FLScheduleMaxTextLength)
    {
      return [NSString stringWithFormat: _(@"A scheduled message has %d characters at most."), (int)FLScheduleMaxTextLength];
    }
  return nil;
}

- (NSString *)validationProblem
{
  NSString *problem = [self actionProblem];

  if (problem != nil)
    {
      return problem;
    }
  if ([self fromMinute] < 0 || [self lastMinute] < 0)
    {
      return _(@"Times are written like 11:00 or 7:30.");
    }
  if ([self every] < 1 || [self every] > FLScheduleMaxEvery)
    {
      return [NSString stringWithFormat: _(@"The interval is 1 to %d minutes."), FLScheduleMaxEvery];
    }
  return [self isMessage] ? [[FLMessageOptions optionsWithDictionary: _values] validationProblem] : (NSString *)nil;
}

@end

@implementation FLSchedule

+ (NSArray *)entriesOfArray: (NSArray *)array
{
  NSMutableArray *entries = [NSMutableArray array];
  NSUInteger i;

  if (![array isKindOfClass: [NSArray class]])
    {
      return entries;
    }
  for (i = 0; i < [array count]; i++)
    {
      if ([[array objectAtIndex: i] isKindOfClass: [NSDictionary class]])
        {
          [entries addObject: [FLScheduleEntry entryWithDictionary: [array objectAtIndex: i]]];
        }
    }
  return entries;
}

+ (BOOL)array: (NSArray *)array hasIdentifier: (NSString *)identifier
{
  NSUInteger i;

  for (i = 0; i < [array count]; i++)
    {
      id entry = [array objectAtIndex: i];

      if ([entry isKindOfClass: [NSDictionary class]] && [[entry objectForKey: @"id"] isEqual: identifier])
        {
          return YES;
        }
    }
  return NO;
}

+ (NSString *)identifierForText: (NSString *)text inArray: (NSArray *)array
{
  NSCharacterSet *plain = [NSCharacterSet characterSetWithCharactersInString: @"abcdefghijklmnopqrstuvwxyz0123456789"];
  NSString *lower = [text lowercaseString];
  NSMutableString *slug = [NSMutableString string];
  NSString *identifier;
  NSUInteger i;
  int number = 1;

  /* Plain letters only: the id is part of topics and logs on the device's side. */
  for (i = 0; i < [lower length] && [slug length] < 24; i++)
    {
      unichar c = [lower characterAtIndex: i];

      if ([plain characterIsMember: c])
        {
          [slug appendFormat: @"%C", c];
        }
      else if ([slug length] > 0 && ![slug hasSuffix: @"-"])
        {
          [slug appendString: @"-"];
        }
    }
  while ([slug hasSuffix: @"-"])
    {
      [slug deleteCharactersInRange: NSMakeRange([slug length] - 1, 1)];
    }
  if ([slug length] == 0)
    {
      [slug setString: @"message"];
    }
  identifier = slug;
  while ([self array: array hasIdentifier: identifier])
    {
      identifier = [NSString stringWithFormat: @"%@-%d", slug, ++number];
    }
  return identifier;
}

/* What the id of a new entry is made from: an entry that is no message has no text of its own. */
+ (NSString *)namingTextOfEntry: (FLScheduleEntry *)entry
{
  if ([entry isMessage])
    {
      return [entry text];
    }
  if ([[entry action] isEqualToString: FLScheduleActionRadio] && [entry stationName] != nil)
    {
      return [@"radio " stringByAppendingString: [entry stationName]];
    }
  return [entry action];
}

/* Where the entry is now: by its id, which stays when the entry changes, else by everything it says. */
+ (NSUInteger)indexOfEntry: (NSDictionary *)original inArray: (NSArray *)array
{
  id identifier = [original objectForKey: @"id"];
  NSUInteger i;

  for (i = 0; i < [array count]; i++)
    {
      id entry = [array objectAtIndex: i];

      if (![entry isKindOfClass: [NSDictionary class]])
        {
          continue;
        }
      if (identifier != nil ? [[entry objectForKey: @"id"] isEqual: identifier] : [entry isEqual: original])
        {
          return i;
        }
    }
  return NSNotFound;
}

+ (NSArray *)array: (NSArray *)array
     byAddingEntry: (FLScheduleEntry *)entry
             after: (NSDictionary *)original
           problem: (NSString **)problem
{
  NSMutableArray *changed = [NSMutableArray arrayWithArray: array];
  FLScheduleEntry *added = AUTORELEASE([entry copy]);
  NSUInteger index = original != nil ? [self indexOfEntry: original inArray: array] : NSNotFound;

  if ([array count] >= FLScheduleMaxEntries)
    {
      FLScheduleSetProblem(problem, [NSString stringWithFormat: _(@"The device keeps %d scheduled messages at most."),
                                              (int)FLScheduleMaxEntries]);
      return nil;
    }
  [added setIdentifier: [self identifierForText: [self namingTextOfEntry: entry] inArray: array]];
  [changed insertObject: [added dictionary] atIndex: index == NSNotFound ? [array count] : index + 1];
  return changed;
}

+ (NSArray *)array: (NSArray *)array
  byReplacingEntry: (NSDictionary *)original
         withEntry: (FLScheduleEntry *)entry
           problem: (NSString **)problem
{
  NSMutableArray *changed = [NSMutableArray arrayWithArray: array];
  NSUInteger index = [self indexOfEntry: original inArray: array];

  if (index == NSNotFound)
    {
      FLScheduleSetProblem(problem, _(@"This message is no longer in the device's schedule."));
      return nil;
    }
  [changed replaceObjectAtIndex: index withObject: [entry dictionary]];
  return changed;
}

+ (NSArray *)array: (NSArray *)array byRemovingEntry: (NSDictionary *)original problem: (NSString **)problem
{
  NSMutableArray *changed = [NSMutableArray arrayWithArray: array];
  NSUInteger index = [self indexOfEntry: original inArray: array];

  if (index == NSNotFound)
    {
      FLScheduleSetProblem(problem, _(@"This message is no longer in the device's schedule."));
      return nil;
    }
  [changed removeObjectAtIndex: index];
  return changed;
}

@end
