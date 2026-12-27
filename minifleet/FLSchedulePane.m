/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLSchedulePane.h"
#import "FLSchedule.h"
#import "FLScheduleEntryPanel.h"
#import "FLCommand.h"
#import "FLMetrics.h"
#import <GNUstepBase/GNUstep.h>

/* How long the device may take to answer a new schedule before the sheet says so. */
static const NSTimeInterval FLAnswerPatience = 6.0;
static NSString * const FLScheduleCommand = @"set/schedule";
/* How much of a message's text the question before removing it repeats. */
static const NSUInteger FLQuestionTextLength = 40;

@implementation FLSchedulePane

+ (BOOL)appliesToDevice: (FLDevice *)device
{
  return [device schedule] != nil;
}

+ (NSString *)title
{
  return _(@"Schedule");
}

- (void)dealloc
{
  [_answerTimer invalidate];
  RELEASE(_entries);
  RELEASE(_edited);
  RELEASE(_seen);
  RELEASE(_sentAt);
  RELEASE(_askedDevice);
  [super dealloc];
}

- (void)buildView
{
  NSButtonCell *onCell = AUTORELEASE([[NSButtonCell alloc] init]);

  _table = [self addTableWithColumns: [NSArray arrayWithObjects: @"on", @"when", @"message", @"next", nil]
                              titles: [NSArray arrayWithObjects: _(@"On"), _(@"When"), _(@"Message"), _(@"Next"), nil]
                          scrollView: &_scroll];
  [onCell setButtonType: NSSwitchButton];
  [onCell setTitle: @""];
  [[_table tableColumnWithIdentifier: @"on"] setDataCell: onCell];
  [[_table tableColumnWithIdentifier: @"on"] setMinWidth: 36];
  [[_table tableColumnWithIdentifier: @"on"] setWidth: 36];
  [[_table tableColumnWithIdentifier: @"when"] setWidth: 210];
  [[_table tableColumnWithIdentifier: @"message"] setWidth: 280];
  [_table setColumnAutoresizingStyle: NSTableViewLastColumnOnlyAutoresizingStyle];
  [_table setTarget: self];
  [_table setAction: @selector(tableClicked:)];
  [_table setDoubleAction: @selector(editEntry:)];
  _add = [self addButton: _(@"Add...") action: @selector(addEntry:)];
  _edit = [self addButton: _(@"Edit...") action: @selector(editEntry:)];
  _duplicate = [self addButton: _(@"Duplicate") action: @selector(duplicateEntry:)];
  _remove = [self addButton: _(@"Remove...") action: @selector(removeEntry:)];
  _sendNow = [self addButton: _(@"Send Now") action: @selector(sendNow:)];
  _note = [self addNote: _(@"The device brings these up every day by its own clock, once its TV app has been started.")];
}

- (void)layoutInBounds: (NSRect)bounds
{
  NSRect list = [FLPane listRectInBounds: bounds bottomReserve: FL_SPACE_8 + FL_BUTTON_HEIGHT + FL_SPACE_8 + FL_SMALL_LABEL_HEIGHT];
  NSArray *left = [NSArray arrayWithObjects: _add, _edit, _duplicate, _remove, nil];
  CGFloat x = NSMinX(list), y = NSMaxY(list) + FL_SPACE_8;
  NSUInteger i;

  [_scroll setFrame: list];
  for (i = 0; i < [left count]; i++)
    {
      NSButton *button = [left objectAtIndex: i];
      CGFloat width = [FLPane widthOfButton: button];

      [button setFrame: NSMakeRect(x, y, width, FL_BUTTON_HEIGHT)];
      x += width + FL_BUTTON_INTERSPACE;
    }
  [FLPane placeButtons: [NSArray arrayWithObject: _sendNow] endingAt: NSMaxX(list) y: y];
  [_note setFrame: NSMakeRect(NSMinX(list), y + FL_BUTTON_HEIGHT + FL_SPACE_8, NSWidth(list), FL_SMALL_LABEL_HEIGHT)];
}

- (FLScheduleEntry *)selectedEntry
{
  NSInteger row = [_table selectedRow];

  return row >= 0 && row < (NSInteger)[_entries count] ? [_entries objectAtIndex: (NSUInteger)row] : (id)nil;
}

