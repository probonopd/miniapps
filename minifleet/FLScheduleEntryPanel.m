/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLScheduleEntryPanel.h"
#import "FLMessageOptionsPanel.h"
#import "FLSavedMessages.h"
#import "FLSavedMessagesController.h"
#import "FLPane.h"
#import "FLMetrics.h"
#import <GNUstepBase/GNUstep.h>

static const CGFloat FLEntryWidth = 580.0;
static const CGFloat FLTimeWidth = 64.0;

@implementation FLScheduleEntryPanel

+ (FLScheduleEntryPanel *)sharedPanel
{
  static FLScheduleEntryPanel *shared = nil;

  if (shared == nil)
    {
      shared = [FLScheduleEntryPanel new];
    }
  return shared;
}

- (id)init
{
  NSArray *titles = [NSArray arrayWithObjects: _(@"Message:"), _(@"Present:"), _(@"From:"), _(@"Every:"), nil];
  NSMutableArray *labels = [NSMutableArray array];
  NSTextField *until, *untilNote, *minutes, *note;
  CGFloat labelWidth, x, y, column, width, right = FLEntryWidth - FL_CONTENT_SIDE_MARGIN;
  /* Six rows, the sentence, the note, two lines for a problem (what a device answers can be long), the
     buttons. */
  CGFloat height = FL_CONTENT_TOP_MARGIN + 6 * FL_ROW_PITCH + 3 * (FL_SMALL_LABEL_HEIGHT + FL_SPACE_8) + FL_SMALL_LABEL_HEIGHT
    + FL_SPACE_16 + FL_BUTTON_HEIGHT + FL_CONTENT_BOTTOM_MARGIN;
  NSUInteger i;

  self = [super initWithTitle: _(@"Scheduled Message") size: NSMakeSize(FLEntryWidth, height)];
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
  labelWidth = [FLPane widthOfLabels: labels];
  x = FL_CONTENT_SIDE_MARGIN + labelWidth + FL_SPACE_8;
  y = FL_CONTENT_TOP_MARGIN;

  _message = [self field];
  [_message setDelegate: (id)self];
  _saved = [self popUpPullingDown: YES];
  _mode = [self popUpPullingDown: NO];
  [_mode setTarget: self];
  [_mode setAction: @selector(takeMode:)];
  _optionsChange = [self button: _(@"Options...") action: @selector(changeOptions:)];
  /* The pull-down's title shares its width with the arrow. */
  [_saved addItemWithTitle: _(@"Saved")];
  column = MAX([FLPane widthOfButton: _optionsChange], [FLPane widthOfButton: _saved] + FL_SPACE_16);

  [[labels objectAtIndex: 0] setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y + 3, labelWidth, FL_LABEL_HEIGHT)];
  [_message setFrame: NSMakeRect(x, y, right - column - FL_BUTTON_INTERSPACE - x, FL_FIELD_HEIGHT)];
  [_saved setFrame: NSMakeRect(right - column, y + 1, column, FL_BUTTON_HEIGHT)];
  y += FL_ROW_PITCH;

  [[labels objectAtIndex: 1] setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y + 3, labelWidth, FL_LABEL_HEIGHT)];
  /* The whole row: its longest title names the device's own setting, and is longer still in German. */
  [_mode setFrame: NSMakeRect(x, y, right - x, FL_FIELD_HEIGHT)];
  y += FL_ROW_PITCH;
  [_optionsChange setFrame: NSMakeRect(x, y + 1, column, FL_BUTTON_HEIGHT)];
  _optionsSummary = [self text: @"" small: YES];
  [_optionsSummary setFrame: NSMakeRect(x + column + FL_SPACE_8, y + 5, right - x - column - FL_SPACE_8, FL_SMALL_LABEL_HEIGHT)];
  y += FL_ROW_PITCH;

  [[labels objectAtIndex: 2] setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y + 3, labelWidth, FL_LABEL_HEIGHT)];
  _from = [self numberField];
  [_from setDelegate: (id)self];
  [_from setFrame: NSMakeRect(x, y, FLTimeWidth, FL_FIELD_HEIGHT)];
  until = [self text: _(@"until") small: NO];
  [until sizeToFit];
  width = NSWidth([until frame]);
  [until setFrame: NSMakeRect(x + FLTimeWidth + FL_SPACE_8, y + 3, width, FL_LABEL_HEIGHT)];
  _last = [self numberField];
  [_last setDelegate: (id)self];
  [_last setFrame: NSMakeRect(NSMaxX([until frame]) + FL_SPACE_8, y, FLTimeWidth, FL_FIELD_HEIGHT)];
  /* Said next to the field, because elsewhere an end time often means "before". */
  untilNote = [self text: _(@"(this time included)") small: NO];
  [untilNote setFrame: NSMakeRect(NSMaxX([_last frame]) + FL_SPACE_8, y + 3, right - NSMaxX([_last frame]) - FL_SPACE_8,
                                  FL_LABEL_HEIGHT)];
  y += FL_ROW_PITCH;

  [[labels objectAtIndex: 3] setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y + 3, labelWidth, FL_LABEL_HEIGHT)];
  _every = [self numberField];
  [_every setDelegate: (id)self];
  [_every setFrame: NSMakeRect(x, y, FLTimeWidth, FL_FIELD_HEIGHT)];
  minutes = [self text: _(@"minutes") small: NO];
  [minutes setFrame: NSMakeRect(x + FLTimeWidth + FL_SPACE_8, y + 3, right - x - FLTimeWidth - FL_SPACE_8, FL_LABEL_HEIGHT)];
  y += FL_ROW_PITCH;

  _enabled = [self button: _(@"On") action: @selector(fieldsChanged:)];
  [_enabled setButtonType: NSSwitchButton];
  [_enabled setBezelStyle: NSRegularSquareBezelStyle];
  [_enabled setFrame: NSMakeRect(x, y + 2, right - x, FL_CHECKBOX_HEIGHT)];
  y += FL_ROW_PITCH;

  _summary = [self text: @"" small: YES];
  [_summary setTextColor: [NSColor controlTextColor]];
  [_summary setFrame: NSMakeRect(x, y, right - x, FL_SMALL_LABEL_HEIGHT)];
  y += FL_SMALL_LABEL_HEIGHT + FL_SPACE_8;
  note = [self text: _(@"The device runs it by its own clock, once its TV app has been started.") small: YES];
  [note setFrame: NSMakeRect(x, y, right - x, FL_SMALL_LABEL_HEIGHT)];
  y += FL_SMALL_LABEL_HEIGHT + FL_SPACE_8;
  _problem = [self text: @"" small: YES];
  [_problem setTextColor: [NSColor redColor]];
  [_problem setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y, right - FL_CONTENT_SIDE_MARGIN, 2 * FL_SMALL_LABEL_HEIGHT)];
  y += 2 * FL_SMALL_LABEL_HEIGHT + FL_SPACE_16;

  _sendNow = [self button: _(@"Send Now") action: @selector(sendNow:)];
  _cancel = [self button: _(@"Cancel") action: @selector(cancel:)];
  _save = [self button: _(@"Save") action: @selector(save:)];
  [_save setKeyEquivalent: @"\r"];
  [_cancel setKeyEquivalent: @"\e"];
  [FLPane placeButtons: [NSArray arrayWithObjects: _cancel, _save, nil] endingAt: right y: y];
  [_sendNow setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y, [FLPane widthOfButton: _sendNow], FL_BUTTON_HEIGHT)];

  /* A code-built panel has no key view loop of its own; Tab has to walk the fields. */
  [_message setNextKeyView: _from];
  [_from setNextKeyView: _last];
  [_last setNextKeyView: _every];
  [_every setNextKeyView: _message];
  [_panel setInitialFirstResponder: _message];
  return self;
}

