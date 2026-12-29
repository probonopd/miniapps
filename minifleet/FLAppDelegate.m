/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLAppDelegate.h"
#import "FLMainWindowController.h"
#import "FLPreferencesController.h"
#import "FLSavedMessagesController.h"
#import "FLBrokerSettings.h"
#import <GNUstepBase/GNUstep.h>

@implementation FLAppDelegate

- (void)dealloc
{
  [[NSNotificationCenter defaultCenter] removeObserver: self];
  RELEASE(_mainWindowController);
  [super dealloc];
}

- (NSMenu *)addMenu: (NSString *)title to: (NSMenu *)mainMenu
{
  NSMenu *menu = AUTORELEASE([[NSMenu alloc] initWithTitle: title]);

  [mainMenu setSubmenu: menu forItem: [mainMenu addItemWithTitle: title action: NULL keyEquivalent: @""]];
  return menu;
}

- (void)addItem: (NSString *)title action: (SEL)action key: (NSString *)key to: (NSMenu *)menu
{
  /* All of these act on the device shown in the window. */
  [[menu addItemWithTitle: title action: action keyEquivalent: key] setTarget: _mainWindowController];
}

- (void)buildMainMenu
{
  /* The menu bar shows the title of the main menu unless it is the title of the application menu, the
     first one in it; so both carry the name of the app. */
  NSMenu *mainMenu = AUTORELEASE([[NSMenu alloc] initWithTitle: _(@"Fleet")]);
  NSMenu *menu;
  /* By position: which tabs there are depends on the device shown; the window puts their names in. */
  const NSUInteger tabCount = 6;
  NSUInteger i;

  menu = [self addMenu: _(@"Fleet") to: mainMenu];
  [[menu addItemWithTitle: _(@"About Fleet") action: @selector(orderFrontStandardAboutPanel:) keyEquivalent: @""]
    setTarget: NSApp];
  [menu addItem: [NSMenuItem separatorItem]];
  [[menu addItemWithTitle: _(@"Preferences...") action: @selector(showPreferences:) keyEquivalent: @","]
    setTarget: self];
  [menu addItem: [NSMenuItem separatorItem]];
  [menu addItemWithTitle: _(@"Hide Fleet") action: @selector(hide:) keyEquivalent: @"h"];
  [menu addItemWithTitle: _(@"Hide Others") action: @selector(hideOtherApplications:) keyEquivalent: @""];
  [menu addItemWithTitle: _(@"Show All") action: @selector(unhideAllApplications:) keyEquivalent: @""];
  [menu addItem: [NSMenuItem separatorItem]];
  [menu addItemWithTitle: _(@"Quit Fleet") action: @selector(terminate:) keyEquivalent: @"q"];

  menu = [self addMenu: _(@"Edit") to: mainMenu];
  [menu addItemWithTitle: _(@"Undo") action: @selector(undo:) keyEquivalent: @"z"];
  [menu addItemWithTitle: _(@"Redo") action: @selector(redo:) keyEquivalent: @"Z"];
  [menu addItem: [NSMenuItem separatorItem]];
  [menu addItemWithTitle: _(@"Cut") action: @selector(cut:) keyEquivalent: @"x"];
  [menu addItemWithTitle: _(@"Copy") action: @selector(copy:) keyEquivalent: @"c"];
  [menu addItemWithTitle: _(@"Paste") action: @selector(paste:) keyEquivalent: @"v"];
  [menu addItemWithTitle: _(@"Select All") action: @selector(selectAll:) keyEquivalent: @"a"];

  menu = [self addMenu: _(@"Device") to: mainMenu];
  [self addItem: _(@"Go to TV") action: @selector(goHome:) key: @"t" to: menu];
  [self addItem: _(@"Reload Playlist") action: @selector(reloadPlaylist:) key: @"" to: menu];
  [self addItem: _(@"Clear Message") action: @selector(clearMessage:) key: @"." to: menu];
  /* Capital: with Shift, as the plain letter minimizes the window. */
  [[menu addItemWithTitle: _(@"Saved Messages...") action: @selector(showSavedMessages:) keyEquivalent: @"M"]
    setTarget: self];
  [menu addItem: [NSMenuItem separatorItem]];
  [self addItem: _(@"Screen On") action: @selector(screenOn:) key: @"" to: menu];
  [self addItem: _(@"Screen Off") action: @selector(screenOff:) key: @"" to: menu];
  [menu addItem: [NSMenuItem separatorItem]];
  /* Capital: with Shift, as the plain letter is bold in text fields. */
  [self addItem: _(@"Babyphone") action: @selector(startBabyphone:) key: @"B" to: menu];
  [self addItem: _(@"Call from This Computer") action: @selector(startCall:) key: @"" to: menu];
  [self addItem: _(@"Set Up Calls...") action: @selector(showCallSetup:) key: @"" to: menu];
  [menu addItem: [NSMenuItem separatorItem]];
  [self addItem: _(@"Standby") action: @selector(standby:) key: @"" to: menu];
  [menu addItem: [NSMenuItem separatorItem]];
  [self addItem: _(@"Change MQTT Login...") action: @selector(showLoginChange:) key: @"" to: menu];
  [menu addItem: [NSMenuItem separatorItem]];
  [self addItem: _(@"Reconnect") action: @selector(reconnect:) key: @"r" to: menu];

  menu = [self addMenu: _(@"View") to: mainMenu];
  for (i = 0; i < tabCount; i++)
    {
      id <NSMenuItem> item = [menu addItemWithTitle: [NSString stringWithFormat: _(@"Tab %d"), (int)i + 1]
                                             action: @selector(selectTab:)
                                      keyEquivalent: [NSString stringWithFormat: @"%d", (int)i + 1]];

      [item setTarget: _mainWindowController];
      [item setTag: (NSInteger)i];
    }

  menu = [self addMenu: _(@"Window") to: mainMenu];
  [menu addItemWithTitle: _(@"Minimize") action: @selector(performMiniaturize:) keyEquivalent: @"m"];
  [menu addItemWithTitle: _(@"Zoom") action: @selector(performZoom:) keyEquivalent: @""];
  [menu addItemWithTitle: _(@"Close") action: @selector(performClose:) keyEquivalent: @"w"];
  [NSApp setWindowsMenu: menu];

  [NSApp setMainMenu: mainMenu];
}

