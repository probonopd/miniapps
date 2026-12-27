/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLScheduleEntryPanel.h"
#import "FLSavedMessages.h"
#import "FLSavedMessagesController.h"
#import "FLPane.h"
#import "FLMetrics.h"
#import <GNUstepBase/GNUstep.h>

static const CGFloat FLEntryWidth = 580.0;
static const CGFloat FLTimeWidth = 64.0;
/* What the minutes field of a radio entry holds until the user says how long. */
static const int FLDefaultRadioMinutes = 30;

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

/* The labels of the rows, in the order of _labels. */
enum { FLLabelAction, FLLabelMessage, FLLabelStation, FLLabelFor, FLLabelFrom, FLLabelEvery };

- (id)init
{
  NSArray *titles = [NSArray arrayWithObjects: _(@"Action:"), _(@"Message:"), _(@"Station:"), _(@"For:"), _(@"From:"),
                             _(@"Every:"), nil];
  NSMutableArray *labels = [NSMutableArray array];
  NSUInteger i;

  self = [super initWithTitle: _(@"Scheduled Message") size: NSMakeSize(FLEntryWidth, FLEntryWidth)];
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
  _labels = [labels copy];
  _presentation = [[FLMessageOptionsFields alloc] initInView: [_panel contentView]];
  [_presentation setTarget: self action: @selector(fieldsChanged:)];
  _labelWidth = [FLPane widthOfLabels: [labels arrayByAddingObjectsFromArray: [_presentation labels]]];
  /* No row is cut, in any language: the sheet is as wide as its longest row. */
  _width = MAX(FLEntryWidth, FL_CONTENT_SIDE_MARGIN + _labelWidth + FL_SPACE_8 + [_presentation widthOfControls]
               + FL_CONTENT_SIDE_MARGIN);

  _action = [self popUpPullingDown: NO];
  [_action setTarget: self];
  [_action setAction: @selector(actionChanged:)];
  _message = [self field];
  [_message setDelegate: (id)self];
  _saved = [self popUpPullingDown: YES];
  /* The pull-down's title shares its width with the arrow. */
  [_saved addItemWithTitle: _(@"Saved")];
  _station = [self popUpPullingDown: NO];
  [_station setTarget: self];
  [_station setAction: @selector(fieldsChanged:)];
  _minutes = [self numberField];
  [_minutes setDelegate: (id)self];
  _minutesUnit = [self text: _(@"minutes, then the device turns off") small: NO];
  _offNote = [self text: _(@"Like the power button on its screen.") small: NO];
  _from = [self numberField];
  [_from setDelegate: (id)self];
  _until = [self text: _(@"until") small: NO];
  _last = [self numberField];
  [_last setDelegate: (id)self];
  /* Said next to the field, because elsewhere an end time often means "before". */
  _untilNote = [self text: _(@"(this time included)") small: NO];
  _every = [self numberField];
  [_every setDelegate: (id)self];
  _everyUnit = [self text: _(@"minutes") small: NO];
  _enabled = [self button: _(@"On") action: @selector(fieldsChanged:)];
  [_enabled setButtonType: NSSwitchButton];
  [_enabled setBezelStyle: NSRegularSquareBezelStyle];
  _summary = [self text: @"" small: YES];
  [_summary setTextColor: [NSColor controlTextColor]];
  _note = [self text: _(@"The device runs it by its own clock, once its TV app has been started.") small: YES];
  _problem = [self text: @"" small: YES];
  [_problem setTextColor: [NSColor redColor]];
  _sendNow = [self button: _(@"Send Now") action: @selector(sendNow:)];
  _cancel = [self button: _(@"Cancel") action: @selector(cancel:)];
  _save = [self button: _(@"Save") action: @selector(save:)];
  [_save setKeyEquivalent: @"\r"];
  [_cancel setKeyEquivalent: @"\e"];
  return self;
}

- (NSString *)chosenAction
{
  NSString *action = [[_action selectedItem] representedObject];

  return action != nil ? action : FLScheduleActionMessage;
}

