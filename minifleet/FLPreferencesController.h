/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <AppKit/AppKit.h>

/** Posted when the settings file was written. */
extern NSString * const FLBrokerSettingsDidChangeNotification;

/** The Preferences window: the broker settings file, field by field. */
@interface FLPreferencesController : NSObject
{
  NSWindow *_window;
  NSTextField *_host;
  NSTextField *_port;
  NSTextField *_user;
  NSSecureTextField *_password;
  NSButton *_tls;
  NSTextField *_CAFile;
  NSTextField *_note;
  NSButton *_import;
  NSButton *_save;
}

+ (FLPreferencesController *)sharedController;
- (void)showWindow;

@end
