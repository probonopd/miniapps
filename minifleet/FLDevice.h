/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>
#import "FLMessage.h"

typedef enum {
  FLDeviceKindGeneric = 0,   /* publishes a status we do not know the format of */
  FLDeviceKindTelevision,    /* minitv: status is {"state": "online"|"offline", ...} */
  FLDeviceKindCall           /* minicall: status is {"online": bool, "name": ...} */
} FLDeviceKind;

typedef enum {
  FLAvailabilityUnknown = 0,
  FLAvailabilityOnline,
  FLAvailabilityStale,       /* says online, but its regular state report is overdue */
  FLAvailabilityOffline
} FLAvailability;

/* minitv reports its state every 60 s; two missed reports and a half mean it is gone without a last will. */
extern const NSTimeInterval FLDeviceStaleInterval;

@interface FLActivityEntry : NSObject
{
  NSDate *_date;
  NSString *_text;
  BOOL _problem;
}
+ (FLActivityEntry *)entryWithDate: (NSDate *)date text: (NSString *)text problem: (BOOL)problem;
- (NSDate *)date;
- (NSString *)text;
- (BOOL)isProblem;
@end

/**
 * One device on the broker: everything published below its topic. Nothing about a device is configured here;
 * what it is and what it can do is read from what it publishes.
 */
@interface FLDevice : NSObject
{
  NSString *_topic;
  NSMutableDictionary *_messages;   /* topic below the device's -> FLMessage */
  NSMutableArray *_activity;
  FLMessage *_lastResult;
  NSUInteger _activitySerial;
}

- (id)initWithTopic: (NSString *)topic;
- (NSString *)topic;
/** How many other devices' topics this one's lies below (the call app of a TV: 1). */

- (void)setMessage: (FLMessage *)message forSuffix: (NSString *)suffix;
- (void)removeAllMessages;
- (FLMessage *)messageForSuffix: (NSString *)suffix;
- (NSArray *)suffixes;

- (FLDeviceKind)kind;
- (NSString *)displayName;
- (FLAvailability)availabilityAtDate: (NSDate *)now;
/** YES when the status says offline but the device has reported since: it is there, its status is out of date. */
- (BOOL)statusIsStale;
/** Whether the device's call app (at <topic>/call) is ready; unknown when it has none. */
- (FLAvailability)callAvailability;
/** Where the device's call app takes calls from this computer: the device itself (a phone), <topic>/call
    (a device that also runs another app), nil when it has none or it is not online. */
- (NSString *)reachableCallTopic;
/** One line below the name in the device list. */
- (NSString *)summaryAtDate: (NSDate *)now;

/* What the device says it can do (minitv's status flags and retained topics). */
- (BOOL)supportsPlay;
- (BOOL)supportsShell;
- (BOOL)supportsVideoCall;
- (BOOL)supportsSpeech;
/** The device takes cmd/off and cmd/on: what the power button on its own screen does. */
- (BOOL)supportsPowerButton;
/**
 * What an entry of the device's schedule can do besides a message (FLScheduleActionRadio, FLScheduleActionOff),
 * as its status lists it; empty for a device from before these, which refuses such an entry.
 */
- (NSArray *)scheduleActions;
/** A message every device with a schedule runs; anything else only when the device lists it. */
- (BOOL)supportsScheduleAction: (NSString *)action;
/** NO while the device says it is turned off (its program stopped, its display dark). */
- (BOOL)isTurnedOn;
/** The stations the device offers on its radio, each a dictionary with "id" and "name"; nil when it tells none. */
- (NSArray *)radioStations;
/** Whether the channel that plays is the radio. */
- (BOOL)isOnRadio;
/** The id of the station that plays, or an empty string. */
- (NSString *)currentStationID;
- (BOOL)hasPlaylist;
- (NSDictionary *)settings;
/** The messages the device brings up by itself (the "schedule" of its settings); nil when it has no such setting. */
- (NSArray *)schedule;
/** The device's latest answer (its result topic) when it is to this command and came after the date; else nil. */
- (NSDictionary *)resultOfCommand: (NSString *)command after: (NSDate *)date;
- (NSArray *)channelNames;
- (NSString *)currentChannel;
/** -1 if the device does not report a volume. */
- (NSInteger)volume;
- (id)stateValueForKey: (NSString *)key;

/** Rows of {"topic", "key", "value"} for every value the device published, long texts shortened. */
- (NSArray *)dataRows;

- (NSArray *)activity;
/** Counts every entry ever added; the list itself is capped, so its length cannot tell that it changed. */
- (NSUInteger)activitySerial;
/** The TV's display and picture in words ("On", "Off", "On - HDMI input"); empty when not reported. */
- (NSString *)screenDescription;
- (void)addActivity: (NSString *)text problem: (BOOL)problem date: (NSDate *)date;
/** The device answered a command (its result topic, which is not retained and so not among the messages). */
- (void)noteResult: (FLMessage *)message;

@end