- (void)enableButtons
{
  BOOL live = [self deviceIsReachable];
  BOOL selected = [self selectedEntry] != nil;

  [_add setEnabled: live && [_entries count] < FLScheduleMaxEntries];
  [_duplicate setEnabled: live && selected && [_entries count] < FLScheduleMaxEntries];
  /* What a newer device's entry does is not known here: it can be switched, copied and removed as it is. */
  [_edit setEnabled: live && selected && [[self selectedEntry] hasKnownAction]];
  [_remove setEnabled: live && selected];
  [_sendNow setEnabled: live && selected && [[self selectedEntry] isMessage]];
}

- (void)reload
{
  NSTableColumn *what = [_table tableColumnWithIdentifier: @"message"];
  BOOL actions = [[_device scheduleActions] count] > 0;
  NSUInteger i;

  ASSIGN(_entries, [FLSchedule entriesOfArray: [_device schedule]]);
  for (i = 0; i < [_entries count] && !actions; i++)
    {
      actions = ![[_entries objectAtIndex: i] isMessage];
    }
  /* A schedule of messages only keeps the name its column always had. */
  [[what headerCell] setStringValue: actions ? _(@"Action") : _(@"Message")];
  [[_table headerView] setNeedsDisplay: YES];
  [_table reloadData];
  [self showRefusalOfListChange];
  [self enableButtons];
}

- (void)tableViewSelectionDidChange: (NSNotification *)notification
{
  [self enableButtons];
}

#pragma mark - Table

- (NSInteger)numberOfRowsInTableView: (NSTableView *)table
{
  return (NSInteger)[_entries count];
}

- (NSString *)nextRunOfEntry: (FLScheduleEntry *)entry
{
  NSDate *now = [NSDate date];
  NSDate *next = [entry nextRunAfterDate: now];
  NSCalendar *calendar = [NSCalendar currentCalendar];
  NSDateComponents *c;

  if (next == nil)
    {
      return [entry isEnabled] ? _(@"Never") : _(@"Off");
    }
  c = [calendar components: NSDayCalendarUnit | NSHourCalendarUnit | NSMinuteCalendarUnit fromDate: next];
  if ([c day] == [[calendar components: NSDayCalendarUnit fromDate: now] day])
    {
      return [FLScheduleEntry timeTextOfMinute: (int)([c hour] * 60 + [c minute])];
    }
  return [NSString stringWithFormat: _(@"Tomorrow %@"), [FLScheduleEntry timeTextOfMinute: (int)([c hour] * 60 + [c minute])]];
}

- (id)tableView: (NSTableView *)table objectValueForTableColumn: (NSTableColumn *)column row: (NSInteger)row
{
  FLScheduleEntry *entry = [_entries objectAtIndex: (NSUInteger)row];
  NSString *identifier = [column identifier];

  if ([identifier isEqualToString: @"on"])
    {
      return [NSNumber numberWithBool: [entry isEnabled]];
    }
  if ([identifier isEqualToString: @"when"])
    {
      return [entry shortWhen];
    }
  if ([identifier isEqualToString: @"message"])
    {
      /* What the entry leaves unsaid is shown as the device does it. */
      NSString *how;

      if (![entry isMessage])
        {
          return [entry whatSummary];
        }
      how = [[[entry options] optionsFilledFrom: [FLMessageOptionsFields defaultsOfDevice: _device]] summary];
      return [how length] > 0 ? [NSString stringWithFormat: @"%@ - %@", [entry text], how] : [entry text];
    }
  return [self nextRunOfEntry: entry];
}

- (void)tableView: (NSTableView *)table willDisplayCell: (id)cell forTableColumn: (NSTableColumn *)column row: (NSInteger)row
{
  if ([[column identifier] isEqualToString: @"on"])
    {
      [cell setEnabled: [self deviceIsReachable]];
    }
}

#pragma mark - Changes

/* The whole list goes to the device; nil sends nothing and shows the problem. */
- (BOOL)sendSchedule: (NSArray *)schedule problem: (NSString *)problem
{
  NSString *why = problem;
  FLCommand *command = schedule != nil
    ? [FLCommand setSetting: @"schedule" value: schedule device: _device problem: &why] : (FLCommand *)nil;

  /* From now on an answer of the device is the answer to this list. */
  ASSIGN(_sentAt, [NSDate date]);
  return [self send: command problem: why];
}

