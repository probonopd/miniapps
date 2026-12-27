/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>
#import "FLFleet.h"

static NSString * const FLTestLongLiteral = @"a literal long enough for the constant string section";

static inline FLMessage *
Msg(NSString *topic, NSString *text, BOOL retained)
{
  return [FLMessage messageWithTopic: topic
                             payload: [text dataUsingEncoding: NSUTF8StringEncoding]
                            retained: retained
                                date: [NSDate date]];
}

static inline void
Feed(FLFleet *fleet, NSString *topic, NSString *text)
{
  [fleet handleMessage: Msg(topic, text, YES)];
}

static inline void
UseEnglish(void)
{
  /* The summaries under test are localized; the expectations are English. */
  [NSUserDefaults setUserLanguages: [NSArray arrayWithObject: @"English"]];
  (void)FLTestLongLiteral;
}
