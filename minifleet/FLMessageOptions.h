/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>

/* The device's limits (minitv Settings.java: message_seconds, speech_repeat, speech_pause). */
extern const int FLMessageShowSecondsMax;   /* 0 means: until a key is pressed on the remote control */
extern const int FLMessageRepeatMin;
extern const int FLMessageRepeatMax;
extern const int FLMessagePauseMax;

/**
 * How a message is presented on a TV: on screen, spoken or both, how long it stays and how often it is
 * spoken. Everything is optional; what is not set is decided by the device's own settings (message_mode,
 * message_seconds, speech_repeat, speech_pause), and is not sent. There is no voice here: a message is
 * always spoken with the device's voice.
 */
@interface FLMessageOptions : NSObject <NSCopying>
{
  NSString *_mode;
  NSNumber *_showSeconds;
  NSNumber *_repeatCount;
  NSNumber *_pause;
}

+ (FLMessageOptions *)options;
/** From -dictionary as it was stored. A value that the device would refuse is left unset. */
+ (FLMessageOptions *)optionsWithDictionary: (NSDictionary *)dictionary;
/** "text", "speech", "both": the device's names. */
+ (NSArray *)modes;
/** The mode in words, for menus. */
+ (NSString *)titleOfMode: (NSString *)mode;

- (NSString *)mode;
- (void)setMode: (NSString *)mode;
- (NSNumber *)showSeconds;
- (void)setShowSeconds: (NSNumber *)seconds;
- (NSNumber *)repeatCount;
- (void)setRepeatCount: (NSNumber *)count;
- (NSNumber *)pause;
- (void)setPause: (NSNumber *)seconds;

- (BOOL)isEmpty;
/** nil when the device would accept every value that is set. */
- (NSString *)validationProblem;
/** The values that are set, under the device's key names: mode, show_seconds, repeat, pause. */
- (NSDictionary *)dictionary;
/** One line for the user. */
- (NSString *)summary;
/** The same without the mode, empty when nothing but the mode is set. */
- (NSString *)timingSummary;

@end
