/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLSavedMessagesController.h"
#import "FLSavedMessages.h"
#import "FLMainWindowController.h"
#import <GNUstepBase/GNUstep.h>

static NSString * const FLSavedMessageRowType = @"io.github.gershwin-desktop.Fleet.saved-message-row";
static const CGFloat FLMiniButtonWidth = 28.0;

@implementation FLSavedMessagesController

+ (NSUInteger)addSavedMessagesToMenu: (NSMenu *)menu target: (id)target action: (SEL)action
{
  NSArray *messages = [[FLSavedMessages sharedMessages] messages];
  NSUInteger i;

  for (i = 0; i < [messages count]; i++)
    {
      /* Through the menu, not by title: two long messages can be cut to the same title. */
      NSMenuItem *item = (NSMenuItem *)[menu addItemWithTitle: [FLSavedMessages menuTitleForMessage: [messages objectAtIndex: i]]
                                                       action: action
                                                keyEquivalent: @""];

      [item setTarget: target];
      [item setTag: (NSInteger)i];
    }
  return [messages count];
}

+ (FLSavedMessagesController *)sharedController
{
  static FLSavedMessagesController *shared = nil;

  if (shared == nil)
    {
      shared = [FLSavedMessagesController new];
    }
  return shared;
}

- (NSButton *)button: (NSString *)title action: (SEL)action
{
  NSButton *button = AUTORELEASE([[NSButton alloc] initWithFrame: NSZeroRect]);

  [button setTitle: title];
  [button setBezelStyle: NSRoundedBezelStyle];
  [button setFont: [NSFont systemFontOfSize: 13]];
  [button setTarget: self];
  [button setAction: action];
  [[_window contentView] addSubview: button];
  return button;
}

- (id)init
{
  FLPaneView *content;
  NSTableColumn *column;
  NSRect frame = NSMakeRect(240, 240, 560, 420);
  CGFloat minWidth;

  self = [super init];
  if (self == nil)
    {
      return nil;
    }
  _window = [[NSWindow alloc] initWithContentRect: frame
                                        styleMask: (NSTitledWindowMask | NSClosableWindowMask | NSResizableWindowMask)
                                          backing: NSBackingStoreBuffered
                                            defer: NO];
  [_window setTitle: _(@"Saved Messages")];
  [_window setReleasedWhenClosed: NO];
  [_window setFrameAutosaveName: @"FLSavedMessagesWindow"];
  [_window setDelegate: (id)self];
  content = AUTORELEASE([[FLPaneView alloc] initWithFrame: NSMakeRect(0, 0, NSWidth(frame), NSHeight(frame))]);
  [_window setContentView: content];

  _table = AUTORELEASE([[NSTableView alloc] initWithFrame: NSMakeRect(0, 0, 300, 200)]);
  column = AUTORELEASE([[NSTableColumn alloc] initWithIdentifier: @"message"]);
  [column setEditable: YES];
  [column setMinWidth: 120];
  [column setWidth: 260];
  [_table addTableColumn: column];
  column = AUTORELEASE([[NSTableColumn alloc] initWithIdentifier: @"options"]);
  [column setEditable: NO];
  [_table addTableColumn: column];
  /* One column of texts needs no title. */
  [_table setHeaderView: nil];
  [_table setColumnAutoresizingStyle: NSTableViewLastColumnOnlyAutoresizingStyle];
  [_table setUsesAlternatingRowBackgroundColors: YES];
  [_table setAllowsEmptySelection: YES];
  [_table setDataSource: (id)self];
  [_table setDelegate: (id)self];
  /* A list of one column only ever moves vertically, which the table takes for selecting unless told. */
  [_table setVerticalMotionCanBeginDrag: YES];
  [_table registerForDraggedTypes: [NSArray arrayWithObject: FLSavedMessageRowType]];
  /* The table offers its rows for copying unless told; a drop is only carried out for an operation that
     both ends name. */
  [_table setDraggingSourceOperationMask: NSDragOperationMove forLocal: YES];
  _scroll = AUTORELEASE([[NSScrollView alloc] initWithFrame: NSMakeRect(0, 0, 300, 200)]);
  [_scroll setHasVerticalScroller: YES];
  [_scroll setAutohidesScrollers: YES];
  [_scroll setBorderType: NSBezelBorder];
  [_scroll setDocumentView: _table];
  [content addSubview: _scroll];

  _add = [self button: @"+" action: @selector(add:)];
  [_add setBezelStyle: NSRegularSquareBezelStyle];
  _remove = [self button: @"-" action: @selector(remove:)];
  [_remove setBezelStyle: NSRegularSquareBezelStyle];
  _presentation = [[FLMessageOptionsFields alloc] initInView: content];
  [_presentation setTarget: self action: @selector(presentationChanged:)];
  _send = [self button: _(@"Send") action: @selector(send:)];
  _target = AUTORELEASE([[NSTextField alloc] initWithFrame: NSZeroRect]);
  [_target setBezeled: NO];
  [_target setDrawsBackground: NO];
  [_target setEditable: NO];
  [_target setSelectable: NO];
  [_target setFont: [NSFont systemFontOfSize: 11]];
  [_target setTextColor: [NSColor disabledControlTextColor]];
  [[_target cell] setLineBreakMode: NSLineBreakByTruncatingTail];
  [content addSubview: _target];

  /* No row of the presentation is cut, in any language. */
  minWidth = 2 * FL_CONTENT_SIDE_MARGIN + [FLPane widthOfLabels: [_presentation labels]] + FL_SPACE_8
    + [_presentation widthOfControls];
  [_window setContentMinSize: NSMakeSize(minWidth, 320)];
  if (NSWidth([content frame]) < minWidth)
    {
      [_window setContentSize: NSMakeSize(minWidth, NSHeight(frame))];
    }

  /* After the subviews exist: the view lays itself out through us from now on. */
  [content setOwner: self];
  [self layoutInBounds: [content bounds]];
  [[NSNotificationCenter defaultCenter] addObserver: self
                                           selector: @selector(messagesDidChange:)
                                               name: FLSavedMessagesDidChangeNotification
                                             object: [FLSavedMessages sharedMessages]];
  /* Which device is selected, and whether it can be reached, decides what the buttons can do. */
  [[NSNotificationCenter defaultCenter] addObserver: self
                                           selector: @selector(updateControls)
                                               name: FLFleetDidChangeNotification
                                             object: nil];
  return self;
}