- (void)dealloc
{
  RELEASE(_shown);
  RELEASE(_options);
  RELEASE(_device);
  [super dealloc];
}

- (FLDevice *)device
{
  return _device;
}

- (void)rebuildSavedMenu
{
  [_saved removeAllItems];
  /* A pull-down shows its first item as its title. */
  [_saved addItemWithTitle: _(@"Saved")];
  [FLSavedMessagesController addSavedMessagesToMenu: [_saved menu] target: self action: @selector(pickSaved:)];
  [_saved setEnabled: [_saved numberOfItems] > 1];
}

- (void)takeOptions: (FLMessageOptions *)options
{
  ASSIGNCOPY(_options, options);
  [FLMessageOptionsPanel selectMode: [_options mode] inPopUp: _mode];
  [_optionsSummary setStringValue: [_options timingSummary]];
}

- (void)takeMode: (id)sender
{
  [_options setMode: [FLMessageOptionsPanel modeOfPopUp: _mode]];
}

- (void)changeOptions: (id)sender
{
  [[FLMessageOptionsPanel sharedPanel] beginSheetForWindow: _panel
                                                   options: _options
                                                    device: _device
                                                    target: self
                                                    action: @selector(takeOptions:)];
}

- (void)pickSaved: (id)sender
{
  NSArray *messages = [[FLSavedMessages sharedMessages] messages];
  NSInteger index = [sender tag];

  if (index >= 0 && index < (NSInteger)[messages count])
    {
      [_message setStringValue: [messages objectAtIndex: (NSUInteger)index]];
      [self takeOptions: [[FLSavedMessages sharedMessages] optionsAtIndex: (NSUInteger)index]];
      [self fieldsChanged: nil];
    }
}

