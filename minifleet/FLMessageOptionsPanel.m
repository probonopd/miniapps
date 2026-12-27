/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLMessageOptionsPanel.h"
#import "FLPane.h"
#import <GNUstepBase/GNUstep.h>

/* Wide enough for the longest unit ("seconds (0: until a key is pressed)") in German. */
static const CGFloat FLOptionsWidth = 520.0;
static const CGFloat FLNumberWidth = 64.0;

@implementation FLMessageOptionsPanel

+ (FLMessageOptionsPanel *)sharedPanel
{
  static FLMessageOptionsPanel *shared = nil;

  if (shared == nil)
    {
      shared = [FLMessageOptionsPanel new];
    }
  return shared;
}

- (id)init
{
  NSArray *titles = [NSArray arrayWithObjects: _(@"Present:"), _(@"Stays on screen:"), _(@"Spoken:"),
                             _(@"Pause between:"), nil];
  NSArray *units = [NSArray arrayWithObjects: @"", _(@"seconds (0: until a key is pressed)"), _(@"times"),
                            _(@"seconds"), nil];
  NSMutableArray *labels = [NSMutableArray array];
  NSArray *controls;
  NSButton *reset, *cancel, *ok;
  NSTextField *note;
  CGFloat height, labelWidth, x, y, right = FLOptionsWidth - FL_CONTENT_SIDE_MARGIN;
  NSUInteger i;

  /* Four rows, the note, the line for a problem, the buttons. */
  height = FL_CONTENT_TOP_MARGIN + 4 * FL_ROW_PITCH + FL_SPACE_8 + FL_SMALL_LABEL_HEIGHT + FL_SPACE_8
    + FL_SMALL_LABEL_HEIGHT + FL_SPACE_16 + FL_BUTTON_HEIGHT + FL_CONTENT_BOTTOM_MARGIN;
  self = [super initWithTitle: _(@"Message Options") size: NSMakeSize(FLOptionsWidth, height)];
  if (self == nil)
    {
      return nil;
    }

  for (i = 0; i < [titles count]; i++)
    {
      NSTextField *label = [self text: [titles objectAtIndex: i] small: NO];

      [label setAlignment: NSRightTextAlignment];
      [labels addObject: label];
    }
  _mode = [self popUpPullingDown: NO];
  _showSeconds = [self numberField];
  _repeatCount = [self numberField];
  _pause = [self numberField];
  controls = [NSArray arrayWithObjects: _mode, _showSeconds, _repeatCount, _pause, nil];
  /* A code-built panel has no key view loop of its own; Tab has to walk the fields. */
  [_showSeconds setNextKeyView: _repeatCount];
  [_repeatCount setNextKeyView: _pause];
  [_pause setNextKeyView: _showSeconds];
  [_panel setInitialFirstResponder: _showSeconds];

  labelWidth = [FLPane widthOfLabels: labels];
  x = FL_CONTENT_SIDE_MARGIN + labelWidth + FL_SPACE_8;
  y = FL_CONTENT_TOP_MARGIN;
  for (i = 0; i < [controls count]; i++)
    {
      BOOL number = [[units objectAtIndex: i] length] > 0;
      CGFloat width = number ? FLNumberWidth : right - x;

      [[labels objectAtIndex: i] setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y + 3, labelWidth, FL_LABEL_HEIGHT)];
      [[controls objectAtIndex: i] setFrame: NSMakeRect(x, y, width, FL_FIELD_HEIGHT)];
      if (number)
        {
          [[self text: [units objectAtIndex: i] small: NO]
            setFrame: NSMakeRect(x + width + FL_SPACE_8, y + 3, right - x - width - FL_SPACE_8, FL_LABEL_HEIGHT)];
        }
      y += FL_ROW_PITCH;
    }
  y += FL_SPACE_8;
  note = [self text: _(@"An empty field leaves the choice to the device's own settings.") small: YES];
  [note setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y, right - FL_CONTENT_SIDE_MARGIN, FL_SMALL_LABEL_HEIGHT)];
  y += FL_SMALL_LABEL_HEIGHT + FL_SPACE_8;
  _problem = [self text: @"" small: YES];
  [_problem setTextColor: [NSColor redColor]];
  [_problem setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y, right - FL_CONTENT_SIDE_MARGIN, FL_SMALL_LABEL_HEIGHT)];
  y += FL_SMALL_LABEL_HEIGHT + FL_SPACE_16;

  reset = [self button: _(@"Reset") action: @selector(reset:)];
  cancel = [self button: _(@"Cancel") action: @selector(cancel:)];
  ok = [self button: _(@"OK") action: @selector(confirm:)];
  [ok setKeyEquivalent: @"\r"];
  [cancel setKeyEquivalent: @"\e"];
  [FLPane placeButtons: [NSArray arrayWithObjects: cancel, ok, nil] endingAt: right y: y];
  [reset setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y, [FLPane widthOfButton: reset], FL_BUTTON_HEIGHT)];
  return self;
}