- (void)dealloc
{
  [[NSNotificationCenter defaultCenter] removeObserver: self];
  [_table setDataSource: nil];
  [_table setDelegate: nil];
  [_window setDelegate: nil];
  RELEASE(_presentation);
  RELEASE(_shownOptions);
  RELEASE(_shownMessage);
  RELEASE(_problem);
  RELEASE(_window);
  [super dealloc];
}

- (void)setMainWindowController: (FLMainWindowController *)controller
{
  _main = controller;
}

/* Top-down (the content view is flipped): the list, the two small buttons against its lower edge, how the
   selected message is presented, then the line that sends. */
- (void)layoutInBounds: (NSRect)bounds
{
  CGFloat left = FL_CONTENT_SIDE_MARGIN;
  CGFloat right = NSWidth(bounds) - FL_CONTENT_SIDE_MARGIN;
  CGFloat sendY = NSHeight(bounds) - FL_CONTENT_BOTTOM_MARGIN - FL_BUTTON_HEIGHT;
  CGFloat presentationY = sendY - FL_SPACE_8 - (CGFloat)[[_presentation labels] count] * FL_ROW_PITCH;
  CGFloat miniY = presentationY - FL_SPACE_16 - FL_BUTTON_HEIGHT;
  CGFloat buttonsX = [FLPane placeButtons: [NSArray arrayWithObject: _send] endingAt: right y: sendY];

  [_scroll setFrame: NSMakeRect(left, FL_CONTENT_TOP_MARGIN, right - left, miniY - FL_CONTENT_TOP_MARGIN)];
  [_add setFrame: NSMakeRect(left, miniY, FLMiniButtonWidth, FL_BUTTON_HEIGHT)];
  /* One point over the other: two outlines side by side would read as a double line. */
  [_remove setFrame: NSMakeRect(left + FLMiniButtonWidth - 1, miniY, FLMiniButtonWidth, FL_BUTTON_HEIGHT)];
  [_presentation layoutAtY: presentationY
                    labelX: left
                labelWidth: [FLPane widthOfLabels: [_presentation labels]]
                 modeRight: right
                     right: right];
  [_target setFrame: NSMakeRect(left, sendY + 4, buttonsX - FL_SPACE_12 - left, FL_SMALL_LABEL_HEIGHT)];
}

- (NSString *)selectedMessage
{
  NSArray *messages = [[FLSavedMessages sharedMessages] messages];
  NSInteger row = [_table selectedRow];

  return (row >= 0 && row < (NSInteger)[messages count]) ? [messages objectAtIndex: (NSUInteger)row] : nil;
}