/* The entry the fields describe, whether the device would take it or not; nil when a field is no time or
   number at all. Only what differs from what was shown is written, so that an entry keeps the form it has
   on the device wherever the user left it alone. */
- (FLScheduleEntry *)entryFromFields
{
  FLScheduleEntry *entry = AUTORELEASE([_shown copy]);
  int from = [FLScheduleEntry minuteOfTimeText: [_from stringValue]];
  int last = [FLScheduleEntry minuteOfTimeText: [_last stringValue]];
  BOOL valid = YES;
  NSNumber *every = [self numberInField: _every valid: &valid];

  if (from < 0 || last < 0 || !valid || every == nil)
    {
      return nil;
    }
  if (![[_message stringValue] isEqualToString: [_shown text]])
    {
      [entry setText: [_message stringValue]];
    }
  if (from != [_shown fromMinute])
    {
      [entry setFromMinute: from];
    }
  if (last != [_shown lastMinute])
    {
      [entry setLastMinute: last];
    }
  if ([every intValue] != [_shown every])
    {
      [entry setEvery: [every intValue]];
    }
  if (([_enabled state] == NSOnState) != [_shown isEnabled])
    {
      [entry setEnabled: [_enabled state] == NSOnState];
    }
  if (![_options isEqual: [_shown options]])
    {
      [entry setOptions: _options];
    }
  return entry;
}

- (void)fieldsChanged: (id)sender
{
  FLScheduleEntry *entry = [self entryFromFields];

  [_summary setStringValue: entry != nil ? [entry whenSummary] : (NSString *)@""];
  [_problem setStringValue: @""];
}

- (void)controlTextDidChange: (NSNotification *)notification
{
  [self fieldsChanged: nil];
}

- (void)beginSheetForWindow: (NSWindow *)window
                      entry: (FLScheduleEntry *)entry
                      isNew: (BOOL)isNew
                     device: (FLDevice *)device
                     target: (id)target
                 saveAction: (SEL)saveAction
                 sendAction: (SEL)sendAction
{
  _target = target;
  _saveAction = saveAction;
  _sendAction = sendAction;
  ASSIGN(_device, device);
  ASSIGNCOPY(_shown, entry);
  [_panel setTitle: isNew ? _(@"New Scheduled Message") : _(@"Scheduled Message")];
  [_save setTitle: isNew ? _(@"Add") : _(@"Save")];
  [self rebuildSavedMenu];
  [FLMessageOptionsPanel fillModePopUp: _mode device: device];
  [self takeOptions: [entry options]];
  [_message setStringValue: [entry text]];
  [_from setStringValue: [entry fromMinute] >= 0 ? [FLScheduleEntry timeTextOfMinute: [entry fromMinute]] : (NSString *)@""];
  [_last setStringValue: [entry lastMinute] >= 0 ? [FLScheduleEntry timeTextOfMinute: [entry lastMinute]] : (NSString *)@""];
  [_every setIntValue: [entry every]];
  [_enabled setState: [entry isEnabled] ? NSOnState : NSOffState];
  [self setBusy: NO];
  [self fieldsChanged: nil];
  [_panel makeFirstResponder: _message];
  [self beginOnWindow: window];
}

- (FLScheduleEntry *)entry
{
  FLScheduleEntry *entry;

  /* A value still being typed belongs to the answer. */
  [_panel makeFirstResponder: nil];
  entry = [self entryFromFields];
  if (entry == nil)
    {
      [self showProblem: [FLScheduleEntry minuteOfTimeText: [_from stringValue]] < 0
                           || [FLScheduleEntry minuteOfTimeText: [_last stringValue]] < 0
                         ? _(@"Times are written like 11:00 or 7:30.")
                         : _(@"The interval is a whole number of minutes.")];
      return nil;
    }
  if ([entry validationProblem] != nil)
    {
      [self showProblem: [entry validationProblem]];
      return nil;
    }
  return entry;
}

- (void)showProblem: (NSString *)problem
{
  [_problem setStringValue: problem != nil ? problem : (NSString *)@""];
}

- (void)setBusy: (BOOL)busy
{
  NSArray *controls = [NSArray arrayWithObjects: _message, _saved, _mode, _optionsChange, _from, _last, _every,
                               _enabled, _sendNow, _save, nil];
  NSUInteger i;

  for (i = 0; i < [controls count]; i++)
    {
      [[controls objectAtIndex: i] setEnabled: !busy];
    }
  if (!busy)
    {
      [_saved setEnabled: [_saved numberOfItems] > 1];
    }
}

- (BOOL)isOpen
{
  return [_panel isVisible];
}

- (void)close
{
  [self endSheet];
}

- (void)cancel: (id)sender
{
  [self endSheet];
}

- (void)save: (id)sender
{
  [_target performSelector: _saveAction withObject: self];
}

- (void)sendNow: (id)sender
{
  [_target performSelector: _sendAction withObject: self];
}

@end
