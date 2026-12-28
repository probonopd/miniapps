/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>
#import "FLDevice.h"

/* Posted on the thread that fed the message; userInfo is empty. */
extern NSString * const FLFleetDidChangeNotification;

/**
 * All devices found on the broker. A device is found by its retained "<topic>/status"; every other topic
 * belongs to the device with the longest topic above it. Messages that arrive before their device's status
 * are kept and handed over once it shows up, because the broker sends retained messages in no useful order.
 */
@interface FLFleet : NSObject
{
  NSMutableDictionary *_messages;   /* full topic -> FLMessage */
  NSMutableDictionary *_devices;    /* device topic -> FLDevice */
  NSMutableDictionary *_retired;    /* devices from before the last reset, for their activity */
  NSArray *_sorted;
}

/** The topic filters to subscribe to; see FLFleet.m for why this one. */
+ (NSArray *)subscriptionFilters;

/** What to show while no device is listed. waiting: connected, but the broker may not have sent everything yet. */
+ (NSString *)emptyTextWithProblem: (NSString *)problem
                         connected: (BOOL)connected
                        connecting: (BOOL)connecting
                           waiting: (BOOL)waiting;
- (void)handleMessage: (FLMessage *)message;
/** Devices in list order: by topic, so that a device is followed by the devices below it. */
- (NSArray *)devices;
- (FLDevice *)deviceWithTopic: (NSString *)topic;
/** Forgets all devices and their data (a new connection sends all retained messages again). A device that
    shows up again keeps its activity list. */
- (void)reset;

@end