- (FLMessageOptions *)selectedOptions
{
  return [self selectedMessage] != nil
    ? [[FLSavedMessages sharedMessages] optionsAtIndex: (NSUInteger)[_table selectedRow]] : nil;
}

/* The fields show the selected message as the selected device presents it. They are filled only when that
   differs from what they were filled with, so that a number being typed is not taken out of the user's hands
   by the list changing underneath. */
- (void)showPresentation
{
  FLDevice *device = [_main selectedDevice];
  NSString *message = [self selectedMessage];
  FLMessageOptions *shown = [[self selectedOptions] optionsFilledFrom: [FLMessageOptionsFields defaultsOfDevice: device]];

  if (shown == _shownOptions || ([shown isEqual: _shownOptions] && [message isEqual: _shownMessage]))
    {
      return;
    }
  ASSIGN(_shownOptions, shown);
  ASSIGN(_shownMessage, message);
  DESTROY(_problem);
  [_presentation showOptions: [self selectedOptions] device: device];
}

- (void)updateControls
{
  FLDevice *device = [_main selectedDevice];
  BOOL television = [device kind] == FLDeviceKindTelevision;
  BOOL reachable = television && [_main isConnected]
    && [device availabilityAtDate: [NSDate date]] != FLAvailabilityOffline;
  BOOL chosen = [self selectedMessage] != nil;

  [self showPresentation];
  [_remove setEnabled: chosen];
  [_presentation setEnabled: chosen];
  [_send setEnabled: chosen && reachable && _problem == nil];
  /* What keeps the message from being sent is said where the destination is said. */
  [_target setTextColor: _problem != nil ? [NSColor redColor] : [NSColor disabledControlTextColor]];
  if (_problem != nil)
    {
      [_target setStringValue: _problem];
    }
  else if (television)
    {
      [_target setStringValue: [NSString stringWithFormat: reachable ? _(@"Sends to %@") : _(@"%@ cannot be reached"),
                                         [device displayName]]];
    }
  else
    {
      [_target setStringValue: _(@"Select a TV in the main window to send to")];
    }
}

- (void)showWindow
{
  [_table reloadData];
  [self updateControls];
  [_window makeKeyAndOrderFront: self];
}

- (void)windowDidBecomeKey: (NSNotification *)notification
{
  /* The selection in the main window may have changed while this one was in the background. */
  [self updateControls];
}

- (void)messagesDidChange: (NSNotification *)notification
{
  [_table reloadData];
  [self updateControls];
}

- (void)complain: (NSString *)text
{
  NSAlert *alert = AUTORELEASE([[NSAlert alloc] init]);

  [alert setMessageText: text];
  [alert addButtonWithTitle: _(@"OK")];
  [alert beginSheetModalForWindow: _window modalDelegate: nil didEndSelector: NULL contextInfo: NULL];
}

#pragma mark - The list

- (NSInteger)numberOfRowsInTableView: (NSTableView *)table
{
  return (NSInteger)[[[FLSavedMessages sharedMessages] messages] count];
}

- (id)tableView: (NSTableView *)table objectValueForTableColumn: (NSTableColumn *)column row: (NSInteger)row
{
  NSArray *messages = [[FLSavedMessages sharedMessages] messages];

  if (row < 0 || row >= (NSInteger)[messages count])
    {
      return nil;
    }
  if ([[column identifier] isEqualToString: @"options"])
    {
      /* What a message leaves unsaid is shown as the selected device does it. */
      return [[[[FLSavedMessages sharedMessages] optionsAtIndex: (NSUInteger)row]
                optionsFilledFrom: [FLMessageOptionsFields defaultsOfDevice: [_main selectedDevice]]] summary];
    }
  return [messages objectAtIndex: (NSUInteger)row];
}

- (void)tableView: (NSTableView *)table willDisplayCell: (id)cell forTableColumn: (NSTableColumn *)column row: (NSInteger)row
{
  if ([[column identifier] isEqualToString: @"options"] && [cell respondsToSelector: @selector(setTextColor:)])
    {
      [cell setTextColor: [NSColor disabledControlTextColor]];
    }
}

- (void)tableView: (NSTableView *)table setObjectValue: (id)object forTableColumn: (NSTableColumn *)column row: (NSInteger)row
{
  FLSavedMessages *saved = [FLSavedMessages sharedMessages];
  NSString *problem = nil;

  if (row < 0 || row >= (NSInteger)[[saved messages] count])
    {
      return;
    }
  if (![saved replaceMessageAtIndex: (NSUInteger)row withMessage: [object description] problem: &problem])
    {
      [self complain: problem];
    }
}

