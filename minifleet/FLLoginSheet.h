/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLSheet.h"
#import "FLLoginChange.h"

/**
 * Asks for a new MQTT login for one device and shows how `minitunnel NAME set-login` gets on with it: the
 * steps as the command reports them, and at the end what it means for the device. The command does the
 * work and keeps the device reachable; this sheet starts it, shows it, and stops it only where that is safe.
 * Fleet's own login (Preferences) is never touched here.
 */
@interface FLLoginSheet : FLSheet <FLLoginChangeDelegate>
{
  NSString *_tool;
  NSString *_name;
  NSString *_deviceName;
  NSTextField *_server;
  NSTextField *_port;
  NSButton *_tls;
  NSTextField *_user;
  NSTextField *_password;
  NSTextField *_passphrase;
  NSTableView *_table;
  NSTextField *_result;
  NSTextField *_resultDetail;
  NSTextField *_cancelNote;
  NSButton *_testOnly;
  NSButton *_cancel;
  NSButton *_change;
  FLLoginChange *_run;
  BOOL _open;
}

/** For the device minitunnel knows as `name`, shown to the user as `deviceName`; `tool` is the minitunnel program. */
- (id)initWithTool: (NSString *)tool name: (NSString *)name deviceName: (NSString *)deviceName;
/** YES from -beginOnWindow: until the user closed it. */
- (BOOL)isOpen;
/** YES while the command runs. */
- (BOOL)isBusy;

/** What the Cancel button does at this moment, in words. */
+ (NSString *)noteForCancelEffect: (FLLoginCancelEffect)effect;
/** The outcome of a finished run in one sentence. */
+ (NSString *)summaryOfChange: (FLLoginChange *)change deviceName: (NSString *)deviceName;
+ (NSString *)titleOfStep: (NSString *)identifier;

@end
