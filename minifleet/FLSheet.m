/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLSheet.h"
#import "FLPane.h"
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
  NSTextField *label = AUTORELEASE([[NSTextField alloc] initWithFrame: NSZeroRect]);

  [label setStringValue: string];
  [label setBezeled: NO];
  [label setDrawsBackground: NO];
  [label setEditable: NO];
  [label setSelectable: NO];
  [label setFont: [NSFont systemFontOfSize: small ? 11 : 13]];
  if (small)
    {
      [label setTextColor: [NSColor disabledControlTextColor]];
    }
  [[_panel contentView] addSubview: label];
  return label;
}

- (NSTextField *)field
{
  NSTextField *field = AUTORELEASE([[NSTextField alloc] initWithFrame: NSZeroRect]);

  [field setFont: [NSFont systemFontOfSize: 13]];
  [[_panel contentView] addSubview: field];
  return field;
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
  NSPopUpButton *popUp = AUTORELEASE([[NSPopUpButton alloc] initWithFrame: NSZeroRect pullsDown: pullsDown]);

  [popUp setFont: [NSFont systemFontOfSize: 13]];
  [[_panel contentView] addSubview: popUp];
  return popUp;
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
  NSString *text = [[field stringValue] stringByTrimmingCharactersInSet: [NSCharacterSet whitespaceCharacterSet]];
  NSScanner *scanner = [NSScanner scannerWithString: text];
  int number = 0;

  if ([text length] == 0)
    {
      return nil;
    }
  if (![scanner scanInt: &number] || ![scanner isAtEnd])
    {
      *valid = NO;
      return nil;
    }
  return [NSNumber numberWithInt: number];
}

@end
