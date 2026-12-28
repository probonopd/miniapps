/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <AppKit/AppKit.h>
#import "FLCall.h"
#import "FLCallHelper.h"
#import "FLCallMedia.h"
#import "FLSheet.h"

/** Posted when the call window has closed; its controller can be let go then. */
extern NSString * const FLCallWindowDidCloseNotification;

/** The far end's picture, as large as fits, on black. */
@interface FLCallView : NSView
{
  NSBitmapImageRep *_picture;
  NSBitmapImageRep *_ownPicture;
  BOOL _showsOwnPicture;
}
- (void)setPicture: (NSBitmapImageRep *)picture;
/** Drawn mirrored in the top right corner, over the far end's picture. */
- (void)setOwnPicture: (NSBitmapImageRep *)picture;
- (void)setShowsOwnPicture: (BOOL)shows;
@end

/**
 * One call or babyphone from this computer in its own window: the device's picture, a line that says how the
 * call is, and the button that ends it. It owns the call, the call engine and the sound and picture devices,
 * all of which exist only as long as the call.
 */
@interface FLCallWindowController : NSObject <FLCallDelegate, FLCallHelperDelegate, FLCallMediaDelegate>
{
  NSWindow *_window;
  FLCallView *_view;
  NSTextField *_status;
  NSProgressIndicator *_spinner;
  NSButton *_end;
  NSButton *_mute;
  NSButton *_ownPicture;
  FLCall *_call;
  FLCallHelper *_helper;
  FLCallMedia *_media;
  NSString *_mediaProblem;
}

- (id)initWithCallTopic: (NSString *)callTopic
               peerName: (NSString *)peerName
              babyphone: (BOOL)babyphone
              publisher: (id <FLCallPublisher>)publisher;
/** Opens the window and places the call; NO with the reason when not even that is possible. */
- (BOOL)startWithProblem: (NSString **)problem;
- (BOOL)isActive;
- (void)showWindow;
- (BOOL)handleMessage: (FLMessage *)message;
/** Ends the call and closes the window (the application quits, or the broker connection is replaced). */
- (void)close;

@end

/** The lines a device needs in its minicall settings before it takes calls from this computer. */
@interface FLCallSetupSheet : FLSheet
{
  NSTextView *_lines;
}
- (id)init;
@end
