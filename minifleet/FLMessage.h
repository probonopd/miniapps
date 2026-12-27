/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>

/** One message as it came from the broker. */
@interface FLMessage : NSObject
{
  NSString *_topic;
  NSData *_payload;
  BOOL _retained;
  NSDate *_date;
  id _JSON;
  BOOL _parsed;
}

+ (FLMessage *)messageWithTopic: (NSString *)topic
                        payload: (NSData *)payload
                       retained: (BOOL)retained
                           date: (NSDate *)date;

- (NSString *)topic;
- (NSData *)payload;
- (BOOL)isRetained;
- (NSDate *)date;
/** The payload as text; bytes that are not UTF-8 are shown as Latin-1 rather than dropped. */
- (NSString *)text;
/** The payload as a JSON object or array, nil if it is neither. */
- (id)JSONValue;
- (NSDictionary *)JSONDictionary;

@end

/** Flattens a JSON value into rows of (key path, value as text), in the order of the document's keys sorted. */
NSArray *FLFlattenedJSON(id value);
/** A JSON value as indented text; plain text comes back unchanged. */
NSString *FLPrettyText(FLMessage *message);
/** Whether a JSON value is true or false (and not a number). */
BOOL FLIsBoolean(id value);
/** A scalar JSON value as the user reads it ("yes"/"no" stay true/false: these go back to the device). */
NSString *FLStringFromJSONScalar(id value);
