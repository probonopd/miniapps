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
 * spoken. A message may leave any of it unsaid, and the device then uses its own settings (message_mode,
 * message_seconds, speech_repeat, speech_pause); the user is always shown a value, never that rule, so
 * what a stored message leaves unsaid is filled from the device's settings for display. There is no voice
 * here: a message is always spoken with the device's voice.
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
/** Every value set: the device's settings where they are ones a device can have, else what minitv ships
    with (Settings.java). `settings` may be nil. */
+ (FLMessageOptions *)defaultOptionsWithSettings: (NSDictionary *)settings;
/** What was chosen and typed, every value set; nil with the reason when a field holds no whole number or
    the device would refuse a value. */
+ (FLMessageOptions *)optionsWithMode: (NSString *)mode
                      showSecondsText: (NSString *)showSeconds
                           repeatText: (NSString *)repeatCount
                            pauseText: (NSString *)pause
                              problem: (NSString **)problem;
/** The whole number the text is, spaces around it ignored; nil for anything else. */
+ (NSNumber *)wholeNumberInText: (NSString *)text;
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
/** A copy in which whatever is not set here has the value of `defaults`. */
- (FLMessageOptions *)optionsFilledFrom: (FLMessageOptions *)defaults;
/** Whether the mode puts the message on the screen, and whether it speaks it; both when no mode is set. */
- (BOOL)usesScreen;
- (BOOL)usesVoice;
/** One line for the user: the values that are set and that the mode uses. Empty when nothing is set. */
- (NSString *)summary;

@end