/* A change made in the list has no sheet that could show the device's refusal; the status line does. */
- (void)showRefusalOfListChange
{
  NSDictionary *answer;
  id ok;

  if (_sentAt == nil || _answerTimer != nil)
    {
      return;
    }
  answer = [_device resultOfCommand: FLScheduleCommand after: _sentAt];
  if (answer == nil)
    {
      return;
    }
  ok = [answer objectForKey: @"ok"];
  if (![ok isKindOfClass: [NSNumber class]] || ![ok boolValue])
    {
      [_host showProblem: [NSString stringWithFormat: _(@"The device refused it: %@"), [answer objectForKey: @"message"]]];
    }
  DESTROY(_sentAt);
}

/* A click on the check box switches the entry. The table's own tracking of the box is not used: whether it
   reports a new value depends on the theme, and both together would switch twice. */
- (void)tableClicked: (id)sender
{
  NSInteger row = [_table clickedRow];
  NSInteger column = [_table clickedColumn];
  FLScheduleEntry *entry, *changed;
  NSString *problem = nil;

  if (row < 0 || row >= (NSInteger)[_entries count] || column != [_table columnWithIdentifier: @"on"]
      || ![self deviceIsReachable])
    {
      return;
    }
  entry = [_entries objectAtIndex: (NSUInteger)row];
  changed = AUTORELEASE([entry copy]);
  [changed setEnabled: ![entry isEnabled]];
  [self sendSchedule: [FLSchedule array: [_device schedule] byReplacingEntry: [entry dictionary] withEntry: changed problem: &problem]
             problem: problem];
}

- (void)duplicateEntry: (id)sender
{
  FLScheduleEntry *entry = [self selectedEntry];
  NSString *problem = nil;

  if (entry != nil)
    {
      [self sendSchedule: [FLSchedule array: [_device schedule] byAddingEntry: entry after: [entry dictionary] problem: &problem]
                 problem: problem];
    }
}

- (void)removeEntry: (id)sender
{
  FLScheduleEntry *entry = [self selectedEntry];
  NSAlert *alert;
  NSString *text;

  if (entry == nil)
    {
      return;
    }
  alert = AUTORELEASE([[NSAlert alloc] init]);
  /* The question is one line that does not wrap; the device is named in the text below it, which does. */
  text = [[[entry whatSummary] componentsSeparatedByCharactersInSet: [NSCharacterSet newlineCharacterSet]] componentsJoinedByString: @" "];
  if ([text length] > FLQuestionTextLength)
    {
      text = [[text substringToIndex: FLQuestionTextLength] stringByAppendingString: @"..."];
    }
  [alert setMessageText: [NSString stringWithFormat: _(@"Remove \"%@\" from the schedule?"), text]];
  [alert setInformativeText: [NSString stringWithFormat: [entry isMessage]
    ? _(@"\"%@\" will no longer bring this message up. To pause it only, switch it off in the list.")
    : _(@"\"%@\" will no longer do this by itself. To pause it only, switch it off in the list."), [_device displayName]]];
  [alert addButtonWithTitle: _(@"Remove")];
  [alert addButtonWithTitle: _(@"Cancel")];
  /* The question names this device; the answer must not reach another one. */
  ASSIGN(_askedDevice, _device);
  [alert beginSheetModalForWindow: [_host window]
                    modalDelegate: self
                   didEndSelector: @selector(removeAlertDidEnd:returnCode:contextInfo:)
                      contextInfo: RETAIN([entry dictionary])];
}

- (void)removeAlertDidEnd: (NSAlert *)alert returnCode: (NSInteger)code contextInfo: (void *)context
{
  NSDictionary *original = AUTORELEASE((NSDictionary *)context);
  NSString *problem = nil;

  if (code == NSAlertFirstButtonReturn && _askedDevice == _device)
    {
      [self sendSchedule: [FLSchedule array: [_device schedule] byRemovingEntry: original problem: &problem]
                 problem: problem];
    }
  DESTROY(_askedDevice);
}

- (void)sendEntryNow: (FLScheduleEntry *)entry
{
  NSString *problem = nil;

  [self send: [FLCommand showMessage: [entry text] options: [entry options] device: _device problem: &problem]
     problem: problem];
}

- (void)sendNow: (id)sender
{
  if ([[self selectedEntry] isMessage])
    {
      [self sendEntryNow: [self selectedEntry]];
    }
}

