/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLMainWindowController.h"
#import "FLDeviceCell.h"
#import "FLNowPane.h"
#import "FLSchedulePane.h"
#import "FLListPanes.h"
#import "FLTextPanes.h"
#import "FLBrokerSettings.h"
#import "FLCallSetup.h"
#import <GNUstepBase/GNUstep.h>

/* How long the list of minitunnel's devices is believed: menus are validated far more often than it changes. */
static const NSTimeInterval FLLoginNamesAge = 10;

static const CGFloat FLHeaderHeight = 58.0;
/* How long a remark about one action stays in the status bar before the connection state returns. */
static const NSTimeInterval FLNoticeSeconds = 8.0;
/* The device list shows "No update for N min": once in a while is often enough. */
static const NSTimeInterval FLClockSeconds = 20.0;

static const CGFloat FLSpinnerSize = 32;
/* Retained messages arrive within a second or so; a slow network needs some more. */
static const NSTimeInterval FLDeviceWaitSeconds = 6;

@interface FLRootView : FLPaneView
@end

@interface FLMainWindowController (Private)
- (void)buildWindow;
- (void)refresh;
- (void)showNotice: (NSString *)text;
- (void)layoutInBounds: (NSRect)bounds;
@end

@implementation FLRootView
@end

@implementation FLMainWindowController

- (id)init
{
  self = [super init];
  if (self != nil)
    {
      _fleet = [FLFleet new];
      [[NSNotificationCenter defaultCenter] addObserver: self
                                               selector: @selector(fleetDidChange:)
                                                   name: FLFleetDidChangeNotification
                                                 object: _fleet];
      [self buildWindow];
    }
  return self;
}

- (void)dealloc
{
  [[NSNotificationCenter defaultCenter] removeObserver: self];
  [NSObject cancelPreviousPerformRequestsWithTarget: self];
  [_clock invalidate];
  [_callWindow close];
  RELEASE(_callWindow);
  RELEASE(_callSetup);
  RELEASE(_loginSheet);
  RELEASE(_loginNames);
  RELEASE(_loginNamesDate);
  [_client setDelegate: nil];
  [_client stop];
  RELEASE(_client);
  /* The window's views point at us and at the panes without retaining: they go first. */
  [_deviceTable setDataSource: nil];
  [_deviceTable setDelegate: nil];
  [_window setDelegate: nil];
  RELEASE(_window);
  RELEASE(_panes);
  RELEASE(_fleet);
  RELEASE(_selectedTopic);
  RELEASE(_connectionProblem);
  RELEASE(_notice);
  [super dealloc];
}

- (NSTextField *)textWithFont: (NSFont *)font inView: (NSView *)view
{
  NSTextField *text = AUTORELEASE([[NSTextField alloc] initWithFrame: NSZeroRect]);

  [text setBezeled: NO];
  [text setDrawsBackground: NO];
  [text setEditable: NO];
  [text setSelectable: NO];
  [text setFont: font];
  [[text cell] setLineBreakMode: NSLineBreakByTruncatingTail];
  [view addSubview: text];
  return text;
}

- (NSBox *)lineInView: (NSView *)view
{
  NSBox *line = AUTORELEASE([[NSBox alloc] initWithFrame: NSZeroRect]);

  [line setBoxType: NSBoxSeparator];
  [view addSubview: line];
  return line;
}