- (void)applicationDidFinishLaunching: (NSNotification *)notification
{
  /* The menus target the window controller, so it has to exist first. */
  _mainWindowController = [[FLMainWindowController alloc] init];
  [self buildMainMenu];
  [[NSNotificationCenter defaultCenter] addObserver: self
                                           selector: @selector(settingsDidChange:)
                                               name: FLBrokerSettingsDidChangeNotification
                                             object: nil];
  [_mainWindowController showWindow];
  if (![[NSFileManager defaultManager] fileExistsAtPath: [FLBrokerSettings defaultPath]])
    {
      /* First start: there is nothing to show before the broker is known. */
      [self showPreferences: nil];
    }
}

- (void)showPreferences: (id)sender
{
  [[FLPreferencesController sharedController] showWindow];
}

- (void)showSavedMessages: (id)sender
{
  [[FLSavedMessagesController sharedController] setMainWindowController: _mainWindowController];
  [[FLSavedMessagesController sharedController] showWindow];
}

- (void)settingsDidChange: (NSNotification *)notification
{
  [_mainWindowController reconnect: nil];
}

- (NSApplicationTerminateReply)applicationShouldTerminate: (NSApplication *)application
{
  /* Quitting would end the minitunnel program wherever it is, also while a device switches its login; its sheet
     says when and how it can be stopped. */
  if ([_mainWindowController isChangingLogin])
    {
      NSBeep();
      return NSTerminateCancel;
    }
  /* Windows are not closed on the way out, so nothing else would tell the device. */
  [_mainWindowController hangUpCall];
  return NSTerminateNow;
}

- (BOOL)applicationShouldTerminateAfterLastWindowClosed: (NSApplication *)application
{
  return YES;
}

@end
