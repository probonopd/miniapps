/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLMessage.h"
#import <GNUstepBase/GNUstep.h>

@implementation FLMessage

+ (FLMessage *)messageWithTopic: (NSString *)topic
                        payload: (NSData *)payload
                       retained: (BOOL)retained
                           date: (NSDate *)date
{
  FLMessage *m = AUTORELEASE([FLMessage new]);

  m->_topic = [topic copy];
  m->_payload = [payload copy];
  m->_retained = retained;
  m->_date = RETAIN(date);
  return m;
}

- (void)dealloc
{
  RELEASE(_topic);
  RELEASE(_payload);
  RELEASE(_date);
  RELEASE(_JSON);
  [super dealloc];
}

- (NSString *)topic { return _topic; }
- (NSData *)payload { return _payload; }
- (BOOL)isRetained { return _retained; }
- (NSDate *)date { return _date; }

- (NSString *)text
{
  NSString *text = [[NSString alloc] initWithData: _payload encoding: NSUTF8StringEncoding];

  if (text == nil)
    {
      text = [[NSString alloc] initWithData: _payload encoding: NSISOLatin1StringEncoding];
    }
  return AUTORELEASE(text);
}

- (id)JSONValue
{
  if (!_parsed)
    {
      _parsed = YES;
      if ([_payload length] > 0)
        {
          const unsigned char *bytes = [_payload bytes];
          NSUInteger i = 0;

          while (i < [_payload length] && (bytes[i] == ' ' || bytes[i] == '\n' || bytes[i] == '\t' || bytes[i] == '\r'))
            {
              i++;
            }
          /* Only containers: a bare "600" or "on" is text to us, and NSJSONSerialization would refuse it anyway. */
          if (i < [_payload length] && (bytes[i] == '{' || bytes[i] == '['))
            {
              NS_DURING
                {
                  _JSON = RETAIN([NSJSONSerialization JSONObjectWithData: _payload options: 0 error: NULL]);
                }
              NS_HANDLER
                {
                  _JSON = nil;
                }
              NS_ENDHANDLER
            }
        }
    }
  return _JSON;
}

- (NSDictionary *)JSONDictionary
{
  id value = [self JSONValue];

  return [value isKindOfClass: [NSDictionary class]] ? value : nil;
}

@end

BOOL
FLIsBoolean(id value)
{
  /* A boolean NSNumber is one of two shared objects; its type code is no help (it is a char like any small number). */
  return value == (id)[NSNumber numberWithBool: YES] || value == (id)[NSNumber numberWithBool: NO];
}

NSString *
FLStringFromJSONScalar(id value)
{
  if (value == nil || value == [NSNull null])
    {
      return @"";
    }
  if ([value isKindOfClass: [NSString class]])
    {
      return value;
    }
  if ([value isKindOfClass: [NSNumber class]])
    {
      if (FLIsBoolean(value))
        {
          return [value boolValue] ? @"true" : @"false";
        }
      return [value stringValue];
    }
  return [value description];
}

static void
FLFlattenInto(NSMutableArray *rows, NSString *path, id value)
{
  if ([value isKindOfClass: [NSDictionary class]])
    {
      NSArray *keys = [[value allKeys] sortedArrayUsingSelector: @selector(compare:)];
      NSUInteger i;

      for (i = 0; i < [keys count]; i++)
        {
          NSString *key = [keys objectAtIndex: i];
          FLFlattenInto(rows, [path length] > 0 ? [NSString stringWithFormat: @"%@.%@", path, key] : key,
                        [value objectForKey: key]);
        }
    }
  else if ([value isKindOfClass: [NSArray class]])
    {
      NSUInteger i;

      for (i = 0; i < [value count]; i++)
        {
          FLFlattenInto(rows, [NSString stringWithFormat: @"%@[%u]", path, (unsigned)i], [value objectAtIndex: i]);
        }
    }
  else
    {
      [rows addObject: [NSArray arrayWithObjects: path, FLStringFromJSONScalar(value), nil]];
    }
}

NSArray *
FLFlattenedJSON(id value)
{
  NSMutableArray *rows = [NSMutableArray array];

  FLFlattenInto(rows, @"", value);
  return rows;
}

NSString *
FLPrettyText(FLMessage *message)
{
  id value = [message JSONValue];

  if (value != nil)
    {
      NSData *data = [NSJSONSerialization dataWithJSONObject: value options: NSJSONWritingPrettyPrinted error: NULL];

      if (data != nil)
        {
          return AUTORELEASE([[NSString alloc] initWithData: data encoding: NSUTF8StringEncoding]);
        }
    }
  return [message text];
}