- (void)buildWindow
{
  FLRootView *root;
  NSTableColumn *column;
  Class classes[] = { [FLNowPane class], [FLSchedulePane class], [FLSettingsPane class], [FLPlaylistPane class],
                      [FLShellPane class], [FLDataPane class], [FLActivityPane class] };
  NSMutableArray *panes = [NSMutableArray array];
  NSUInteger i;

  _window = [[NSWindow alloc] initWithContentRect: NSMakeRect(120, 120, 1000, 660)
                                        styleMask: (NSTitledWindowMask | NSClosableWindowMask
                                                    | NSMiniaturizableWindowMask | NSResizableWindowMask)
                                          backing: NSBackingStoreBuffered
                                            defer: NO];
  [_window setTitle: _(@"Fleet")];
  [_window setReleasedWhenClosed: NO];
  [_window setContentMinSize: NSMakeSize(940, 630)];
  [_window setDelegate: (id)self];
  [_window setFrameAutosaveName: @"FleetMainWindow"];
  /* A frame saved by an earlier version can be smaller than what the panes need now, and is restored as it is. */
  if (NSHeight([[_window contentView] frame]) < 630 || NSWidth([[_window contentView] frame]) < 940)
    {
      [_window setContentSize: NSMakeSize(MAX(NSWidth([[_window contentView] frame]), 940),
                                          MAX(NSHeight([[_window contentView] frame]), 630))];
    }

  root = AUTORELEASE([[FLRootView alloc] initWithFrame: [[_window contentView] frame]]);
  [_window setContentView: root];

  _deviceTable = AUTORELEASE([[NSTableView alloc] initWithFrame: NSMakeRect(0, 0, FL_SIDEBAR_WIDTH, 300)]);
  column = AUTORELEASE([[NSTableColumn alloc] initWithIdentifier: @"device"]);
  [column setDataCell: AUTORELEASE([[FLDeviceCell alloc] init])];
  [column setEditable: NO];
  [column setWidth: FL_SIDEBAR_WIDTH - 4];
  [_deviceTable addTableColumn: column];
  [_deviceTable setHeaderView: nil];
  [_deviceTable setRowHeight: FL_SIDEBAR_ROW_HEIGHT];
  [_deviceTable setIntercellSpacing: NSMakeSize(0, 0)];
  /* An empty selection must be allowed: a table that forbids it selects its last row on every reload. */
  [_deviceTable setAllowsEmptySelection: YES];
  [_deviceTable setColumnAutoresizingStyle: NSTableViewLastColumnOnlyAutoresizingStyle];
  [_deviceTable setDataSource: (id)self];
  [_deviceTable setDelegate: (id)self];
  _deviceScroll = AUTORELEASE([[NSScrollView alloc] initWithFrame: NSMakeRect(0, 0, FL_SIDEBAR_WIDTH, 300)]);
  [_deviceScroll setHasVerticalScroller: YES];
  [_deviceScroll setAutohidesScrollers: YES];
  [_deviceScroll setBorderType: NSNoBorder];
  [_deviceScroll setDocumentView: _deviceTable];
  [root addSubview: _deviceScroll];
  _sidebarLine = [self lineInView: root];
  _statusLine = [self lineInView: root];

  _status = [self textWithFont: [NSFont systemFontOfSize: 11] inView: root];
  _name = [self textWithFont: [NSFont boldSystemFontOfSize: 16] inView: root];
  _summary = [self textWithFont: [NSFont systemFontOfSize: 11] inView: root];
  [_summary setTextColor: [NSColor disabledControlTextColor]];
  _placeholder = [self textWithFont: [NSFont systemFontOfSize: 13] inView: root];
  [_placeholder setTextColor: [NSColor disabledControlTextColor]];
  [_placeholder setAlignment: NSCenterTextAlignment];
  _spinner = AUTORELEASE([[NSProgressIndicator alloc] initWithFrame: NSZeroRect]);
  [_spinner setStyle: NSProgressIndicatorSpinningStyle];
  [_spinner setIndeterminate: YES];
  [_spinner setDisplayedWhenStopped: NO];
  [root addSubview: _spinner];

  _tabs = AUTORELEASE([[NSTabView alloc] initWithFrame: NSMakeRect(0, 0, 600, 400)]);
  [_tabs setDelegate: (id)self];
  [root addSubview: _tabs];

  for (i = 0; i < sizeof(classes) / sizeof(classes[0]); i++)
    {
      [panes addObject: AUTORELEASE([[classes[i] alloc] initWithHost: self])];
    }
  ASSIGN(_panes, panes);
  _nowPane = [panes objectAtIndex: 0];

  [root setOwner: self];
  [self layoutInBounds: [root bounds]];
  [self refresh];
}

