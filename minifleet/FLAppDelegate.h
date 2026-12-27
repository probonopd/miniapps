/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <AppKit/AppKit.h>

@class FLMainWindowController;

@interface FLAppDelegate : NSObject
{
  FLMainWindowController *_mainWindowController;
}

/** Opens the window that manages the saved messages; also sent up the responder chain by the Now tab. */
- (void)showSavedMessages: (id)sender;

@end
