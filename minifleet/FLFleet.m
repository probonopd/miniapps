/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLFleet.h"
#import <GNUstepBase/GNUstep.h>

NSString * const FLFleetDidChangeNotification = @"FLFleetDidChangeNotification";

/* By level, not by character: "tv/a-b" must not come between "tv/a" and "tv/a/call". */
static NSComparisonResult
FLCompareTopicLevels(id a, id b, void *context)
{
  NSArray *x = [a componentsSeparatedByString: @"/"];
  NSArray *y = [b componentsSeparatedByString: @"/"];
  NSUInteger i;

  for (i = 0; i < [x count] && i < [y count]; i++)
    {
      NSComparisonResult r = [[x objectAtIndex: i] compare: [y objectAtIndex: i]];

      if (r != NSOrderedSame)
        {
          return r;
        }
    }
  if ([x count] == [y count])
    {
      return NSOrderedSame;
    }
  return [x count] < [y count] ? NSOrderedAscending : NSOrderedDescending;
}

/* Topics are made by whoever may publish (call ids, tunnel sessions): without a limit a long-open window
   would collect them without end. The real fleet has a few hundred. */
static const NSUInteger FLTopicLimit = 5000;

@implementation FLFleet

+ (NSString *)emptyTextWithProblem: (NSString *)problem
                         connected: (BOOL)connected
                        connecting: (BOOL)connecting
                           waiting: (BOOL)waiting
{
  if (problem != nil)
    {
      return problem;
    }
  if (!connected)
    {
      return connecting ? _(@"Connecting to the broker...") : _(@"Not connected");
    }
  if (waiting)
    {
      return _(@"Connecting...");
    }
  /* Not "there are none": all that is known is that nothing has arrived. */
  return _(@"No device has reported yet.");
}

+ (NSArray *)subscriptionFilters
{
  /* The hosted broker refuses a filter that starts with a wildcard for all levels ("#", "+/#"), and it
     allows ten subscriptions per client. Devices are not all below one topic and must not be listed here.
     This filter is the widest the broker grants: every topic with two or more levels ("#" also matches
     the level before it, so "a/b" is included; a second filter "+/+" would deliver those twice). */
  return [NSArray arrayWithObject: @"+/+/#"];
}

- (id)init
{
  self = [super init];
  if (self != nil)
    {
      _messages = [NSMutableDictionary new];
      _devices = [NSMutableDictionary new];
      _retired = [NSMutableDictionary new];
    }
  return self;
}

- (void)dealloc
{
  RELEASE(_messages);
  RELEASE(_devices);
  RELEASE(_retired);
  RELEASE(_sorted);
  [super dealloc];
}

/* minicall's convention: the call app of a device lives at <device topic>/call. It is part of that device,
   not one more row; any other endpoint below a device (a phone registered under it) is its own device. */
- (BOOL)isPartOfDeviceAbove: (NSString *)topic
{
  return [topic hasSuffix: @"/call"]
    && [_devices objectForKey: [topic substringToIndex: [topic length] - 5]] != nil;
}

/* The device with the longest topic above (or equal to the parent of) topic; *suffix is the rest. */
- (FLDevice *)ownerOfTopic: (NSString *)topic suffix: (NSString **)suffix
{
  NSString *prefix = topic;

  while (YES)
    {
      NSRange slash = [prefix rangeOfString: @"/" options: NSBackwardsSearch];
      FLDevice *device;

      if (slash.location == NSNotFound)
        {
          return nil;
        }
      prefix = [prefix substringToIndex: slash.location];
      device = [_devices objectForKey: prefix];
      if (device != nil && ![self isPartOfDeviceAbove: prefix])
        {
          if (suffix != NULL)
            {
              *suffix = [topic substringFromIndex: [prefix length] + 1];
            }
          return device;
        }
    }
}

- (void)assignAll
{
  NSEnumerator *e = [_devices objectEnumerator];
  FLDevice *device;
  NSString *topic;

  while ((device = [e nextObject]) != nil)
    {
      [device removeAllMessages];
    }
  e = [_messages keyEnumerator];
  while ((topic = [e nextObject]) != nil)
    {
      NSString *suffix = nil;

      device = [self ownerOfTopic: topic suffix: &suffix];
      [device setMessage: [_messages objectForKey: topic] forSuffix: suffix];
    }
  DESTROY(_sorted);
}