/* Called by the root view (top-left origin) whenever the window's size changes. */
- (void)layoutInBounds: (NSRect)bounds
{
  CGFloat width = NSWidth(bounds), height = NSHeight(bounds);
  CGFloat contentHeight = height - FL_STATUS_BAR_HEIGHT;
  CGFloat detailX = FL_SIDEBAR_WIDTH + 1;
  CGFloat detailWidth = width - detailX;
  NSUInteger i;

  [_deviceScroll setFrame: NSMakeRect(0, 0, FL_SIDEBAR_WIDTH, contentHeight)];
  [_sidebarLine setFrame: NSMakeRect(FL_SIDEBAR_WIDTH, 0, 1, contentHeight)];
  [_statusLine setFrame: NSMakeRect(0, contentHeight, width, 1)];
  [_status setFrame: NSMakeRect(FL_SPACE_12, contentHeight + 5, width - 2 * FL_SPACE_12, FL_SMALL_LABEL_HEIGHT)];
  [_name setFrame: NSMakeRect(detailX + FL_CONTENT_SIDE_MARGIN, FL_CONTENT_TOP_MARGIN,
                              detailWidth - 2 * FL_CONTENT_SIDE_MARGIN, 21)];
  [_summary setFrame: NSMakeRect(detailX + FL_CONTENT_SIDE_MARGIN, FL_CONTENT_TOP_MARGIN + 22,
                                 detailWidth - 2 * FL_CONTENT_SIDE_MARGIN, FL_SMALL_LABEL_HEIGHT)];
  [_tabs setFrame: NSMakeRect(detailX + FL_SPACE_12, FLHeaderHeight, detailWidth - 2 * FL_SPACE_12,
                              contentHeight - FLHeaderHeight - FL_SPACE_12)];
  [_placeholder setFrame: NSMakeRect(detailX + FL_CONTENT_SIDE_MARGIN, floor(contentHeight / 2) - 20,
                                     detailWidth - 2 * FL_CONTENT_SIDE_MARGIN, 40)];
  [_spinner setFrame: NSMakeRect(detailX + floor((detailWidth - FLSpinnerSize) / 2),
                                 floor(contentHeight / 2) - 20 - FL_SPACE_12 - FLSpinnerSize,
                                 FLSpinnerSize, FLSpinnerSize)];
  /* The tab view places only the selected item's view; the others would keep a stale size and origin. */
  for (i = 0; i < (NSUInteger)[_tabs numberOfTabViewItems]; i++)
    {
      [[[_tabs tabViewItemAtIndex: (NSInteger)i] view] setFrame: [_tabs contentRect]];
    }
}

- (void)showWindow
{
  [_window makeKeyAndOrderFront: self];
  if (_clock == nil)
    {
      _clock = [NSTimer scheduledTimerWithTimeInterval: FLClockSeconds
                                                target: self
                                              selector: @selector(clockTick:)
                                              userInfo: nil
                                               repeats: YES];
    }
  if (_client == nil)
    {
      [self reconnect: nil];
    }
}

- (NSWindow *)window
{
  return _window;
}

- (void)windowWillClose: (NSNotification *)notification
{
  /* Connected only while the window is open. */
  [_clock invalidate];
  _clock = nil;
  [self hangUpCall];
  [_client setDelegate: nil];
  [_client stop];
  DESTROY(_client);
}

- (void)hangUpCall
{
  if (![_callWindow isActive])
    {
      return;
    }
  [_callWindow close];
  /* The connection's own thread sends it; ending right away would take the thread along before it did.
     A device that misses it still ends the call by itself once it hears nothing more. */
  [NSThread sleepForTimeInterval: 0.5];
}

#pragma mark - Connection

- (void)reconnect: (id)sender
{
  NSError *error = nil;
  NSString *problem = nil;
  FLBrokerSettings *settings;

  [_client setDelegate: nil];
  [_client stop];
  DESTROY(_client);
  [_fleet reset];
  DESTROY(_connectionProblem);
  settings = [FLBrokerSettings settingsWithContentsOfFile: [FLBrokerSettings defaultPath] error: &error];
  if (settings == nil)
    {
      ASSIGN(_connectionProblem, [error localizedDescription]);
    }
  else
    {
      _client = [[FLMQTTClient alloc] initWithSettings: settings filters: [FLFleet subscriptionFilters]];
      [_client setDelegate: self];
      /* Also under a sheet and while a slider is dragged: the fleet goes on reporting. */
      [_client setRunLoopModes: [NSArray arrayWithObjects: NSDefaultRunLoopMode, NSModalPanelRunLoopMode,
                                         NSEventTrackingRunLoopMode, nil]];
      if (![_client startWithProblem: &problem])
        {
          ASSIGN(_connectionProblem, problem);
          DESTROY(_client);
        }
    }
  [self refresh];
}

- (BOOL)isConnected
{
  return [_client state] == FLClientStateConnected;
}