+ (void)fillModePopUp: (NSPopUpButton *)popUp device: (FLDevice *)device
{
  NSArray *modes = [FLMessageOptions modes];
  id mode = [[device settings] objectForKey: @"message_mode"];
  NSInteger selected = [popUp indexOfSelectedItem];
  NSUInteger i;

  [popUp removeAllItems];
  if ([modes containsObject: mode])
    {
      [popUp addItemWithTitle: [NSString stringWithFormat: _(@"As set on the device (%@)"),
                                         [FLMessageOptions titleOfMode: mode]]];
    }
  else
    {
      [popUp addItemWithTitle: [FLMessageOptions titleOfMode: nil]];
    }
  for (i = 0; i < [modes count]; i++)
    {
      [popUp addItemWithTitle: [FLMessageOptions titleOfMode: [modes objectAtIndex: i]]];
    }
  /* A device without speech shows such a message instead: the choice would be ignored. */
  [popUp setAutoenablesItems: NO];
  for (i = 2; i < (NSUInteger)[popUp numberOfItems]; i++)
    {
      [[popUp itemAtIndex: (NSInteger)i] setEnabled: device == nil || [device supportsSpeech]];
    }
  /* Filled again whenever the device's settings may have changed: the choice made stays. */
  if (selected > 0)
    {
      [popUp selectItemAtIndex: selected];
    }
}

+ (void)selectMode: (NSString *)mode inPopUp: (NSPopUpButton *)popUp
{
  NSUInteger index = mode != nil ? [[FLMessageOptions modes] indexOfObject: mode] : NSNotFound;

  [popUp selectItemAtIndex: index == NSNotFound ? 0 : (NSInteger)index + 1];
}

+ (NSString *)modeOfPopUp: (NSPopUpButton *)popUp
{
  NSInteger index = [popUp indexOfSelectedItem];

  return index > 0 ? [[FLMessageOptions modes] objectAtIndex: (NSUInteger)index - 1] : (NSString *)nil;
}

/* What the device does when a field stays empty, as far as its settings tell. */
- (void)showHintsOfDevice: (FLDevice *)device
{
  NSDictionary *settings = [device settings];
  NSArray *keys = [NSArray arrayWithObjects: @"message_seconds", @"speech_repeat", @"speech_pause", nil];
  NSArray *fields = [NSArray arrayWithObjects: _showSeconds, _repeatCount, _pause, nil];
  NSUInteger i;

  [FLMessageOptionsPanel fillModePopUp: _mode device: device];
  [_mode selectItemAtIndex: 0];
  for (i = 0; i < [keys count]; i++)
    {
      id value = [settings objectForKey: [keys objectAtIndex: i]];

      [[[fields objectAtIndex: i] cell] setPlaceholderString:
        [value isKindOfClass: [NSNumber class]] ? [value stringValue] : (NSString *)@""];
    }
}

- (void)showOptions: (FLMessageOptions *)options
{
  [FLMessageOptionsPanel selectMode: [options mode] inPopUp: _mode];
  [_showSeconds setStringValue: [options showSeconds] != nil ? [[options showSeconds] stringValue] : (NSString *)@""];
  [_repeatCount setStringValue: [options repeatCount] != nil ? [[options repeatCount] stringValue] : (NSString *)@""];
  [_pause setStringValue: [options pause] != nil ? [[options pause] stringValue] : (NSString *)@""];
  [_problem setStringValue: @""];
}

- (void)beginSheetForWindow: (NSWindow *)window
                    options: (FLMessageOptions *)options
                     device: (FLDevice *)device
                     target: (id)target
                     action: (SEL)action
{
  _target = target;
  _action = action;
  [self showHintsOfDevice: device];
  [self showOptions: options];
  [_panel makeFirstResponder: _showSeconds];
  [self beginOnWindow: window];
}

- (void)reset: (id)sender
{
  [self showOptions: [FLMessageOptions options]];
}

- (void)cancel: (id)sender
{
  [self endSheet];
}

- (void)confirm: (id)sender
{
  FLMessageOptions *options = [FLMessageOptions options];
  BOOL valid = YES;

  /* A value still being typed belongs to the answer. */
  [_panel makeFirstResponder: nil];
  [options setMode: [FLMessageOptionsPanel modeOfPopUp: _mode]];
  [options setShowSeconds: [self numberInField: _showSeconds valid: &valid]];
  [options setRepeatCount: [self numberInField: _repeatCount valid: &valid]];
  [options setPause: [self numberInField: _pause valid: &valid]];
  if (!valid)
    {
      [_problem setStringValue: _(@"The number fields take whole numbers, or stay empty.")];
      return;
    }
  if ([options validationProblem] != nil)
    {
      [_problem setStringValue: [options validationProblem]];
      return;
    }
  [self endSheet];
  [_target performSelector: _action withObject: options];
}

@end