/* A code-built panel has no key view loop of its own; Tab has to walk the fields that are there. */
- (void)linkKeyViews: (NSArray *)views
{
  NSUInteger i;

  for (i = 0; i < [views count]; i++)
    {
      [[views objectAtIndex: i] setNextKeyView: [views objectAtIndex: (i + 1) % [views count]]];
    }
  [_panel setInitialFirstResponder: [views objectAtIndex: 0]];
}

/* Places the rows the chosen action has and gives the sheet their height: each action has rows of its own
   between what it is and when it runs, and rows left empty for another action's would look unfinished. */
- (void)layout
{
  NSString *action = [self chosenAction];
  BOOL message = [action isEqualToString: FLScheduleActionMessage];
  BOOL radio = [action isEqualToString: FLScheduleActionRadio];
  BOOL off = [action isEqualToString: FLScheduleActionOff];
  NSMutableArray *keyViews = [NSMutableArray array];
  CGFloat x = FL_CONTENT_SIDE_MARGIN + _labelWidth + FL_SPACE_8;
  CGFloat right = _width - FL_CONTENT_SIDE_MARGIN;
  CGFloat y = FL_CONTENT_TOP_MARGIN, column, width;
  int rows = (_offersActions ? 1 : 0) + (message ? 4 : radio ? 2 : 1) + 3;
  /* The rows, the sentence, the note, two lines for a problem (what a device answers can be long), the
     buttons. */
  CGFloat height = FL_CONTENT_TOP_MARGIN + rows * FL_ROW_PITCH + 3 * (FL_SMALL_LABEL_HEIGHT + FL_SPACE_8)
    + FL_SMALL_LABEL_HEIGHT + FL_SPACE_16 + FL_BUTTON_HEIGHT + FL_CONTENT_BOTTOM_MARGIN;
  NSRect frame = [_panel frameRectForContentRect: NSMakeRect(0, 0, _width, height)];

  /* An open sheet hangs from its top edge, which therefore stays where it is. */
  frame.origin.x = NSMinX([_panel frame]);
  frame.origin.y = NSMaxY([_panel frame]) - NSHeight(frame);
  [_panel setFrame: frame display: [_panel isVisible]];

  [[_labels objectAtIndex: FLLabelAction] setHidden: !_offersActions];
  [_action setHidden: !_offersActions];
  if (_offersActions)
    {
      [[_labels objectAtIndex: FLLabelAction] setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y + 3, _labelWidth, FL_LABEL_HEIGHT)];
      [_action setFrame: NSMakeRect(x, y + 1, right - x, FL_BUTTON_HEIGHT)];
      y += FL_ROW_PITCH;
    }

  [[_labels objectAtIndex: FLLabelMessage] setHidden: !message];
  [_message setHidden: !message];
  [_saved setHidden: !message];
  [_presentation setHidden: !message];
  [_sendNow setHidden: !message];
  [[_labels objectAtIndex: FLLabelStation] setHidden: !radio];
  [_station setHidden: !radio];
  [[_labels objectAtIndex: FLLabelFor] setHidden: !radio];
  [_minutes setHidden: !radio];
  [_minutesUnit setHidden: !radio];
  [_offNote setHidden: !off];
  if (message)
    {
      column = [FLPane widthOfButton: _saved] + FL_SPACE_16;
      [[_labels objectAtIndex: FLLabelMessage] setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y + 3, _labelWidth, FL_LABEL_HEIGHT)];
      [_message setFrame: NSMakeRect(x, y, right - column - FL_BUTTON_INTERSPACE - x, FL_FIELD_HEIGHT)];
      [_saved setFrame: NSMakeRect(right - column, y + 1, column, FL_BUTTON_HEIGHT)];
      y += FL_ROW_PITCH;
      y = [_presentation layoutAtY: y
                            labelX: FL_CONTENT_SIDE_MARGIN
                        labelWidth: _labelWidth
                         modeRight: NSMaxX([_message frame])
                             right: right];
      [keyViews addObject: _message];
      [keyViews addObjectsFromArray: [_presentation keyViews]];
    }
  else if (radio)
    {
      [[_labels objectAtIndex: FLLabelStation] setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y + 3, _labelWidth, FL_LABEL_HEIGHT)];
      [_station setFrame: NSMakeRect(x, y + 1, right - x, FL_BUTTON_HEIGHT)];
      y += FL_ROW_PITCH;
      [[_labels objectAtIndex: FLLabelFor] setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y + 3, _labelWidth, FL_LABEL_HEIGHT)];
      [_minutes setFrame: NSMakeRect(x, y, FLTimeWidth, FL_FIELD_HEIGHT)];
      [_minutesUnit setFrame: NSMakeRect(x + FLTimeWidth + FL_SPACE_8, y + 3, right - x - FLTimeWidth - FL_SPACE_8, FL_LABEL_HEIGHT)];
      y += FL_ROW_PITCH;
      [keyViews addObject: _minutes];
    }
  else
    {
      [_offNote setFrame: NSMakeRect(x, y + 3, right - x, FL_LABEL_HEIGHT)];
      y += FL_ROW_PITCH;
    }

  [[_labels objectAtIndex: FLLabelFrom] setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y + 3, _labelWidth, FL_LABEL_HEIGHT)];
  [_from setFrame: NSMakeRect(x, y, FLTimeWidth, FL_FIELD_HEIGHT)];
  [_until sizeToFit];
  width = NSWidth([_until frame]);
  [_until setFrame: NSMakeRect(x + FLTimeWidth + FL_SPACE_8, y + 3, width, FL_LABEL_HEIGHT)];
  [_last setFrame: NSMakeRect(NSMaxX([_until frame]) + FL_SPACE_8, y, FLTimeWidth, FL_FIELD_HEIGHT)];
  [_untilNote setFrame: NSMakeRect(NSMaxX([_last frame]) + FL_SPACE_8, y + 3, right - NSMaxX([_last frame]) - FL_SPACE_8,
                                   FL_LABEL_HEIGHT)];
  y += FL_ROW_PITCH;

  [[_labels objectAtIndex: FLLabelEvery] setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y + 3, _labelWidth, FL_LABEL_HEIGHT)];
  [_every setFrame: NSMakeRect(x, y, FLTimeWidth, FL_FIELD_HEIGHT)];
  [_everyUnit setFrame: NSMakeRect(x + FLTimeWidth + FL_SPACE_8, y + 3, right - x - FLTimeWidth - FL_SPACE_8, FL_LABEL_HEIGHT)];
  y += FL_ROW_PITCH;

  [_enabled setFrame: NSMakeRect(x, y + 2, right - x, FL_CHECKBOX_HEIGHT)];
  y += FL_ROW_PITCH;

  [_summary setFrame: NSMakeRect(x, y, right - x, FL_SMALL_LABEL_HEIGHT)];
  y += FL_SMALL_LABEL_HEIGHT + FL_SPACE_8;
  [_note setFrame: NSMakeRect(x, y, right - x, FL_SMALL_LABEL_HEIGHT)];
  y += FL_SMALL_LABEL_HEIGHT + FL_SPACE_8;
  [_problem setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y, right - FL_CONTENT_SIDE_MARGIN, 2 * FL_SMALL_LABEL_HEIGHT)];
  y += 2 * FL_SMALL_LABEL_HEIGHT + FL_SPACE_16;

  [FLPane placeButtons: [NSArray arrayWithObjects: _cancel, _save, nil] endingAt: right y: y];
  [_sendNow setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y, [FLPane widthOfButton: _sendNow], FL_BUTTON_HEIGHT)];

  [keyViews addObjectsFromArray: [NSArray arrayWithObjects: _from, _last, _every, nil]];
  [self linkKeyViews: keyViews];
  [[_panel contentView] setNeedsDisplay: YES];
}