- (void)clientDidChangeState: (FLMQTTClient *)client
{
  if ([client state] == FLClientStateConnected)
    {
      DESTROY(_connectionProblem);
      /* The broker sends every retained message again; what was known may have been removed meanwhile. */
      [_fleet reset];
      _waitingForDevices = YES;
      [NSObject cancelPreviousPerformRequestsWithTarget: self selector: @selector(stopWaiting) object: nil];
      [self performSelector: @selector(stopWaiting) withObject: nil afterDelay: FLDeviceWaitSeconds];
    }
  [self refresh];
}

- (void)stopWaiting
{
  _waitingForDevices = NO;
  [self refresh];
}

- (void)client: (FLMQTTClient *)client didFailWithProblem: (NSString *)problem
{
  ASSIGN(_connectionProblem, problem);
  [self refresh];
}

- (void)client: (FLMQTTClient *)client didReceiveMessage: (FLMessage *)message
{
  /* The answer to a call from here and its end come below the device's call topic; the fleet shows them too. */
  [_callWindow handleMessage: message];
  [_fleet handleMessage: message];
}

- (void)fleetDidChange: (NSNotification *)notification
{
  /* Hundreds of retained messages arrive at once after connecting: one redraw for all of them. */
  if (!_refreshPending)
    {
      _refreshPending = YES;
      [self performSelector: @selector(refresh) withObject: nil afterDelay: 0.05];
    }
}

- (void)clockTick: (NSTimer *)timer
{
  [self refresh];
}

#pragma mark - Showing

- (FLDevice *)selectedDevice
{
  return _selectedTopic != nil ? [_fleet deviceWithTopic: _selectedTopic] : nil;
}

- (void)updateStatus
{
  NSString *text;
  NSUInteger count = [[_fleet devices] count];

  if (_notice != nil)
    {
      text = _notice;
    }
  else if (_connectionProblem != nil)
    {
      text = _connectionProblem;
    }
  else if ([self isConnected])
    {
      text = count == 1 ? _(@"Connected - 1 device")
                        : [NSString stringWithFormat: _(@"Connected - %d devices"), (int)count];
    }
  else if (_client != nil)
    {
      text = _(@"Connecting...");
    }
  else
    {
      text = _(@"Not connected");
    }
  [_status setStringValue: text];
}

- (void)updateTabsForDevice: (FLDevice *)device
{
  NSMutableArray *wanted = [NSMutableArray array];
  NSMutableArray *shown = [NSMutableArray array];
  NSString *selected = [[_tabs selectedTabViewItem] identifier];
  NSUInteger i;

  for (i = 0; i < [_panes count]; i++)
    {
      FLPane *pane = [_panes objectAtIndex: i];

      if (device != nil && [[pane class] appliesToDevice: device])
        {
          [wanted addObject: pane];
        }
    }
  for (i = 0; i < (NSUInteger)[_tabs numberOfTabViewItems]; i++)
    {
      [shown addObject: [[_tabs tabViewItemAtIndex: (NSInteger)i] identifier]];
    }
  if (![[wanted valueForKey: @"className"] isEqual: shown])
    {
      while ([_tabs numberOfTabViewItems] > 0)
        {
          [_tabs removeTabViewItem: [_tabs tabViewItemAtIndex: 0]];
        }
      for (i = 0; i < [wanted count]; i++)
        {
          FLPane *pane = [wanted objectAtIndex: i];
          NSTabViewItem *item = AUTORELEASE([[NSTabViewItem alloc] initWithIdentifier: [pane className]]);

          [item setLabel: [[pane class] title]];
          [item setView: [pane view]];
          [_tabs addTabViewItem: item];
          [[pane view] setFrame: [_tabs contentRect]];
        }
      /* The tab the user was on, where the other device has it too. */
      if (selected != nil && [[wanted valueForKey: @"className"] containsObject: selected])
        {
          [_tabs selectTabViewItemWithIdentifier: selected];
        }
      else if ([wanted count] > 0)
        {
          [_tabs selectTabViewItemAtIndex: 0];
        }
    }
  for (i = 0; i < [_panes count]; i++)
    {
      FLPane *pane = [_panes objectAtIndex: i];

      [pane setDevice: [wanted containsObject: pane] ? device : nil];
    }
}

