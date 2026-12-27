/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLListPanes.h"
#import <GNUstepBase/GNUstep.h>

static NSRect
FLListRect(NSRect bounds, CGFloat bottomReserve)
{
  return [FLPane listRectInBounds: bounds bottomReserve: bottomReserve];
}

/* The value column of the settings: a check box for a switch, text for everything else. A column subclass,
   because the theme asks the column for the cell when it draws and never the table's delegate. */
@interface FLSettingsValueColumn : NSTableColumn
{
  FLSettingsPane *_pane;   /* not retained: the pane owns the table */
}
- (void)setPane: (FLSettingsPane *)pane;
@end

@interface FLSettingsPane (ValueColumn)
- (NSCell *)switchCellForRow: (NSInteger)row;
@end

@implementation FLSettingsValueColumn

- (void)setPane: (FLSettingsPane *)pane
{
  _pane = pane;
}

- (id)dataCellForRow: (NSInteger)row
{
  NSCell *cell = [_pane switchCellForRow: row];

  return cell != nil ? cell : [super dataCellForRow: row];
}

@end

@implementation FLSettingsPane

+ (BOOL)appliesToDevice: (FLDevice *)device
{
  return [device settings] != nil;
}

+ (NSString *)title
{
  return _(@"Settings");
}

- (void)dealloc
{
  RELEASE(_keys);
  RELEASE(_switchCell);
  [super dealloc];
}

- (void)buildView
{
  _table = [self addTableWithColumns: [NSArray arrayWithObjects: @"key", @"value", nil]
                              titles: [NSArray arrayWithObjects: _(@"Setting"), _(@"Value"), nil]
                          scrollView: &_scroll];
  [[_table tableColumnWithIdentifier: @"key"] setWidth: 220];
  {
    NSTableColumn *plain = [_table tableColumnWithIdentifier: @"value"];
    FLSettingsValueColumn *column = AUTORELEASE([[FLSettingsValueColumn alloc] initWithIdentifier: @"value"]);

    [[column headerCell] setStringValue: [[plain headerCell] stringValue]];
    [column setWidth: [plain width]];
    [column setResizingMask: [plain resizingMask]];
    [column setEditable: YES];
    [column setPane: self];
    [_table removeTableColumn: plain];
    [_table addTableColumn: column];
  }
  [_table setTarget: self];
  [_table setAction: @selector(tableClicked:)];
  _switchCell = [[NSButtonCell alloc] init];
  [_switchCell setButtonType: NSSwitchButton];
  [_switchCell setTitle: @""];
  _note = [self addNote: _(@"Double-click a value to change it. The device answers in Activity.")];
}

- (void)layoutInBounds: (NSRect)bounds
{
  NSRect list = FLListRect(bounds, FL_SMALL_LABEL_HEIGHT + FL_SPACE_8);

  [_scroll setFrame: list];
  [_note setFrame: NSMakeRect(NSMinX(list), NSMaxY(list) + FL_SPACE_8, NSWidth(list), FL_SMALL_LABEL_HEIGHT)];
}

- (void)reload
{
  NSMutableArray *keys = [NSMutableArray arrayWithArray:
    [[[_device settings] allKeys] sortedArrayUsingSelector: @selector(compare:)]];

  /* The scheduled messages have a tab of their own, where they are more than a line of JSON. */
  if ([_device schedule] != nil)
    {
      [keys removeObject: @"schedule"];
    }

  /* A reload ends an edit in progress; the device republishes its settings only when one changed. */
  if ([_table editedRow] >= 0 && [keys isEqual: _keys])
    {
      return;
    }
  ASSIGN(_keys, keys);
  [_table reloadData];
}

- (id)valueAtRow: (NSInteger)row
{
  return [[_device settings] objectForKey: [_keys objectAtIndex: (NSUInteger)row]];
}

- (NSInteger)numberOfRowsInTableView: (NSTableView *)table
{
  return (NSInteger)[_keys count];
}

- (id)tableView: (NSTableView *)table objectValueForTableColumn: (NSTableColumn *)column row: (NSInteger)row
{
  id value = [self valueAtRow: row];

  if ([[column identifier] isEqualToString: @"key"])
    {
      return [_keys objectAtIndex: (NSUInteger)row];
    }
  if (FLIsBoolean(value))
    {
      return value;
    }
  if ([value isKindOfClass: [NSArray class]] || [value isKindOfClass: [NSDictionary class]])
    {
      NSData *data = [NSJSONSerialization dataWithJSONObject: value options: 0 error: NULL];

      return AUTORELEASE([[NSString alloc] initWithData: data encoding: NSUTF8StringEncoding]);
    }
  return FLStringFromJSONScalar(value);
}

