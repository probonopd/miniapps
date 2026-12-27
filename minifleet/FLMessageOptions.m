/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLMessageOptions.h"
#import <GNUstepBase/GNUstep.h>

const int FLMessageShowSecondsMax = 3600;
const int FLMessageRepeatMin = 1;
const int FLMessageRepeatMax = 10;
const int FLMessagePauseMax = 60;

static BOOL
FLInRange(NSNumber *number, int low, int high)
{
  return number == nil || ([number intValue] >= low && [number intValue] <= high);
}

/* The device takes whole numbers only; a stored value of another kind is not one. */
static NSNumber *
FLWholeNumber(id value)
{
  if ([value isKindOfClass: [NSNumber class]] && [value doubleValue] == (double)[value intValue])
    {
      return [NSNumber numberWithInt: [value intValue]];
    }
  return nil;
}

@implementation FLMessageOptions

+ (FLMessageOptions *)options
{
  return AUTORELEASE([FLMessageOptions new]);
}

+ (FLMessageOptions *)optionsWithDictionary: (NSDictionary *)dictionary
{
  FLMessageOptions *options = [self options];
  id mode = [dictionary objectForKey: @"mode"];

  /* One at a time, so that one bad value does not cost the good ones. */
  if ([mode isKindOfClass: [NSString class]])
    {
      [options setMode: mode];
      if ([options validationProblem] != nil)
        {
          [options setMode: nil];
        }
    }
  [options setShowSeconds: FLWholeNumber([dictionary objectForKey: @"show_seconds"])];
  if ([options validationProblem] != nil)
    {
      [options setShowSeconds: nil];
    }
  [options setRepeatCount: FLWholeNumber([dictionary objectForKey: @"repeat"])];
  if ([options validationProblem] != nil)
    {
      [options setRepeatCount: nil];
    }
  [options setPause: FLWholeNumber([dictionary objectForKey: @"pause"])];
  if ([options validationProblem] != nil)
    {
      [options setPause: nil];
    }
  return options;
}

+ (FLMessageOptions *)defaultOptionsWithSettings: (NSDictionary *)settings
{
  /* minitv Settings.java: message_mode text, message_seconds 0, speech_repeat 1, speech_pause 5. */
  FLMessageOptions *shipped = [self optionsWithDictionary:
    [NSDictionary dictionaryWithObjectsAndKeys: @"text", @"mode", [NSNumber numberWithInt: 0], @"show_seconds",
                  [NSNumber numberWithInt: 1], @"repeat", [NSNumber numberWithInt: 5], @"pause", nil]];
  NSMutableDictionary *own = [NSMutableDictionary dictionary];
  NSArray *settingKeys = [NSArray arrayWithObjects: @"message_mode", @"message_seconds", @"speech_repeat", @"speech_pause", nil];
  NSArray *keys = [NSArray arrayWithObjects: @"mode", @"show_seconds", @"repeat", @"pause", nil];
  NSUInteger i;

  for (i = 0; i < [keys count]; i++)
    {
      id value = [settings objectForKey: [settingKeys objectAtIndex: i]];

      if (value != nil)
        {
          [own setObject: value forKey: [keys objectAtIndex: i]];
        }
    }
  return [[self optionsWithDictionary: own] optionsFilledFrom: shipped];
}

+ (NSNumber *)wholeNumberInText: (NSString *)text
{
  NSString *trimmed = [text stringByTrimmingCharactersInSet: [NSCharacterSet whitespaceCharacterSet]];
  NSScanner *scanner = [NSScanner scannerWithString: trimmed != nil ? trimmed : (NSString *)@""];
  int number = 0;

  if (![scanner scanInt: &number] || ![scanner isAtEnd])
    {
      return nil;
    }
  return [NSNumber numberWithInt: number];
}

+ (FLMessageOptions *)optionsWithMode: (NSString *)mode
                      showSecondsText: (NSString *)showSeconds
                           repeatText: (NSString *)repeatCount
                            pauseText: (NSString *)pause
                              problem: (NSString **)problem
{
  FLMessageOptions *options = [self options];
  NSString *why;

  [options setMode: mode];
  [options setShowSeconds: [self wholeNumberInText: showSeconds]];
  [options setRepeatCount: [self wholeNumberInText: repeatCount]];
  [options setPause: [self wholeNumberInText: pause]];
  why = [options validationProblem];
  if (why == nil && [options mode] == nil)
    {
      why = _(@"A message is shown on screen, spoken, or both.");
    }
  if (why == nil && ([options showSeconds] == nil || [options repeatCount] == nil || [options pause] == nil))
    {
      why = _(@"The number fields take whole numbers.");
    }
  if (why != nil)
    {
      if (problem != NULL)
        {
          *problem = why;
        }
      return nil;
    }
  return options;
}

+ (NSArray *)modes
{
  return [NSArray arrayWithObjects: @"text", @"speech", @"both", nil];
}