#pragma mark - The sheet

- (void)openSheetForEntry: (FLScheduleEntry *)entry original: (NSDictionary *)original
{
  ASSIGN(_edited, original);
  ASSIGN(_seen, [_device schedule]);
  [[FLScheduleEntryPanel sharedPanel] beginSheetForWindow: [_host window]
                                                    entry: entry
                                                    isNew: original == nil
                                                   device: _device
                                                   target: self
                                               saveAction: @selector(saveFromPanel:)
                                               sendAction: @selector(sendNowFromPanel:)];
}

- (void)addEntry: (id)sender
{
  [self openSheetForEntry: [FLScheduleEntry entry] original: nil];
}

- (void)editEntry: (id)sender
{
  FLScheduleEntry *entry = [self selectedEntry];

  /* A double click on the check box has switched the entry twice; it is not a wish to edit. */
  if (entry != nil && [entry hasKnownAction] && [self deviceIsReachable]
      && !(sender == _table && [_table clickedColumn] == [_table columnWithIdentifier: @"on"]))
    {
      [self openSheetForEntry: entry original: [entry dictionary]];
    }
}

- (void)sendNowFromPanel: (FLScheduleEntryPanel *)panel
{
  FLScheduleEntry *entry = [panel entry];

  if (entry != nil && [entry isMessage] && [panel device] == _device)
    {
      [self sendEntryNow: entry];
    }
}

- (void)saveFromPanel: (FLScheduleEntryPanel *)panel
{
  FLScheduleEntry *entry = [panel entry];
  NSArray *current = [_device schedule];
  NSArray *changed;
  NSString *problem = nil;

  if (entry == nil)
    {
      return;
    }
  if ([panel device] != _device || ![self deviceIsReachable])
    {
      [panel showProblem: _(@"The device cannot be reached now.")];
      return;
    }
  /* The device takes the whole list. Someone else may have changed it since the sheet opened; this change
     is made to the list as it is now, but not without saying so. */
  if (![current isEqual: _seen])
    {
      ASSIGN(_seen, current);
      [panel showProblem: _(@"The schedule was changed on the device meanwhile. Save again to put this message into the new list.")];
      return;
    }
  changed = _edited != nil
    ? [FLSchedule array: current byReplacingEntry: _edited withEntry: entry problem: &problem]
    : [FLSchedule array: current byAddingEntry: entry after: nil problem: &problem];
  if (changed == nil)
    {
      [panel showProblem: problem];
      return;
    }
  if (![self sendSchedule: changed problem: nil])
    {
      [panel showProblem: _(@"The schedule could not be sent.")];
      return;
    }
  [panel showProblem: nil];
  [panel setBusy: YES];
  [_answerTimer invalidate];
  _answerTimer = [NSTimer scheduledTimerWithTimeInterval: 0.2
                                                  target: self
                                                selector: @selector(awaitAnswer:)
                                                userInfo: nil
                                                 repeats: YES];
  /* The sheet is modal: the timer has to run in its mode as well. */
  [[NSRunLoop currentRunLoop] addTimer: _answerTimer forMode: NSModalPanelRunLoopMode];
}

- (void)awaitAnswer: (NSTimer *)timer
{
  FLScheduleEntryPanel *panel = [FLScheduleEntryPanel sharedPanel];
  NSDictionary *answer = [[panel device] resultOfCommand: FLScheduleCommand after: _sentAt];
  id ok = [answer objectForKey: @"ok"];

  if (answer == nil && [_sentAt timeIntervalSinceNow] > -FLAnswerPatience && [panel isOpen])
    {
      return;
    }
  [_answerTimer invalidate];
  _answerTimer = nil;
  if (![panel isOpen])
    {
      return;
    }
  if (answer != nil)
    {
      /* The sheet shows this answer; the status line must not repeat it. */
      DESTROY(_sentAt);
    }
  if ([ok isKindOfClass: [NSNumber class]] && [ok boolValue])
    {
      [panel close];
      return;
    }
  [panel setBusy: NO];
  [panel showProblem: answer != nil
    ? [NSString stringWithFormat: _(@"The device refused it: %@"), [answer objectForKey: @"message"]]
    : _(@"The device did not answer. Whether it took the change shows in the list and in Activity.")];
}

@end