- (NSCell *)switchCellForRow: (NSInteger)row
{
  if (row >= 0 && row < (NSInteger)[_keys count] && FLIsBoolean([self valueAtRow: row]))
    {
      return _switchCell;
    }
  return nil;
}

- (void)tableView: (NSTableView *)table willDisplayCell: (id)cell forTableColumn: (NSTableColumn *)column row: (NSInteger)row
{
  if (cell == _switchCell)
    {
      [cell setEnabled: [self deviceIsReachable]];
    }
}

- (BOOL)tableView: (NSTableView *)table shouldEditTableColumn: (NSTableColumn *)column row: (NSInteger)row
{
  return [self deviceIsReachable] && row < (NSInteger)[_keys count] && !FLIsBoolean([self valueAtRow: row]);
}

- (void)tableView: (NSTableView *)table setObjectValue: (id)object forTableColumn: (NSTableColumn *)column row: (NSInteger)row
{
  NSString *key;
  id old;
  id value = object;
  NSString *problem = nil;

  /* The device can republish its settings, with fewer of them, while a row is being edited. */
  if (row < 0 || row >= (NSInteger)[_keys count])
    {
      return;
    }
  key = [_keys objectAtIndex: (NSUInteger)row];
  old = [self valueAtRow: row];
  /* A switch is flipped by -tableClicked: alone: whether the table also tracks the check box and reports a
     new value here depends on the theme, and both together would flip it twice. */
  if (![self deviceIsReachable] || FLIsBoolean(old))
    {
      return;
    }
  if ([old isKindOfClass: [NSNumber class]])
    {
      NSScanner *scanner = [NSScanner scannerWithString: [object description]];
      double number = 0;

      if (![scanner scanDouble: &number] || ![scanner isAtEnd])
        {
          [_host showProblem: [NSString stringWithFormat: _(@"\"%@\" needs a number."), key]];
          return;
        }
      value = (number == floor(number)) ? [NSNumber numberWithLongLong: (long long)number]
                                         : [NSNumber numberWithDouble: number];
    }
  else if ([old isKindOfClass: [NSArray class]] || [old isKindOfClass: [NSDictionary class]])
    {
      value = nil;
      NS_DURING
        {
          value = [NSJSONSerialization JSONObjectWithData: [[object description] dataUsingEncoding: NSUTF8StringEncoding]
                                                  options: 0
                                                    error: NULL];
        }
      NS_HANDLER
        {
          value = nil;
        }
      NS_ENDHANDLER
      if (value == nil || [value isKindOfClass: [NSArray class]] != [old isKindOfClass: [NSArray class]])
        {
          [_host showProblem: [NSString stringWithFormat: _(@"\"%@\" needs a JSON value of the kind it has."), key]];
          return;
        }
    }
  if ([value isEqual: old])
    {
      return;
    }
  [self send: [FLCommand setSetting: key value: value device: _device problem: &problem] problem: problem];
}

- (void)tableClicked: (id)sender
{
  NSInteger row = [_table clickedRow];
  NSInteger column = [_table clickedColumn];
  NSString *problem = nil;
  NSRect box;
  NSPoint point;

  if (row < 0 || row >= (NSInteger)[_keys count] || column != [_table columnWithIdentifier: @"value"]
      || ![self deviceIsReachable] || !FLIsBoolean([self valueAtRow: row]))
    {
      return;
    }
  /* Only a click on the check box itself, which stands at the left of the wide cell. */
  box = [_table frameOfCellAtColumn: column row: row];
  box.size.width = NSHeight(box) + FL_SPACE_8;
  point = [_table convertPoint: [[NSApp currentEvent] locationInWindow] fromView: nil];
  if (!NSMouseInRect(point, box, [_table isFlipped]))
    {
      return;
    }
  [self send: [FLCommand setSetting: [_keys objectAtIndex: (NSUInteger)row]
                              value: [NSNumber numberWithBool: ![[self valueAtRow: row] boolValue]]
                             device: _device
                            problem: &problem]
     problem: problem];
}

@end

@implementation FLDataPane

