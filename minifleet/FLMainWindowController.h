/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <AppKit/AppKit.h>
#import "FLFleet.h"
#import "FLMQTTClient.h"
#import "FLPane.h"

@class FLNowPane;

#import "FLCallWindowController.h"
#import "FLLoginSheet.h"

/**
 * The one window: the devices on the left, the selected device on the right. The connection to the broker
 * belongs to this window and exists only while it is open.
 */
@interface FLMainWindowController : NSObject <FLCallPublisher, FLPaneHost, FLMQTTClientDelegate>
{
  NSWindow *_window;
  NSTableView *_deviceTable;
  NSScrollView *_deviceScroll;
  NSBox *_sidebarLine;
  NSBox *_statusLine;
  NSTextField *_status;
  NSTextField *_name;
  NSTextField *_summary;
  NSTextField *_placeholder;
  NSProgressIndicator *_spinner;
  BOOL _waitingForDevices;    /* just connected: retained messages may still be on their way */
  NSTabView *_tabs;
  NSArray *_panes;
  FLNowPane *_nowPane;
  FLFleet *_fleet;
  FLMQTTClient *_client;
  FLCallWindowController *_callWindow;
  FLCallSetupSheet *_callSetup;
  FLLoginSheet *_loginSheet;
  NSDictionary *_loginNames;
  NSDate *_loginNamesDate;
  NSString *_selectedTopic;
  NSString *_connectionProblem;
  NSString *_notice;
  NSTimer *_clock;
  BOOL _refreshPending;
  BOOL _reloadingTable;
}

- (void)showWindow;
/** The device shown at the right, or nil. */
- (FLDevice *)selectedDevice;
/** Drops the connection and makes a new one with the settings file as it is now. */
- (void)reconnect: (id)sender;
/** Hangs up an open call and gives the message time to leave; for before the connection or the app ends. */
- (void)hangUpCall;

/* Device menu. */
- (void)goHome: (id)sender;
- (void)reloadPlaylist: (id)sender;
- (void)clearMessage: (id)sender;
- (void)screenOn: (id)sender;
- (void)screenOff: (id)sender;
- (void)standby: (id)sender;
/* A call from this computer to the selected device (FLCall). */
- (void)startBabyphone: (id)sender;
- (void)startCall: (id)sender;
- (void)showCallSetup: (id)sender;
/* A new MQTT login for the selected device, through the minitunnel program (FLLoginChange). */
- (void)showLoginChange: (id)sender;
/** YES while that program runs: ending the app now would end it at a point nobody chose. */
- (BOOL)isChangingLogin;
/* View menu: the sender's tag is the tab's index. */
- (void)selectTab: (id)sender;

@end