- (void)refresh
{
  NSArray *devices = [_fleet devices];
  FLDevice *device;
  NSUInteger index;

  NSEnumerator *menus = [[[NSApp mainMenu] itemArray] objectEnumerator];
  NSMenuItem *menu;

  _refreshPending = NO;
  [NSObject cancelPreviousPerformRequestsWithTarget: self selector: @selector(refresh) object: nil];
  /* The menu bar lives in another process and shows the items as they were last validated: without this
     it keeps offering, or refusing, what was right for the device selected before. Done when this method
     returns, with the new selection in place. */
  while ((menu = [menus nextObject]) != nil)
    {
      [[menu submenu] performSelector: @selector(update) withObject: nil afterDelay: 0];
    }
  if ([self selectedDevice] == nil)
    {
      /* Nothing chosen yet, or the chosen device is gone: the first one, so that the window is never empty. */
      ASSIGN(_selectedTopic, [devices count] > 0 ? [[devices objectAtIndex: 0] topic] : nil);
    }
  device = [self selectedDevice];
  _reloadingTable = YES;
  [_deviceTable reloadData];
  index = device != nil ? [devices indexOfObjectIdenticalTo: device] : NSNotFound;
  if (index != NSNotFound)
    {
      [_deviceTable selectRowIndexes: [NSIndexSet indexSetWithIndex: index] byExtendingSelection: NO];
    }
  else
    {
      [_deviceTable deselectAll: nil];
    }
  _reloadingTable = NO;

  [_name setHidden: device == nil];
  [_summary setHidden: device == nil];
  [_tabs setHidden: device == nil];
  [_placeholder setHidden: device != nil];
  if (device != nil)
    {
      NSString *summary = [device summaryAtDate: [NSDate date]];
      NSMutableArray *parts = [NSMutableArray array];

      [_name setStringValue: [device displayName]];
      if ([summary length] > 0)
        {
          [parts addObject: summary];
        }
      /* The topic is how other tools name the device; it is left out where it is the name shown above. */
      if (![[device topic] isEqualToString: [device displayName]])
        {
          [parts addObject: [device topic]];
        }
      /* The call app is part of the device, so its state is told here and not in a row of its own. */
      if ([device callAvailability] == FLAvailabilityOnline)
        {
          [parts addObject: _(@"ready for calls")];
        }
      else if ([device callAvailability] == FLAvailabilityOffline)
        {
          [parts addObject: _(@"call app offline")];
        }
      if ([device statusIsStale])
        {
          [parts addObject: _(@"its status on the broker still says offline")];
        }
      [_summary setStringValue: [parts componentsJoinedByString: @" - "]];
    }
  else
    {
      [_placeholder setStringValue: [FLFleet emptyTextWithProblem: _connectionProblem
                                                       connected: [self isConnected]
                                                      connecting: _client != nil
                                                         waiting: _waitingForDevices]];
    }
  if (device == nil && _connectionProblem == nil && _client != nil && (![self isConnected] || _waitingForDevices))
    {
      [_spinner startAnimation: self];
    }
  else
    {
      [_spinner stopAnimation: self];
    }
  [self updateTabsForDevice: device];
  [self updateStatus];
}

- (NSInteger)numberOfRowsInTableView: (NSTableView *)table
{
  return (NSInteger)[[_fleet devices] count];
}

- (id)tableView: (NSTableView *)table objectValueForTableColumn: (NSTableColumn *)column row: (NSInteger)row
{
  NSArray *devices = [_fleet devices];

  /* A device can leave between the table counting its rows and drawing them. */
  return (row >= 0 && row < (NSInteger)[devices count]) ? [devices objectAtIndex: (NSUInteger)row] : nil;
}

- (void)tableViewSelectionDidChange: (NSNotification *)notification
{
  NSInteger row = [_deviceTable selectedRow];
  NSArray *devices = [_fleet devices];

  if (_reloadingTable || row < 0 || row >= (NSInteger)[devices count])
    {
      return;
    }
  ASSIGN(_selectedTopic, [[devices objectAtIndex: (NSUInteger)row] topic]);
  [self refresh];
}

#pragma mark - Pane host

- (void)clearNotice
{
  DESTROY(_notice);
  [self updateStatus];
}

- (void)showProblem: (NSString *)problem
{
  [self showNotice: problem];
}

- (void)showNotice: (NSString *)text
{
  ASSIGN(_notice, text);
  [NSObject cancelPreviousPerformRequestsWithTarget: self selector: @selector(clearNotice) object: nil];
  [self performSelector: @selector(clearNotice) withObject: nil afterDelay: FLNoticeSeconds];
  [self updateStatus];
}