+ (NSString *)title
{
  return _(@"Data");
}

- (void)dealloc
{
  RELEASE(_pending);
  RELEASE(_pendingDevice);
  RELEASE(_rows);
  [super dealloc];
}

- (void)buildView
{
  _table = [self addTableWithColumns: [NSArray arrayWithObjects: @"topic", @"key", @"value", nil]
                              titles: [NSArray arrayWithObjects: _(@"Topic"), _(@"Name"), _(@"Value"), nil]
                          scrollView: &_scroll];
  [[_table tableColumnWithIdentifier: @"topic"] setWidth: 130];
  [[_table tableColumnWithIdentifier: @"key"] setWidth: 200];
  _topicLabel = [self addLabel: _(@"Topic:")];
  _topic = [self addFieldWithAction: NULL];
  [[_topic cell] setPlaceholderString: @"cmd/..."];
  _payloadLabel = [self addLabel: _(@"Message:")];
  _payload = [self addFieldWithAction: @selector(publish:)];
  _retain = [self addCheckbox: _(@"Retain")];
  _publish = [self addButton: _(@"Publish") action: @selector(publish:)];
}

- (void)layoutInBounds: (NSRect)bounds
{
  NSRect list = FLListRect(bounds, FL_FIELD_HEIGHT + FL_SPACE_12);
  CGFloat y = NSMaxY(list) + FL_SPACE_12;
  CGFloat topicLabelWidth = [FLPane widthOfLabels: [NSArray arrayWithObject: _topicLabel]];
  CGFloat payloadLabelWidth = [FLPane widthOfLabels: [NSArray arrayWithObject: _payloadLabel]];
  NSDictionary *attributes = [NSDictionary dictionaryWithObject: [_retain font] forKey: NSFontAttributeName];
  CGFloat retainWidth = ceil([[_retain title] sizeWithAttributes: attributes].width) + 28;
  CGFloat x = NSMinX(list);
  CGFloat buttonX = [FLPane placeButtons: [NSArray arrayWithObject: _publish] endingAt: NSMaxX(list) y: y + 1];
  CGFloat retainX = buttonX - FL_SPACE_12 - retainWidth;
  CGFloat fields = retainX - FL_SPACE_12 - x - topicLabelWidth - payloadLabelWidth - 2 * FL_SPACE_8 - FL_SPACE_12;
  CGFloat topicWidth = floor(fields * 0.35);

  [_scroll setFrame: list];
  [_topicLabel setFrame: NSMakeRect(x, y + 3, topicLabelWidth, FL_LABEL_HEIGHT)];
  x += topicLabelWidth + FL_SPACE_8;
  [_topic setFrame: NSMakeRect(x, y, topicWidth, FL_FIELD_HEIGHT)];
  x += topicWidth + FL_SPACE_12;
  [_payloadLabel setFrame: NSMakeRect(x, y + 3, payloadLabelWidth, FL_LABEL_HEIGHT)];
  x += payloadLabelWidth + FL_SPACE_8;
  [_payload setFrame: NSMakeRect(x, y, fields - topicWidth, FL_FIELD_HEIGHT)];
  [_retain setFrame: NSMakeRect(retainX, y + 2, retainWidth, FL_CHECKBOX_HEIGHT)];
}

- (void)reload
{
  ASSIGN(_rows, [_device dataRows]);
  [_table reloadData];
  [_topic setEnabled: [_host isConnected]];
  [_payload setEnabled: [_host isConnected]];
  [_retain setEnabled: [_host isConnected]];
  [_publish setEnabled: [_host isConnected]];
}

- (NSInteger)numberOfRowsInTableView: (NSTableView *)table
{
  return (NSInteger)[_rows count];
}

- (id)tableView: (NSTableView *)table objectValueForTableColumn: (NSTableColumn *)column row: (NSInteger)row
{
  if (row < 0 || row >= (NSInteger)[_rows count])
    {
      return nil;
    }
  return [[_rows objectAtIndex: (NSUInteger)row] objectForKey: [column identifier]];
}

- (void)tableViewSelectionDidChange: (NSNotification *)notification
{
  NSInteger row = [_table selectedRow];

  /* The topic of the row is the likeliest one to write to (a setting of a device we know nothing about). */
  if (row >= 0 && row < (NSInteger)[_rows count])
    {
      [_topic setStringValue: [[_rows objectAtIndex: (NSUInteger)row] objectForKey: @"topic"]];
    }
}

