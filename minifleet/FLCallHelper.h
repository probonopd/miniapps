/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>
#import "FLCall.h"

@class FLCallHelper;

@protocol FLCallHelperDelegate <NSObject>
- (void)callHelper: (FLCallHelper *)helper didReceiveEvent: (NSDictionary *)event;
/** problem is nil when the helper ended because it was stopped. */
- (void)callHelper: (FLCallHelper *)helper didExitWithProblem: (NSString *)problem;
@end

/**
 * minicall's call engine (its baresip helper, minicall/helper) as a child process, steered as the Android app
 * steers it: commands to its standard input and events from its standard output, one JSON object per line.
 * The pipes are this program's own, so no other program can place a call through it.
 */
@interface FLCallHelper : NSObject <FLCallEngine>
{
  NSString *_executable;
  NSString *_directory;
  NSTask *_task;
  NSFileHandle *_input;
  NSFileHandle *_output;
  NSMutableData *_pending;
  NSArray *_modes;
  id <FLCallHelperDelegate> _delegate;
  int _token;
  BOOL _stopping;
}

/** The helper inside the application, nil when this copy was built without one. */
+ (NSString *)bundledExecutable;
/** Its configuration for one call: audio at 48 kHz mono, H.264 through the four sockets named. */
+ (NSString *)configurationWithMicrophone: (NSString *)microphone
                                  speaker: (NSString *)speaker
                                   camera: (NSString *)camera
                                  display: (NSString *)display
                                videoSize: (NSSize)size
                                   STUN: (NSString *)stun;

- (id)initWithExecutable: (NSString *)executable directory: (NSString *)directory;
- (void)setDelegate: (id <FLCallHelperDelegate>)delegate;
- (void)setRunLoopModes: (NSArray *)modes;
- (BOOL)startWithConfiguration: (NSString *)configuration problem: (NSString **)problem;
/** Ends the helper (and with it any call); the delegate hears nothing more. */
- (void)stop;

@end