- (BOOL)sendCommand: (FLCommand *)command toDevice: (FLDevice *)device problem: (NSString *)problem
{
  NSString *trouble = problem;

  if (command == nil || device == nil || ![_client publish: command problem: &trouble])
    {
      [self showProblem: trouble != nil ? trouble : _(@"Not connected to the broker.")];
      return NO;
    }
  /* No activity entry and no refresh here: the broker sends the command back to us like to everyone else,
     and that copy is what the activity shows (it proves the broker has it). */
  [self showNotice: [NSString stringWithFormat: _(@"Sent to %@: %@"), [device displayName],
                               [command plainDescriptionForDevice: device]]];
  return YES;
}

#pragma mark - Calls from this computer

- (BOOL)publish: (FLCommand *)command problem: (NSString **)problem
{
  if (_client == nil)
    {
      return NO;
    }
  return [_client publish: command problem: problem];
}

- (void)callWindowDidClose: (NSNotification *)notification
{
  if ([notification object] == _callWindow)
    {
      [[NSNotificationCenter defaultCenter] removeObserver: self name: FLCallWindowDidCloseNotification object: _callWindow];
      /* The window is still closing: let go of it when that is over. */
      AUTORELEASE(_callWindow);
      _callWindow = nil;
    }
}

- (void)startCallToDevice: (FLDevice *)device babyphone: (BOOL)babyphone
{
  NSString *callTopic = [device reachableCallTopic];
  NSString *problem = nil;

  if (_callWindow != nil)
    {
      [_callWindow showWindow];
      if ([_callWindow isActive])
        {
          [self showProblem: _(@"This computer is in a call already.")];
          return;
        }
      [_callWindow close];
    }
  if (device == nil || callTopic == nil || ![self isConnected])
    {
      [self reportCallFailure: device == nil || [self isConnected]
        ? [NSString stringWithFormat: _(@"%@ has no call app (minicall) online."), device != nil ? [device displayName] : (NSString *)@"-"]
        : _(@"Not connected to the broker.")
                    babyphone: babyphone];
      return;
    }
  _callWindow = [[FLCallWindowController alloc] initWithCallTopic: callTopic
                                                         peerName: [device displayName]
                                                        babyphone: babyphone
                                                        publisher: self];
  [[NSNotificationCenter defaultCenter] addObserver: self
                                           selector: @selector(callWindowDidClose:)
                                               name: FLCallWindowDidCloseNotification
                                             object: _callWindow];
  if (![_callWindow startWithProblem: &problem])
    {
      [_callWindow close];
      [self reportCallFailure: problem babyphone: babyphone];
    }
}

- (void)reportCallFailure: (NSString *)problem babyphone: (BOOL)babyphone
{
  NSAlert *alert = AUTORELEASE([[NSAlert alloc] init]);

  [alert setMessageText: babyphone ? _(@"The babyphone cannot be started.") : _(@"The call cannot be made.")];
  if (problem != nil)
    {
      [alert setInformativeText: problem];
    }
  [alert addButtonWithTitle: _(@"OK")];
  [alert beginSheetModalForWindow: _window modalDelegate: nil didEndSelector: NULL contextInfo: NULL];
}

- (void)startBabyphone: (id)sender
{
  [self startCallToDevice: [self selectedDevice] babyphone: YES];
}

- (void)startCall: (id)sender
{
  [self startCallToDevice: [self selectedDevice] babyphone: NO];
}

- (void)showCallSetup: (id)sender
{
  /* Built anew each time: the lines show the name and key of the moment. */
  ASSIGN(_callSetup, AUTORELEASE([FLCallSetupSheet new]));
  [_callSetup beginOnWindow: _window];
}

#pragma mark - Login change

/* The name minitunnel knows the device by, nil when it does not know it (then its login cannot be changed from
   here: a phone's call app, a device never provisioned on this computer). */
- (NSString *)loginNameOfDevice: (FLDevice *)device fresh: (BOOL)fresh problem: (NSString **)problem
{
  if (device == nil)
    {
      return nil;
    }
  if (fresh || _loginNamesDate == nil || -[_loginNamesDate timeIntervalSinceNow] > FLLoginNamesAge)
    {
      ASSIGN(_loginNames, [FLLoginChange namesByTopicWithTool: [[FLCallSetup sharedSetup] signerPath] problem: problem]);
      ASSIGN(_loginNamesDate, [NSDate date]);
    }
  return [_loginNames objectForKey: [device topic]];
}

- (BOOL)isChangingLogin
{
  return [_loginSheet isBusy];
}