- (void)tableViewSelectionDidChange: (NSNotification *)notification
{
  [self updateControls];
}

- (BOOL)tableView: (NSTableView *)table writeRowsWithIndexes: (NSIndexSet *)rows toPasteboard: (NSPasteboard *)pasteboard
{
  /* The row is remembered here, not read back from the pasteboard: the drag never leaves this table, and
     the pasteboard only has to carry a type that nothing else accepts. */
  _draggedRow = (NSInteger)[rows firstIndex];
  [pasteboard declareTypes: [NSArray arrayWithObject: FLSavedMessageRowType] owner: nil];
  [pasteboard setString: @"" forType: FLSavedMessageRowType];
  return YES;
}

- (NSDragOperation)tableView: (NSTableView *)table
                validateDrop: (id <NSDraggingInfo>)info
                 proposedRow: (NSInteger)row
       proposedDropOperation: (NSTableViewDropOperation)operation
{
  if ([info draggingSource] != table)
    {
      return NSDragOperationNone;
    }
  /* Between two rows, never onto one: a message is moved, not merged. */
  [table setDropRow: row dropOperation: NSTableViewDropAbove];
  return NSDragOperationMove;
}

- (BOOL)tableView: (NSTableView *)table
       acceptDrop: (id <NSDraggingInfo>)info
              row: (NSInteger)row
    dropOperation: (NSTableViewDropOperation)operation
{
  FLSavedMessages *saved = [FLSavedMessages sharedMessages];
  NSInteger from = _draggedRow;
  NSInteger count = (NSInteger)[[saved messages] count];
  NSInteger to;

  if ([info draggingSource] != table || from < 0 || from >= count || row < 0 || row > count)
    {
      return NO;
    }
  /* `row` is the gap the message is dropped into, counted with the message still in its old place. */
  to = (from < row) ? row - 1 : row;
  [saved moveMessageAtIndex: (NSUInteger)from toIndex: (NSUInteger)to];
  [table selectRowIndexes: [NSIndexSet indexSetWithIndex: (NSUInteger)to] byExtendingSelection: NO];
  return YES;
}

#pragma mark - Actions

- (void)add: (id)sender
{
  FLSavedMessages *saved = [FLSavedMessages sharedMessages];
  NSString *text = _(@"New message");
  NSString *problem = nil;
  NSInteger row;
  int number = 2;

  /* The list holds no text twice, and "+" may be clicked twice. */
  while ([[saved messages] containsObject: text])
    {
      text = [NSString stringWithFormat: @"%@ %d", _(@"New message"), number++];
    }
  if (![saved addMessage: text problem: &problem])
    {
      [self complain: problem];
      return;
    }
  row = (NSInteger)[[saved messages] count] - 1;
  [_table selectRowIndexes: [NSIndexSet indexSetWithIndex: (NSUInteger)row] byExtendingSelection: NO];
  [_table scrollRowToVisible: row];
  /* Straight into editing: the placeholder text is there to be typed over. */
  [_table editColumn: 0 row: row withEvent: nil select: YES];
}

- (void)remove: (id)sender
{
  NSInteger row = [_table selectedRow];

  if ([self selectedMessage] != nil)
    {
      [[FLSavedMessages sharedMessages] removeMessageAtIndex: (NSUInteger)row];
    }
}

/* Kept with the message as soon as it is something a device takes; until then it is not sent either. */
- (void)presentationChanged: (id)sender
{
  FLSavedMessages *saved = [FLSavedMessages sharedMessages];
  NSString *problem = nil;
  FLMessageOptions *options = [_presentation optionsWithProblem: &problem];

  if ([self selectedMessage] == nil)
    {
      return;
    }
  if (options != nil && ![options isEqual: _shownOptions])
    {
      /* Before the list announces the change: the fields already show this. */
      ASSIGN(_shownOptions, options);
      [saved setOptions: options atIndex: (NSUInteger)[_table selectedRow] problem: &problem];
    }
  ASSIGN(_problem, problem);
  [self updateControls];
}

- (void)send: (id)sender
{
  FLDevice *device = [_main selectedDevice];
  NSString *problem = nil;

  [_main sendCommand: [FLCommand showMessage: [self selectedMessage]
                                     options: [[self selectedOptions] optionsFilledFrom: [FLMessageOptionsFields defaultsOfDevice: device]]
                                      device: device
                                     problem: &problem]
            toDevice: device
             problem: problem];
}

@end
