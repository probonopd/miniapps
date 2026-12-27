/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <AppKit/AppKit.h>
#import "FLPane.h"

@class FLMainWindowController;

/**
 * The window in which the saved messages are kept in order: add, change, remove, drag to another place,
 * and send one to the device that is selected in the main window.
 */
@interface FLSavedMessagesController : NSObject
{
  NSWindow *_window;
  NSTableView *_table;
  NSScrollView *_scroll;
  NSButton *_add;
  NSButton *_remove;
  NSButton *_send;
  NSButton *_options;
  NSTextField *_target;
  NSInteger _draggedRow;
  NSInteger _optionsRow;
  FLMainWindowController *_main;   /* not retained: it outlives this window */
}

+ (FLSavedMessagesController *)sharedController;
/** The window whose selected device the messages are sent to. */
- (void)setMainWindowController: (FLMainWindowController *)controller;
- (void)showWindow;

/** Appends one item for each saved message, tagged with its index and sending `action` to `target`;
    returns how many there are. */
+ (NSUInteger)addSavedMessagesToMenu: (NSMenu *)menu target: (id)target action: (SEL)action;

@end