- (void)noteLiveMessage: (FLMessage *)message suffix: (NSString *)suffix device: (FLDevice *)device
{
  NSDictionary *json = [message JSONDictionary];

  if ([suffix isEqualToString: @"state"] || [suffix isEqualToString: @"telemetry"])
    {
      /* The regular reports: they are the device's state, not something that happened. */
      return;
    }
  if ([suffix isEqualToString: @"status"])
    {
      FLAvailability availability = [device availabilityAtDate: [message date]];

      [device addActivity: availability == FLAvailabilityOffline ? [device summaryAtDate: [message date]]
                             : (availability == FLAvailabilityUnknown ? [message text] : _(@"Online"))
                  problem: availability == FLAvailabilityOffline
                     date: [message date]];
    }
  else if ([suffix isEqualToString: @"result"] && json != nil)
    {
      id command = [json objectForKey: @"command"];

      [device noteResult: message];
      if ([json objectForKey: @"exit"] != nil)
        {
          [device addActivity: [NSString stringWithFormat: _(@"$ %@ (exit %@)\n%@"), command,
                                         [json objectForKey: @"exit"], [json objectForKey: @"output"]]
                      problem: [[json objectForKey: @"exit"] intValue] != 0
                         date: [message date]];
        }
      else
        {
          id ok = [json objectForKey: @"ok"];

          [device addActivity: [NSString stringWithFormat: @"%@: %@", command, [json objectForKey: @"message"]]
                      problem: [ok isKindOfClass: [NSNumber class]] && ![ok boolValue]
                         date: [message date]];
        }
    }
  else if ([suffix isEqualToString: @"errors"] && json != nil)
    {
      [device addActivity: [NSString stringWithFormat: @"%@: %@", [json objectForKey: @"type"],
                                     [json objectForKey: @"message"]]
                  problem: YES
                     date: [message date]];
    }
  else
    {
      NSString *text = [message text];

      if ([text length] > 200)
        {
          text = [[text substringToIndex: 200] stringByAppendingString: @"..."];
        }
      /* A command is worded apart from the device's answer to it ("cmd/shell: ..."), which names it too. */
      [device addActivity: [NSString stringWithFormat: ([suffix hasPrefix: @"cmd/"] || [suffix hasPrefix: @"set/"])
                                       ? _(@"Command: %@ %@") : (NSString *)@"%@: %@", suffix, text]
                  problem: NO
                     date: [message date]];
    }
}

/* Whether the message is something that happened rather than something that is: a command on its way to a
   device or a device's reply. Those are shown as activity and not kept, or every command ever seen would
   stand in the device's data as if it were its state. A retained command is different: it waits on the
   broker for the device, and that is a state worth seeing. */
- (BOOL)isEvent: (FLMessage *)message
{
  NSString *suffix = nil;

  if ([message isRetained] || [self ownerOfTopic: [message topic] suffix: &suffix] == nil)
    {
      return NO;
    }
  return [suffix hasPrefix: @"cmd/"] || [suffix hasPrefix: @"set/"]
    || [suffix isEqualToString: @"result"] || [suffix isEqualToString: @"errors"];
}

- (void)handleMessage: (FLMessage *)message
{
  NSString *topic = [message topic];
  BOOL empty = [[message payload] length] == 0;
  FLDevice *device;
  NSString *suffix = nil;

  BOOL event = [self isEvent: message];

  if (empty)
    {
      [_messages removeObjectForKey: topic];
    }
  else if (!event && ([_messages objectForKey: topic] != nil || [_messages count] < FLTopicLimit))
    {
      [_messages setObject: message forKey: topic];
    }
  if ([topic hasSuffix: @"/status"] && [topic length] > 7)
    {
      NSString *deviceTopic = [topic substringToIndex: [topic length] - 7];

      if (empty && [_devices objectForKey: deviceTopic] != nil)
        {
          [_devices removeObjectForKey: deviceTopic];
          [self assignAll];
        }
      else if (!empty && [_devices objectForKey: deviceTopic] == nil)
        {
          device = [_retired objectForKey: deviceTopic];
          if (device == nil)
            {
              device = AUTORELEASE([[FLDevice alloc] initWithTopic: deviceTopic]);
            }
          [_devices setObject: device forKey: deviceTopic];
          [_retired removeObjectForKey: deviceTopic];
          [self assignAll];
        }
    }
  device = [self ownerOfTopic: topic suffix: &suffix];
  if (device != nil)
    {
      if (!event)
        {
          [device setMessage: [_messages objectForKey: topic] forSuffix: suffix];
        }
      if (!empty && ![message isRetained])
        {
          [self noteLiveMessage: message suffix: suffix device: device];
        }
    }
  [[NSNotificationCenter defaultCenter] postNotificationName: FLFleetDidChangeNotification object: self];
}

- (NSArray *)devices
{
  if (_sorted == nil)
    {
      NSArray *topics = [[_devices allKeys] sortedArrayUsingFunction: FLCompareTopicLevels context: NULL];
      NSMutableArray *sorted = [NSMutableArray array];
      NSUInteger i;

      for (i = 0; i < [topics count]; i++)
        {
          if (![self isPartOfDeviceAbove: [topics objectAtIndex: i]])
            {
              [sorted addObject: [_devices objectForKey: [topics objectAtIndex: i]]];
            }
        }
      _sorted = [sorted copy];
    }
  return _sorted;
}

- (FLDevice *)deviceWithTopic: (NSString *)topic
{
  return [self isPartOfDeviceAbove: topic] ? (FLDevice *)nil : [_devices objectForKey: topic];
}

- (void)reset
{
  NSEnumerator *e = [_devices objectEnumerator];
  FLDevice *device;

  while ((device = [e nextObject]) != nil)
    {
      [device removeAllMessages];
    }
  [_retired addEntriesFromDictionary: _devices];
  [_messages removeAllObjects];
  [_devices removeAllObjects];
  DESTROY(_sorted);
  [[NSNotificationCenter defaultCenter] postNotificationName: FLFleetDidChangeNotification object: self];
}

@end