- (void)showLoginChange: (id)sender
{
  FLDevice *device = [self selectedDevice];
  NSString *problem = nil;
  NSString *name;

  if ([_loginSheet isOpen])
    {
      return;
    }
  /* Asked anew: the menu's answer may be seconds old, and the name decides which device is changed. */
  name = [self loginNameOfDevice: device fresh: YES problem: &problem];
  if (name == nil)
    {
      [self showProblem: problem != nil ? problem
        : [NSString stringWithFormat: _(@"minitunnel on this computer does not know %@."), [device displayName]]];
      return;
    }
  /* Built anew each time: it is for this device, and no secret typed for another one stays in it. */
  ASSIGN(_loginSheet, AUTORELEASE([[FLLoginSheet alloc] initWithTool: [[FLCallSetup sharedSetup] signerPath]
                                                                name: name
                                                          deviceName: [device displayName]]));
  [_loginSheet beginOnWindow: _window];
}

- (BOOL)windowShouldClose: (id)sender
{
  /* Closing the window ends the app and with it the command, at whatever step it is. */
  return ![self isChangingLogin];
}

#pragma mark - Menus

- (FLDevice *)selectedTelevision
{
  FLDevice *device = [self selectedDevice];

  return [device kind] == FLDeviceKindTelevision ? device : nil;
}

- (void)goHome: (id)sender
{
  [self sendCommand: [FLCommand goHomeOnDevice: [self selectedTelevision]] toDevice: [self selectedTelevision] problem: nil];
}

- (void)reloadPlaylist: (id)sender
{
  [self sendCommand: [FLCommand reloadPlaylistOnDevice: [self selectedTelevision]]
           toDevice: [self selectedTelevision] problem: nil];
}

- (void)clearMessage: (id)sender
{
  [self sendCommand: [FLCommand clearMessageOnDevice: [self selectedTelevision]]
           toDevice: [self selectedTelevision] problem: nil];
}

- (void)screenOn: (id)sender
{
  [self sendCommand: [FLCommand setScreenOn: YES device: [self selectedTelevision]]
           toDevice: [self selectedTelevision] problem: nil];
}

- (void)screenOff: (id)sender
{
  [self sendCommand: [FLCommand setScreenOn: NO device: [self selectedTelevision]]
           toDevice: [self selectedTelevision] problem: nil];
}

- (void)standby: (id)sender
{
  [_nowPane requestPowerAction: @"standby"];
}

- (void)selectTab: (id)sender
{
  if ([sender tag] < [_tabs numberOfTabViewItems])
    {
      [_tabs selectTabViewItemAtIndex: [sender tag]];
    }
}

- (BOOL)validateMenuItem: (id <NSMenuItem>)item
{
  SEL action = [item action];
  FLDevice *tv = [self selectedTelevision];

  if (sel_isEqual(action, @selector(selectTab:)))
    {
      BOOL there = [item tag] < [_tabs numberOfTabViewItems] && ![_tabs isHidden];

      /* The menu names what the shortcut opens for the selected device, which differs from kind to kind. */
      [item setTitle: there ? [[_tabs tabViewItemAtIndex: [item tag]] label]
                            : [NSString stringWithFormat: _(@"Tab %d"), (int)[item tag] + 1]];
      return there;
    }
  if (sel_isEqual(action, @selector(reconnect:)))
    {
      return [_window isVisible];
    }
  if (sel_isEqual(action, @selector(showCallSetup:)))
    {
      return [_window isVisible];
    }
  if (sel_isEqual(action, @selector(showLoginChange:)))
    {
      /* Needs no connection of Fleet's own: the command makes its own way to the device. */
      return [_window isVisible] && ![_loginSheet isOpen]
        && [self loginNameOfDevice: [self selectedDevice] fresh: NO problem: NULL] != nil;
    }
  if (sel_isEqual(action, @selector(startBabyphone:)) || sel_isEqual(action, @selector(startCall:)))
    {
      return [self isConnected] && [[self selectedDevice] reachableCallTopic] != nil && ![_callWindow isActive];
    }
  if (sel_isEqual(action, @selector(standby:)))
    {
      return tv != nil && [self isConnected];
    }
  /* The rest are commands to the TV app, which must be there to hear them. */
  return tv != nil && [self isConnected] && [tv availabilityAtDate: [NSDate date]] != FLAvailabilityOffline;
}

@end