- (void)publish: (id)sender
{
  NSAlert *alert;
  NSString *problem = nil;
  FLCommand *command = [FLCommand publishText: [_payload stringValue]
                                     toSuffix: [_topic stringValue]
                                     retained: [_retain state] == NSOnState
                                       device: _device
                                      problem: &problem];

  if (command == nil)
    {
      [self send: nil problem: problem];
      return;
    }
  /* What is sent is what was asked about, to the device that was selected then. */
  ASSIGN(_pending, command);
  ASSIGN(_pendingDevice, _device);
  alert = AUTORELEASE([[NSAlert alloc] init]);
  if ([command isRetained])
    {
      [alert setMessageText: [NSString stringWithFormat: _(@"Publish this message retained to \"%@\"?"),
                                       [command topic]]];
      [alert setInformativeText:
        _(@"The broker keeps a retained message and hands it to the device every time it connects, until another message replaces it. An empty retained message removes the topic.")];
    }
  else
    {
      [alert setMessageText: [NSString stringWithFormat: _(@"Publish this message to \"%@\"?"), [command topic]]];
      [alert setInformativeText:
        _(@"The app does not know what this message does on the device, and cannot take it back.")];
    }
  [alert addButtonWithTitle: _(@"Publish")];
  [alert addButtonWithTitle: _(@"Cancel")];
  [alert beginSheetModalForWindow: [_host window]
                    modalDelegate: self
                   didEndSelector: @selector(retainAlertDidEnd:returnCode:contextInfo:)
                      contextInfo: NULL];
}

- (void)retainAlertDidEnd: (NSAlert *)alert returnCode: (NSInteger)code contextInfo: (void *)context
{
  if (code == NSAlertFirstButtonReturn && _pendingDevice == _device)
    {
      [self send: _pending problem: nil];
    }
  DESTROY(_pending);
  DESTROY(_pendingDevice);
}

@end

@implementation FLActivityPane

+ (NSString *)title
{
  return _(@"Activity");
}

- (void)dealloc
{
  RELEASE(_time);
  [super dealloc];
}

- (void)buildView
{
  _table = [self addTableWithColumns: [NSArray arrayWithObjects: @"time", @"text", nil]
                              titles: [NSArray arrayWithObjects: _(@"Time"), _(@"Event"), nil]
                          scrollView: &_scroll];
  [[_table tableColumnWithIdentifier: @"time"] setWidth: 80];
  _time = [[NSDateFormatter alloc] init];
  [_time setDateFormat: @"HH:mm:ss"];
}

- (void)layoutInBounds: (NSRect)bounds
{
  [_scroll setFrame: FLListRect(bounds, 0)];
}

- (void)reload
{
  NSUInteger count = [[_device activity] count];
  NSUInteger serial = [_device activitySerial];

  [_table reloadData];
  /* The serial, not the count: a full list stays as long as it is when an entry is added. */
  if (serial != _shown && count > 0)
    {
      [_table scrollRowToVisible: (NSInteger)count - 1];
    }
  _shown = serial;
}

- (NSInteger)numberOfRowsInTableView: (NSTableView *)table
{
  return (NSInteger)[[_device activity] count];
}

- (id)tableView: (NSTableView *)table objectValueForTableColumn: (NSTableColumn *)column row: (NSInteger)row
{
  FLActivityEntry *entry;

  if (row < 0 || row >= (NSInteger)[[_device activity] count])
    {
      return nil;
    }
  entry = [[_device activity] objectAtIndex: (NSUInteger)row];
  if ([[column identifier] isEqualToString: @"time"])
    {
      return [_time stringFromDate: [entry date]];
    }
  /* One row is one line; the Shell tab shows command output in full. */
  return [[[entry text] componentsSeparatedByString: @"\n"] componentsJoinedByString: @"  "];
}

- (void)tableView: (NSTableView *)table willDisplayCell: (id)cell forTableColumn: (NSTableColumn *)column row: (NSInteger)row
{
  FLActivityEntry *entry;

  if (row < 0 || row >= (NSInteger)[[_device activity] count])
    {
      return;
    }
  entry = [[_device activity] objectAtIndex: (NSUInteger)row];
  if ([cell respondsToSelector: @selector(setTextColor:)])
    {
      [cell setTextColor: [entry isProblem] ? [NSColor redColor] : [NSColor controlTextColor]];
    }
}

@end