- (void)dealloc
{
  RELEASE(_labels);
  RELEASE(_shown);
  RELEASE(_shownOptions);
  RELEASE(_presentation);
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

/* Shows the options with a value in every control, and remembers them as shown: only a change from that
   is the user's, and written into the entry. */
- (void)showOptions: (FLMessageOptions *)options
{
  NSString *problem = nil;

  [_presentation showOptions: options device: _device];
  ASSIGN(_shownOptions, [_presentation optionsWithProblem: &problem]);
}

- (void)pickSaved: (id)sender
{
  NSArray *messages = [[FLSavedMessages sharedMessages] messages];
  NSInteger index = [sender tag];

  if (index >= 0 && index < (NSInteger)[messages count])
    {
      [_message setStringValue: [messages objectAtIndex: (NSUInteger)index]];
      [_presentation showOptions: [[FLSavedMessages sharedMessages] optionsAtIndex: (NSUInteger)index] device: _device];
      [self fieldsChanged: nil];
    }
}

/* The actions the sheet offers: what the device lists, and what the entry already is. */
- (void)rebuildActionMenuForEntry: (FLScheduleEntry *)entry
{
  NSArray *actions = [NSArray arrayWithObjects: FLScheduleActionMessage, FLScheduleActionRadio, FLScheduleActionOff, nil];
  NSArray *titles = [NSArray arrayWithObjects: _(@"Message"), _(@"Radio for a while"), _(@"Turn off"), nil];
  NSUInteger i;

  [_action removeAllItems];
  for (i = 0; i < [actions count]; i++)
    {
      NSString *action = [actions objectAtIndex: i];

      if ([_device supportsScheduleAction: action] || [action isEqualToString: [entry action]])
        {
          [_action addItemWithTitle: [titles objectAtIndex: i]];
          [[_action lastItem] setRepresentedObject: action];
          if ([action isEqualToString: [entry action]])
            {
              [_action selectItem: [_action lastItem]];
            }
        }
    }
  _offersActions = [_action numberOfItems] > 1;
}

/* The device's stations; the entry's own stays in the list also when the device no longer has it, so that
   opening the sheet changes nothing by itself. */
- (void)rebuildStationMenuForEntry: (FLScheduleEntry *)entry
{
  NSArray *stations = [_device radioStations];
  BOOL found = NO;
  NSUInteger i;

  [_station removeAllItems];
  for (i = 0; i < [stations count]; i++)
    {
      NSDictionary *station = [stations objectAtIndex: i];

      [_station addItemWithTitle: [station objectForKey: @"name"]];
      [[_station lastItem] setRepresentedObject: station];
      if ([[station objectForKey: @"id"] isEqual: [entry stationID]])
        {
          [_station selectItem: [_station lastItem]];
          found = YES;
        }
    }
  if (!found && [entry stationID] != nil)
    {
      [_station addItemWithTitle: [NSString stringWithFormat: _(@"%@ (no longer on the device's radio)"), [entry stationName]]];
      [[_station lastItem] setRepresentedObject: [NSDictionary dictionaryWithObjectsAndKeys: [entry stationID], @"id",
                                                               [entry stationName], @"name", nil]];
      [_station selectItem: [_station lastItem]];
    }
  if ([_station numberOfItems] == 0)
    {
      [_station addItemWithTitle: _(@"No stations on this device's radio")];
    }
}

/* The entry the fields describe, whether the device would take it or not; nil, with the reason, when a
   field is no time or number at all. Only what differs from what was shown is written, so that an entry
   keeps the form it has on the device wherever the user left it alone. */
- (FLScheduleEntry *)entryFromFieldsWithProblem: (NSString **)problem
{
  FLScheduleEntry *entry = AUTORELEASE([_shown copy]);
  NSString *action = [self chosenAction];
  BOOL changedAction = ![action isEqualToString: [_shown action]];
  int from = [FLScheduleEntry minuteOfTimeText: [_from stringValue]];
  int last = [FLScheduleEntry minuteOfTimeText: [_last stringValue]];
  BOOL valid = YES;
  NSNumber *every = [self numberInField: _every valid: &valid];

  if (from < 0 || last < 0)
    {
      *problem = _(@"Times are written like 11:00 or 7:30.");
      return nil;
    }
  if (!valid || every == nil)
    {
      *problem = _(@"The interval is a whole number of minutes.");
      return nil;
    }
  if (changedAction)
    {
      [entry setAction: action];
    }
  if ([action isEqualToString: FLScheduleActionMessage])
    {
      FLMessageOptions *options = [_presentation optionsWithProblem: problem];

      if (options == nil)
        {
          return nil;
        }
      if (![[_message stringValue] isEqualToString: [entry text]])
        {
          [entry setText: [_message stringValue]];
        }
      /* A new entry says everything itself; one from the device keeps what it leaves unsaid until the user
         changes how it is presented. */
      if (_isNew || changedAction || ![options isEqual: _shownOptions])
        {
          [entry setOptions: options];
        }
    }
  else if ([action isEqualToString: FLScheduleActionRadio])
    {
      NSDictionary *station = [[_station selectedItem] representedObject];
      NSNumber *minutes = [self numberInField: _minutes valid: &valid];

      if (!valid || minutes == nil)
        {
          *problem = _(@"How long the radio plays is a whole number of minutes.");
          return nil;
        }
      if (station != nil && ![[station objectForKey: @"id"] isEqual: [entry stationID]])
        {
          [entry setStationID: [station objectForKey: @"id"] name: [station objectForKey: @"name"]];
        }
      if ([minutes intValue] != [entry minutes] || changedAction)
        {
          [entry setMinutes: [minutes intValue]];
        }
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
  return entry;
}

- (void)fieldsChanged: (id)sender
{
  NSString *problem = nil;
  FLScheduleEntry *entry = [self entryFromFieldsWithProblem: &problem];

  [_summary setStringValue: entry != nil ? [entry whenSummary] : (NSString *)@""];
  [_problem setStringValue: @""];
}

- (void)actionChanged: (id)sender
{
  [self layout];
  [self fieldsChanged: nil];
  [_panel makeFirstResponder: [_panel initialFirstResponder]];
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
  _isNew = isNew;
  [self rebuildActionMenuForEntry: entry];
  [self rebuildStationMenuForEntry: entry];
  /* A device that runs messages only keeps the sheet it always had. */
  if (_offersActions)
    {
      [_panel setTitle: isNew ? _(@"New Schedule Entry") : _(@"Schedule Entry")];
    }
  else
    {
      [_panel setTitle: isNew ? _(@"New Scheduled Message") : _(@"Scheduled Message")];
    }
  [_save setTitle: isNew ? _(@"Add") : _(@"Save")];
  [self rebuildSavedMenu];
  [self showOptions: [entry options]];
  [_message setStringValue: [entry text]];
  [_from setStringValue: [entry fromMinute] >= 0 ? [FLScheduleEntry timeTextOfMinute: [entry fromMinute]] : (NSString *)@""];
  [_last setStringValue: [entry lastMinute] >= 0 ? [FLScheduleEntry timeTextOfMinute: [entry lastMinute]] : (NSString *)@""];
  [_every setIntValue: [entry every]];
  [_minutes setIntValue: [entry minutes] > 0 ? [entry minutes] : FLDefaultRadioMinutes];
  [_enabled setState: [entry isEnabled] ? NSOnState : NSOffState];
  [self setBusy: NO];
  [self layout];
  [self fieldsChanged: nil];
  [_panel makeFirstResponder: [_panel initialFirstResponder]];
  [self beginOnWindow: window];
}

- (FLScheduleEntry *)entry
{
  FLScheduleEntry *entry;
  NSString *problem = nil;

  /* A value still being typed belongs to the answer. */
  [_panel makeFirstResponder: nil];
  entry = [self entryFromFieldsWithProblem: &problem];
  if (entry == nil)
    {
      [self showProblem: problem];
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
  NSArray *controls = [NSArray arrayWithObjects: _action, _message, _saved, _station, _minutes, _from, _last, _every,
                               _enabled, _sendNow, _save, nil];
  NSUInteger i;

  for (i = 0; i < [controls count]; i++)
    {
      [[controls objectAtIndex: i] setEnabled: !busy];
    }
  [_presentation setEnabled: !busy];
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