+ (NSString *)titleOfMode: (NSString *)mode
{
  if ([mode isEqualToString: @"text"])
    {
      return _(@"On screen");
    }
  if ([mode isEqualToString: @"speech"])
    {
      return _(@"Spoken");
    }
  if ([mode isEqualToString: @"both"])
    {
      return _(@"On screen and spoken");
    }
  return @"";
}

- (void)dealloc
{
  RELEASE(_mode);
  RELEASE(_showSeconds);
  RELEASE(_repeatCount);
  RELEASE(_pause);
  [super dealloc];
}

- (id)copyWithZone: (NSZone *)zone
{
  FLMessageOptions *copy = [[FLMessageOptions allocWithZone: zone] init];

  [copy setMode: _mode];
  [copy setShowSeconds: _showSeconds];
  [copy setRepeatCount: _repeatCount];
  [copy setPause: _pause];
  return copy;
}

- (BOOL)isEqual: (id)other
{
  return [other isKindOfClass: [FLMessageOptions class]] && [[self dictionary] isEqual: [other dictionary]];
}

- (NSUInteger)hash
{
  return [[self dictionary] hash];
}

- (NSString *)mode
{
  return _mode;
}

- (void)setMode: (NSString *)mode
{
  ASSIGNCOPY(_mode, mode);
}

- (NSNumber *)showSeconds
{
  return _showSeconds;
}

- (void)setShowSeconds: (NSNumber *)seconds
{
  ASSIGN(_showSeconds, seconds);
}

- (NSNumber *)repeatCount
{
  return _repeatCount;
}

- (void)setRepeatCount: (NSNumber *)count
{
  ASSIGN(_repeatCount, count);
}

- (NSNumber *)pause
{
  return _pause;
}

- (void)setPause: (NSNumber *)seconds
{
  ASSIGN(_pause, seconds);
}

- (BOOL)isEmpty
{
  return [[self dictionary] count] == 0;
}

- (NSString *)validationProblem
{
  if (_mode != nil && ![[FLMessageOptions modes] containsObject: _mode])
    {
      return _(@"A message is shown on screen, spoken, or both.");
    }
  if (!FLInRange(_showSeconds, 0, FLMessageShowSecondsMax))
    {
      return [NSString stringWithFormat: _(@"A message stays on screen for 0 to %d seconds."), FLMessageShowSecondsMax];
    }
  if (!FLInRange(_repeatCount, FLMessageRepeatMin, FLMessageRepeatMax))
    {
      return [NSString stringWithFormat: _(@"A message is spoken %d to %d times."), FLMessageRepeatMin, FLMessageRepeatMax];
    }
  if (!FLInRange(_pause, 0, FLMessagePauseMax))
    {
      return [NSString stringWithFormat: _(@"The pause between repetitions is 0 to %d seconds."), FLMessagePauseMax];
    }
  return nil;
}

- (NSDictionary *)dictionary
{
  NSMutableDictionary *dictionary = [NSMutableDictionary dictionary];

  if (_mode != nil)
    {
      [dictionary setObject: _mode forKey: @"mode"];
    }
  if (_showSeconds != nil)
    {
      [dictionary setObject: _showSeconds forKey: @"show_seconds"];
    }
  if (_repeatCount != nil)
    {
      [dictionary setObject: _repeatCount forKey: @"repeat"];
    }
  if (_pause != nil)
    {
      [dictionary setObject: _pause forKey: @"pause"];
    }
  return dictionary;
}

- (FLMessageOptions *)optionsFilledFrom: (FLMessageOptions *)defaults
{
  FLMessageOptions *filled = AUTORELEASE([self copy]);

  if (_mode == nil)
    {
      [filled setMode: [defaults mode]];
    }
  if (_showSeconds == nil)
    {
      [filled setShowSeconds: [defaults showSeconds]];
    }
  if (_repeatCount == nil)
    {
      [filled setRepeatCount: [defaults repeatCount]];
    }
  if (_pause == nil)
    {
      [filled setPause: [defaults pause]];
    }
  return filled;
}

- (BOOL)usesScreen
{
  return ![_mode isEqualToString: @"speech"];
}

- (BOOL)usesVoice
{
  return ![_mode isEqualToString: @"text"];
}

- (NSString *)summary
{
  NSMutableArray *parts = [NSMutableArray array];

  if (_mode != nil)
    {
      [parts addObject: [FLMessageOptions titleOfMode: _mode]];
    }
  /* A value the mode does not use would read as if it did something. */
  if (_showSeconds != nil && [self usesScreen])
    {
      [parts addObject: [_showSeconds intValue] == 0 ? _(@"until a key is pressed")
                          : [NSString stringWithFormat: _(@"%d s"), [_showSeconds intValue]]];
    }
  if (_repeatCount != nil && [self usesVoice])
    {
      [parts addObject: [NSString stringWithFormat: _(@"%d times"), [_repeatCount intValue]]];
    }
  if (_pause != nil && [self usesVoice])
    {
      [parts addObject: [NSString stringWithFormat: _(@"%d s pause"), [_pause intValue]]];
    }
  return [parts componentsJoinedByString: @", "];
}

@end
