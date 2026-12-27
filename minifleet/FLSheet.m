/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLSheet.h"
#import "FLPane.h"
#import "FLMessageOptions.h"
#import <GNUstepBase/GNUstep.h>

@implementation FLSheet

- (id)initWithTitle: (NSString *)title size: (NSSize)size
{
  self = [super init];
  if (self != nil)
    {
      NSRect frame = NSMakeRect(0, 0, size.width, size.height);

      _panel = [[NSPanel alloc] initWithContentRect: frame
                                          styleMask: NSTitledWindowMask
                                            backing: NSBackingStoreBuffered
                                              defer: NO];
      [_panel setTitle: title];
      [_panel setReleasedWhenClosed: NO];
      [_panel setContentView: AUTORELEASE([[FLPaneView alloc] initWithFrame: frame])];
    }
  return self;
}

- (void)dealloc
{
  RELEASE(_panel);
  [super dealloc];
}

- (NSPanel *)panel
{
  return _panel;
}

- (NSTextField *)text: (NSString *)string small: (BOOL)small
{
  return [FLPane staticText: string small: small inView: [_panel contentView]];
}

- (NSTextField *)field
{
  return [FLPane fieldInView: [_panel contentView]];
}

- (NSTextField *)numberField
{
  NSTextField *field = [self field];

  [field setAlignment: NSRightTextAlignment];
  return field;
}

- (NSButton *)button: (NSString *)title action: (SEL)action
{
  NSButton *button = AUTORELEASE([[NSButton alloc] initWithFrame: NSZeroRect]);

  [button setTitle: title];
  [button setBezelStyle: NSRoundedBezelStyle];
  [button setFont: [NSFont systemFontOfSize: 13]];
  [button setTarget: self];
  [button setAction: action];
  [[_panel contentView] addSubview: button];
  return button;
}

- (NSPopUpButton *)popUpPullingDown: (BOOL)pullsDown
{
  return [FLPane popUpPullingDown: pullsDown inView: [_panel contentView]];
}

- (void)beginOnWindow: (NSWindow *)window
{
  [NSApp beginSheet: _panel modalForWindow: window modalDelegate: nil didEndSelector: NULL contextInfo: NULL];
}

- (void)endSheet
{
  [NSApp endSheet: _panel];
  [_panel orderOut: self];
}

- (NSNumber *)numberInField: (NSTextField *)field valid: (BOOL *)valid
{
  NSNumber *number = [FLMessageOptions wholeNumberInText: [field stringValue]];

  if (number == nil
      && [[[field stringValue] stringByTrimmingCharactersInSet: [NSCharacterSet whitespaceCharacterSet]] length] > 0)
    {
      *valid = NO;
    }
  return number;
}

@end
