/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>

@class FLMessageOptions;

/* The device's limits (minitv Settings.java, checkSchedule). */
extern const NSUInteger FLScheduleMaxEntries;
extern const NSUInteger FLScheduleMaxTextLength;
extern const int FLScheduleMaxEvery;

/**
 * One message a TV brings up by itself, every day: from a time of the day on, every so many minutes, until
 * another time. The device keeps the end as the first minute that no longer runs; here the end is the last
 * minute that still can, which is what a person means by "until 19:00". An entry made from the device's
 * dictionary keeps everything that dictionary says, also what this class does not know, and writes a value
 * anew only when it is set.
 */
@interface FLScheduleEntry : NSObject <NSCopying>
{
  NSMutableDictionary *_values;
}

/** A new one: once a day at 09:00, no text yet. */
+ (FLScheduleEntry *)entry;
+ (FLScheduleEntry *)entryWithDictionary: (NSDictionary *)dictionary;

/** "HH:mm", "H:mm", "HH.mm" or the hour alone, as the minute of the day; -1 when it is no time. */
+ (int)minuteOfTimeText: (NSString *)text;
+ (NSString *)timeTextOfMinute: (int)minute;

/** As the device keeps it. */
- (NSDictionary *)dictionary;

/** nil when the entry has none (the device then goes by its position). */
- (NSString *)identifier;
- (void)setIdentifier: (NSString *)identifier;
- (NSString *)text;
- (void)setText: (NSString *)text;
- (BOOL)isEnabled;
- (void)setEnabled: (BOOL)enabled;
/** The minute of the day of the first run; -1 when the entry's time is broken. */
- (int)fromMinute;
- (void)setFromMinute: (int)minute;
/** The last minute of the day that still belongs to the window; -1 when the entry's time is broken. */
- (int)lastMinute;
- (void)setLastMinute: (int)minute;
/** Minutes between two runs. */
- (int)every;
- (void)setEvery: (int)minutes;
/** How the message is presented; never nil. */
- (FLMessageOptions *)options;
- (void)setOptions: (FLMessageOptions *)options;

/** The window is the whole day: it runs every so many minutes without end, counted from its start. */
- (BOOL)isAroundTheClock;
/** The minutes of the day at which it runs, in their order from the start (so they can pass midnight). */
- (NSArray *)runMinutes;
/** The next run after the date by this computer's clock; nil when it is off or broken. */
- (NSDate *)nextRunAfterDate: (NSDate *)date;
/** When it runs, as a sentence. */
- (NSString *)whenSummary;
/** The same in a few words, for a list. */
- (NSString *)shortWhen;
/** nil when the device would accept the entry. */
- (NSString *)validationProblem;

@end

/**
 * Changes to the schedule a device keeps. The device takes the whole array at once, so each change is made
 * to the array as the device has it at that moment, and touches only the entry it is about.
 */
@interface FLSchedule : NSObject

/** One FLScheduleEntry for each object of the array. */
+ (NSArray *)entriesOfArray: (NSArray *)array;
/** An id made from the text that no entry of the array has. */
+ (NSString *)identifierForText: (NSString *)text inArray: (NSArray *)array;
/** With the entry below `original` (a dictionary of the array), or at the end; it gets an id of its own. */
+ (NSArray *)array: (NSArray *)array
     byAddingEntry: (FLScheduleEntry *)entry
             after: (NSDictionary *)original
           problem: (NSString **)problem;
/** `original` is found by its id, or without one by what it says; nil when it is no longer there. */
+ (NSArray *)array: (NSArray *)array
  byReplacingEntry: (NSDictionary *)original
         withEntry: (FLScheduleEntry *)entry
           problem: (NSString **)problem;
+ (NSArray *)array: (NSArray *)array byRemovingEntry: (NSDictionary *)original problem: (NSString **)problem;

@end
