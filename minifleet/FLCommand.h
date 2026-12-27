/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>
#import "FLDevice.h"
#import "FLMessageOptions.h"

/**
 * One message to publish. This class is the only place where such messages are made, so that everything the
 * app can send is checked in one spot and nothing is retained by accident.
 */
@interface FLCommand : NSObject
{
  NSString *_topic;
  NSData *_payload;
  BOOL _retained;
  NSString *_words;
}

- (NSString *)topic;
- (NSData *)payload;
- (BOOL)isRetained;
/** The part of the topic below the device and the payload, shortened, for the activity list. */
- (NSString *)summaryForDevice: (FLDevice *)device;
/** What the command does, in words for the user; for a free publish the same as the summary. */
- (NSString *)plainDescriptionForDevice: (FLDevice *)device;

/* Each returns nil, with the reason in *problem, when the device would not understand the command. */
+ (FLCommand *)setChannel: (NSString *)nameOrNumber device: (FLDevice *)device problem: (NSString **)problem;
+ (FLCommand *)setVolume: (NSInteger)percent device: (FLDevice *)device problem: (NSString **)problem;
+ (FLCommand *)play: (NSString *)address device: (FLDevice *)device problem: (NSString **)problem;
+ (FLCommand *)goHomeOnDevice: (FLDevice *)device;
/** Plays one of the device's radio stations (-[FLDevice radioStations]); the name is for the user only. */
+ (FLCommand *)radioStationWithID: (NSString *)identifier name: (NSString *)name device: (FLDevice *)device;
/** What the power button on the device's own screen does, and its opposite. */
+ (FLCommand *)turnOn: (BOOL)on device: (FLDevice *)device;
+ (FLCommand *)showMessage: (NSString *)text device: (FLDevice *)device problem: (NSString **)problem;
/** Shown, spoken or both, as the options say: all three are cmd/message. With options the message goes
    out as an object (mode, show_seconds, repeat, pause); without any, as the plain text. */
+ (FLCommand *)showMessage: (NSString *)text
                   options: (FLMessageOptions *)options
                    device: (FLDevice *)device
                   problem: (NSString **)problem;
/** Ends the message that is on the screen or being spoken (an empty cmd/message). */
+ (FLCommand *)clearMessageOnDevice: (FLDevice *)device;
+ (FLCommand *)videoCall: (NSString *)room device: (FLDevice *)device problem: (NSString **)problem;
+ (FLCommand *)endVideoCallOnDevice: (FLDevice *)device;
+ (FLCommand *)call: (NSString *)contact device: (FLDevice *)device problem: (NSString **)problem;
+ (FLCommand *)hangUpOnDevice: (FLDevice *)device;
+ (FLCommand *)setScreenOn: (BOOL)on device: (FLDevice *)device;
+ (FLCommand *)reloadPlaylistOnDevice: (FLDevice *)device;
+ (FLCommand *)shell: (NSString *)command device: (FLDevice *)device problem: (NSString **)problem;
+ (FLCommand *)setSetting: (NSString *)key value: (id)value device: (FLDevice *)device problem: (NSString **)problem;
+ (FLCommand *)setPlaylist: (NSString *)text device: (FLDevice *)device problem: (NSString **)problem;
/** action is one of +powerActions. */
+ (FLCommand *)power: (NSString *)action device: (FLDevice *)device problem: (NSString **)problem;
+ (NSArray *)powerActions;
/* A call from this computer to a device's call app (see FLCall); callTopic is where that app listens. */
+ (FLCommand *)callOffer: (NSDictionary *)offer toCallTopic: (NSString *)callTopic;
+ (FLCommand *)endCallWithID: (NSString *)identifier callTopic: (NSString *)callTopic;
/** Any topic below the device, for devices whose commands this app does not know. */
+ (FLCommand *)publishText: (NSString *)text
                  toSuffix: (NSString *)suffix
                  retained: (BOOL)retained
                    device: (FLDevice *)device
                   problem: (NSString **)problem;

@end
