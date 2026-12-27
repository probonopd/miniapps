/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <AppKit/AppKit.h>

@class FLCallMedia;

/* Both on the main thread. */
@protocol FLCallMediaDelegate <NSObject>
- (void)callMedia: (FLCallMedia *)media didDecodePicture: (NSBitmapImageRep *)picture;
/** This computer's own camera picture, as the far end gets it (not mirrored). Never sent when watching only. */
- (void)callMedia: (FLCallMedia *)media didCapturePicture: (NSBitmapImageRep *)picture;
- (void)callMedia: (FLCallMedia *)media didFailWithProblem: (NSString *)problem;
@end

/**
 * Camera, microphone, screen and loudspeaker of a call: what the Android app's AudioBridge and VideoBridge are
 * to minicall's helper. The helper connects to four sockets (minicall/helper/modules/sockaudio and sockvideo)
 * and moves PCM and H.264 access units; sound goes through SDL, the picture is decoded and coded by libavcodec,
 * the camera is read through libavdevice.
 *
 * Watching only (a babyphone): the camera is never opened, and the microphone socket carries silence without a
 * recording device being opened at all.
 */
@interface FLCallMedia : NSObject
{
  NSString *_directory;
  BOOL _watchOnly;
  id <FLCallMediaDelegate> _delegate;
  void *_context;
  NSConditionLock *_threads;
}

- (id)initWithDirectory: (NSString *)directory watchOnly: (BOOL)watchOnly;
- (void)setDelegate: (id <FLCallMediaDelegate>)delegate;

- (NSString *)microphonePath;
- (NSString *)speakerPath;
- (NSString *)cameraPath;
- (NSString *)displayPath;

- (BOOL)startWithProblem: (NSString **)problem;
- (void)stop;

- (void)setMicrophoneMuted: (BOOL)muted;
- (void)setSpeakerMuted: (BOOL)muted;
/** The far end's screen shape: the camera picture is cut to it, as minicall devices do for each other. */
- (void)setPictureShape: (NSSize)shape;

@end
