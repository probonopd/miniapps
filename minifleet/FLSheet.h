/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <AppKit/AppKit.h>

/**
 * A code-built panel that is shown as a sheet on a window: what the sheets of this app have in common.
 * The content view has its origin at the top left, so a subclass lays its rows out top-down.
 */
@interface FLSheet : NSObject
{
  NSPanel *_panel;
}

- (id)initWithTitle: (NSString *)title size: (NSSize)size;
- (NSPanel *)panel;

- (NSTextField *)text: (NSString *)string small: (BOOL)small;
- (NSTextField *)field;
- (NSTextField *)numberField;
- (NSButton *)button: (NSString *)title action: (SEL)action;
- (NSPopUpButton *)popUpPullingDown: (BOOL)pullsDown;

- (void)beginOnWindow: (NSWindow *)window;
- (void)endSheet;

/** The whole number in the field, nil when it is empty; `valid` is set to NO for anything else. */
- (NSNumber *)numberInField: (NSTextField *)field valid: (BOOL *)valid;

@end
