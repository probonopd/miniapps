/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLLoginSheet.h"
#import "FLPane.h"
#import "FLMetrics.h"
#import <GNUstepBase/GNUstep.h>

static const CGFloat FLLoginWidth = 620;
static const CGFloat FLLoginPortWidth = 70;
static const CGFloat FLLoginRowHeight = 17;
static const CGFloat FLLoginDetailWidth = 200;
/* What a table adds to the sum of its columns: the bezel and the gaps between them. */
static const CGFloat FLLoginTableChrome = 12;
/* A cell draws its text a little inside its frame. */
static const CGFloat FLLoginCellInset = 10;

@implementation FLLoginSheet

+ (NSString *)titleOfStep: (NSString *)identifier
{
  NSDictionary *titles = [NSDictionary dictionaryWithObjectsAndKeys:
    _(@"This computer logs in with the new login"), @"local",
    _(@"Reach the device over its current login"), @"connect",
    _(@"Device stores the new login as a candidate"), @"store",
    _(@"Device logs in with the new login"), @"probe",
    _(@"Device tries the new login, the old one stays"), @"trial",
    _(@"This computer confirms over the new login"), @"confirm",
    _(@"Device is seen over the new login"), @"live",
    _(@"Device takes the new login into use"), @"commit",
    _(@"This computer records the device's new login"), @"record",
    _(@"Call app on the device gets the new login"), @"callapp",
    nil];

  return [titles objectForKey: identifier];
}

+ (NSString *)noteForCancelEffect: (FLLoginCancelEffect)effect
{
  switch (effect)
    {
      case FLLoginCancelBeforeDevice:
        return _(@"Cancel stops now. The device has not been asked to do anything yet.");
      case FLLoginCancelDuringTrial:
        return _(@"Cancel stops the trial. The device keeps its current login; a trial that is not confirmed ends by itself within 5 minutes.");
      case FLLoginCancelRefused:
        return _(@"This cannot be stopped now: the new login is being taken into use and recorded on this computer. Stopping here could leave it unknown which login the device has.");
      case FLLoginCancelStopping:
        return _(@"Stopping. Waiting for the minitunnel program to end.");
      case FLLoginCancelNothingRunning:
        break;
    }
  return _(@"Test Only runs every check and changes nothing. Change runs the same checks and changes the device only when all of them passed.");
}

+ (NSString *)summaryOfChange: (FLLoginChange *)change deviceName: (NSString *)deviceName
{
  NSString *format = nil;

  switch ([change outcome])
    {
      case FLLoginOutcomeNone:
        return @"";
      case FLLoginOutcomeDone:
        format = [change isTestOnly] ? _(@"Test passed: %@ can use the new login. Nothing was changed.")
                                     : _(@"Done: %@ now uses the new login.");
        break;
      case FLLoginOutcomeUnchanged:
        format = [change isTestOnly] ? _(@"Test failed: %@ cannot use the new login. Nothing was changed.")
                                     : _(@"Not changed: %@ still uses its old login.");
        break;
      case FLLoginOutcomeChangedPartly:
        format = _(@"%@ now uses the new login, but a later step failed.");
        break;
      case FLLoginOutcomeDeviceSilent:
        format = _(@"Not known whether %@ uses the old or the new login: it did not answer.");
        break;
      case FLLoginOutcomeRefused:
        format = _(@"The minitunnel program did not accept this login. %@ was not changed.");
        break;
      case FLLoginOutcomeStopped:
        format = _(@"Stopped: %@ keeps its old login.");
        break;
      case FLLoginOutcomeUnknown:
        if ([change commitDone])
          {
            format = _(@"%@ now uses the new login, but the minitunnel program did not end properly.");
          }
        else if ([change commitBegan])
          {
            format = _(@"Unknown whether %@ uses the old or the new login: the minitunnel program ended while the device was switching.");
          }
        else
          {
            format = _(@"The minitunnel program did not end properly. %@ was not asked to switch and keeps its old login.");
          }
        break;
    }
  return [NSString stringWithFormat: format, deviceName];
}

- (CGFloat)widthOfCellTexts: (NSArray *)texts
{
  NSDictionary *attributes = [NSDictionary dictionaryWithObject: [AUTORELEASE([NSTextFieldCell new]) font]
                                                         forKey: NSFontAttributeName];
  NSEnumerator *e = [texts objectEnumerator];
  NSString *text;
  CGFloat width = 0;

  while ((text = [e nextObject]) != nil)
    {
      width = MAX(width, ceil([text sizeWithAttributes: attributes].width));
    }
  return width + FLLoginCellInset;
}

- (NSString *)titleOfRow: (NSInteger)row
{
  return [NSString stringWithFormat: @"%d. %@", (int)row + 1,
                   [FLLoginSheet titleOfStep: [[FLLoginChange stepIdentifiers] objectAtIndex: row]]];
}

- (CGFloat)widthOfStepColumn
{
  NSMutableArray *titles = [NSMutableArray array];
  NSUInteger i;

  for (i = 0; i < [[FLLoginChange stepIdentifiers] count]; i++)
    {
      [titles addObject: [self titleOfRow: (NSInteger)i]];
    }
  return [self widthOfCellTexts: titles];
}

- (CGFloat)widthOfStateColumn
{
  return [self widthOfCellTexts: [NSArray arrayWithObjects: _(@"State"), _(@"running..."), _(@"done"), _(@"failed"),
                                          _(@"skipped"), _(@"interrupted"), _(@"not in a test"), nil]];
}

- (NSTextField *)secureField
{
  NSTextField *field = AUTORELEASE([[NSSecureTextField alloc] initWithFrame: NSZeroRect]);

  [field setFont: [NSFont systemFontOfSize: 13]];
  [[_panel contentView] addSubview: field];
  return field;
}

- (NSTextField *)wrappingText: (NSString *)string small: (BOOL)small
{
  NSTextField *text = [self text: string small: small];

  [[text cell] setWraps: YES];
  return text;
}

- (id)initWithTool: (NSString *)tool name: (NSString *)name deviceName: (NSString *)deviceName
{
  NSArray *titles = [NSArray arrayWithObjects: _(@"Server:"), _(@"Port:"), _(@"User name:"), _(@"Password:"),
                             _(@"Owner key passphrase:"), nil];
  NSArray *identifiers = [NSArray arrayWithObjects: @"step", @"state", @"detail", nil];
  NSArray *headers = [NSArray arrayWithObjects: _(@"Step"), _(@"State"), _(@"Details"), nil];
  NSMutableArray *labels = [NSMutableArray array];
  CGFloat widths[3];
  CGFloat width, inner, right, labelWidth, x, y, tableHeight;
  NSScrollView *scroll;
  NSTextField *intro, *note;
  NSUInteger i;

  self = [super initWithTitle: _(@"Change MQTT Login") size: NSMakeSize(FLLoginWidth, 600)];
  if (self == nil)
    {
      return nil;
    }
  /* No step is cut, in any language: the sheet is as wide as its list needs. */
  widths[0] = [self widthOfStepColumn];
  widths[1] = [self widthOfStateColumn];
  widths[2] = FLLoginDetailWidth;
  width = MAX(FLLoginWidth, 2 * FL_CONTENT_SIDE_MARGIN + widths[0] + widths[1] + widths[2] + FLLoginTableChrome);
  _tool = [tool copy];
  _name = [name copy];
  _deviceName = [deviceName copy];
  inner = width - 2 * FL_CONTENT_SIDE_MARGIN;
  right = width - FL_CONTENT_SIDE_MARGIN;
  y = FL_CONTENT_TOP_MARGIN;

  intro = [self wrappingText: [NSString stringWithFormat:
    _(@"The new MQTT login for %@ (minitunnel device \"%@\"). The device tests it by itself and keeps its current login until the new one is proven to work. The topic stays as it is."),
    deviceName, name] small: NO];
  [intro setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y, inner, 3 * FL_LABEL_HEIGHT)];
  y += 3 * FL_LABEL_HEIGHT + FL_SPACE_12;

  for (i = 0; i < [titles count]; i++)
    {
      NSTextField *label = [self text: [titles objectAtIndex: i] small: NO];

      [label setAlignment: NSRightTextAlignment];
      [labels addObject: label];
    }
  labelWidth = [FLPane widthOfLabels: labels];
  x = FL_CONTENT_SIDE_MARGIN + labelWidth + FL_SPACE_8;

  _server = [self field];
  [_server setDelegate: (id)self];
  [[labels objectAtIndex: 0] setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y + 3, labelWidth, FL_LABEL_HEIGHT)];
  [_server setFrame: NSMakeRect(x, y, right - x, FL_FIELD_HEIGHT)];
  y += FL_ROW_PITCH;

  _port = [self numberField];
  [_port setStringValue: @"8883"];
  [[labels objectAtIndex: 1] setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y + 3, labelWidth, FL_LABEL_HEIGHT)];
  [_port setFrame: NSMakeRect(x, y, FLLoginPortWidth, FL_FIELD_HEIGHT)];
  _tls = [self button: _(@"Encrypted connection (TLS)") action: NULL];
  [_tls setButtonType: NSSwitchButton];
  [_tls setBezelStyle: NSRegularSquareBezelStyle];
  [_tls setState: NSOnState];
  [_tls setFrame: NSMakeRect(x + FLLoginPortWidth + FL_SPACE_16, y + 2, right - x - FLLoginPortWidth - FL_SPACE_16,
                             FL_CHECKBOX_HEIGHT)];
  y += FL_ROW_PITCH;

  _user = [self field];
  [[labels objectAtIndex: 2] setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y + 3, labelWidth, FL_LABEL_HEIGHT)];
  [_user setFrame: NSMakeRect(x, y, right - x, FL_FIELD_HEIGHT)];
  y += FL_ROW_PITCH;

  _password = [self secureField];
  [[labels objectAtIndex: 3] setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y + 3, labelWidth, FL_LABEL_HEIGHT)];
  [_password setFrame: NSMakeRect(x, y, right - x, FL_FIELD_HEIGHT)];
  y += FL_ROW_PITCH;

  _passphrase = [self secureField];
  [[labels objectAtIndex: 4] setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y + 3, labelWidth, FL_LABEL_HEIGHT)];
  [_passphrase setFrame: NSMakeRect(x, y, right - x, FL_FIELD_HEIGHT)];
  y += FL_FIELD_HEIGHT + 4;
  /* Why a second secret is asked for: the password travels to the device signed with this key, never over the broker. */
  note = [self wrappingText: _(@"Of this computer's minitunnel owner key; leave empty if it has none. It signs the request to the device.")
                      small: YES];
  [note setFrame: NSMakeRect(x, y, right - x, 2 * FL_SMALL_LABEL_HEIGHT)];
  y += 2 * FL_SMALL_LABEL_HEIGHT + FL_SPACE_16;

  _table = AUTORELEASE([[NSTableView alloc] initWithFrame: NSMakeRect(0, 0, inner, 200)]);
  widths[2] = inner - widths[0] - widths[1] - FLLoginTableChrome;
  for (i = 0; i < [identifiers count]; i++)
    {
      NSTableColumn *column = AUTORELEASE([[NSTableColumn alloc] initWithIdentifier: [identifiers objectAtIndex: i]]);

      [[column headerCell] setStringValue: [headers objectAtIndex: i]];
      [column setEditable: NO];
      [column setWidth: widths[i]];
      [_table addTableColumn: column];
    }
  [_table setRowHeight: FLLoginRowHeight];
  [_table setColumnAutoresizingStyle: NSTableViewLastColumnOnlyAutoresizingStyle];
  [_table setAllowsColumnReordering: NO];
  [_table setDataSource: (id)self];
  [_table setDelegate: (id)self];
  /* Every step in view at once: a list that scrolls would hide where the run is. */
  tableHeight = NSHeight([[_table headerView] frame]) + [[FLLoginChange stepIdentifiers] count] * FLLoginRowHeight + 4;
  scroll = AUTORELEASE([[NSScrollView alloc] initWithFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y, inner, tableHeight)]);
  [scroll setBorderType: NSBezelBorder];
  [scroll setHasVerticalScroller: NO];
  [scroll setHasHorizontalScroller: NO];
  [scroll setDocumentView: _table];
  [[_panel contentView] addSubview: scroll];
  y += tableHeight + FL_SPACE_12;

  _result = [self wrappingText: @"" small: NO];
  [_result setFont: [NSFont boldSystemFontOfSize: 13]];
  [_result setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y, inner, 2 * FL_LABEL_HEIGHT)];
  y += 2 * FL_LABEL_HEIGHT + 4;
  _resultDetail = [self wrappingText: @"" small: YES];
  [_resultDetail setTextColor: [NSColor controlTextColor]];
  [_resultDetail setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y, inner, 3 * FL_SMALL_LABEL_HEIGHT)];
  y += 3 * FL_SMALL_LABEL_HEIGHT + FL_SPACE_12;

  _cancelNote = [self wrappingText: @"" small: YES];
  [_cancelNote setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y, inner, 2 * FL_SMALL_LABEL_HEIGHT)];
  y += 2 * FL_SMALL_LABEL_HEIGHT + FL_SPACE_16;

  _testOnly = [self button: _(@"Test Only") action: @selector(testOnly:)];
  _cancel = [self button: _(@"Cancel") action: @selector(cancel:)];
  _change = [self button: _(@"Change") action: @selector(change:)];
  /* No Return for Change: a device's login is not changed by a key pressed out of habit. */
  [_cancel setKeyEquivalent: @"\e"];
  [FLPane placeButtons: [NSArray arrayWithObjects: _cancel, _change, nil] endingAt: right y: y];
  [_testOnly setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y, [FLPane widthOfButton: _testOnly], FL_BUTTON_HEIGHT)];
  y += FL_BUTTON_HEIGHT + FL_CONTENT_BOTTOM_MARGIN;
  [_panel setContentSize: NSMakeSize(width, y)];

  /* A code-built panel has no key view loop of its own; Tab has to walk the fields. */
  [_server setNextKeyView: _port];
  [_port setNextKeyView: _user];
  [_user setNextKeyView: _password];
  [_password setNextKeyView: _passphrase];
  [_passphrase setNextKeyView: _server];
  [_panel setInitialFirstResponder: _server];
  [self update];
  return self;
}

- (void)dealloc
{
  [_run setDelegate: nil];
  [_table setDataSource: nil];
  [_table setDelegate: nil];
  RELEASE(_run);
  RELEASE(_tool);
  RELEASE(_name);
  RELEASE(_deviceName);
  [super dealloc];
}

- (BOOL)isOpen
{
  return _open;
}

- (BOOL)isBusy
{
  return [_run isRunning];
}

- (void)beginOnWindow: (NSWindow *)window
{
  _open = YES;
  [super beginOnWindow: window];
}

#pragma mark - Showing

- (void)update
{
  BOOL busy = [self isBusy];
  FLLoginCancelEffect effect = [_run cancelEffect];
  NSEnumerator *e = [[NSArray arrayWithObjects: _server, _port, _tls, _user, _password, _passphrase, _testOnly, _change, nil]
                      objectEnumerator];
  id control;

  while ((control = [e nextObject]) != nil)
    {
      [control setEnabled: !busy];
    }
  [_cancel setEnabled: !busy || effect == FLLoginCancelBeforeDevice || effect == FLLoginCancelDuringTrial];
  /* Once there is a result to read, the button no longer cancels anything. */
  [_cancel setTitle: !busy && _run != nil ? _(@"Close") : _(@"Cancel")];
  [_cancelNote setStringValue: [FLLoginSheet noteForCancelEffect: effect]];
  [_table reloadData];
}

- (void)showProblem: (NSString *)problem
{
  [_result setTextColor: [NSColor redColor]];
  [_result setStringValue: problem];
  [_resultDetail setStringValue: @""];
}

- (void)showResult
{
  FLLoginOutcome outcome = [_run outcome];
  /* Red is for what went wrong; a stop the user asked for did not. */
  BOOL good = outcome == FLLoginOutcomeDone || outcome == FLLoginOutcomeStopped;
  NSMutableArray *details = [NSMutableArray array];
  NSEnumerator *e = [[_run steps] objectEnumerator];
  FLLoginStep *step;

  /* The list's last column is narrow; why a step failed is what the user needs in full. */
  while ((step = [e nextObject]) != nil)
    {
      if ([step state] == FLLoginStepFailed && [[step detail] length] > 0)
        {
          [details addObject: [NSString stringWithFormat: @"%@: %@", [FLLoginSheet titleOfStep: [step identifier]],
                                        [step detail]]];
        }
    }
  [_result setTextColor: good ? [NSColor controlTextColor] : [NSColor redColor]];
  [_result setStringValue: [FLLoginSheet summaryOfChange: _run deviceName: _deviceName]];
  if ([[_run resultText] length] > 0)
    {
      [details addObject: [_run resultText]];
    }
  if (outcome == FLLoginOutcomeStopped && [[_run stepWithIdentifier: @"store"] state] != FLLoginStepPending)
    {
      /* The device may still be in its trial for a moment: said, so that a short hiccup of it is no surprise. */
      [details addObject: _(@"If the device had begun a trial, it ends it by itself within 5 minutes.")];
    }
  if (outcome == FLLoginOutcomeDeviceSilent)
    {
      /* What the user can do wrong now is delete a login the device may still need, and what puts things right is
         simply asking the device again. */
      [details addObject: _(@"Keep both logins at the broker for now. When the device is reachable again, press Test Only: minitunnel then asks the device which login it has and puts this computer's record right.")];
    }
  else if ([_run commitDone])
    {
      /* Fleet may still need the old login for the devices that have not moved; when to switch is the user's call. */
      [details addObject: _(@"Fleet's own login was not changed. Change it in Preferences once every device uses the new one.")];
    }
  [_resultDetail setStringValue: [details componentsJoinedByString: @"\n"]];
}

- (NSInteger)numberOfRowsInTableView: (NSTableView *)table
{
  return (NSInteger)[[FLLoginChange stepIdentifiers] count];
}

- (NSString *)wordForStep: (FLLoginStep *)step
{
  switch ([step state])
    {
      case FLLoginStepRunning:
        /* The command ended in the middle of this step: it must not look as if it still went on. */
        return [_run isRunning] ? _(@"running...") : _(@"interrupted");
      case FLLoginStepDone:
        return _(@"done");
      case FLLoginStepFailed:
        return _(@"failed");
      case FLLoginStepSkipped:
        return _(@"skipped");
      case FLLoginStepPending:
        break;
    }
  /* The last three steps are the change itself: a test leaves them out on purpose, which should not look unfinished. */
  if ([_run isTestOnly] && [[FLLoginChange stepIdentifiers] indexOfObject: [step identifier]]
                             >= [[FLLoginChange stepIdentifiers] indexOfObject: @"commit"])
    {
      return _(@"not in a test");
    }
  return @"";
}

- (id)tableView: (NSTableView *)table objectValueForTableColumn: (NSTableColumn *)column row: (NSInteger)row
{
  NSString *identifier = [[FLLoginChange stepIdentifiers] objectAtIndex: row];
  FLLoginStep *step = [_run stepWithIdentifier: identifier];

  if ([[column identifier] isEqualToString: @"step"])
    {
      return [self titleOfRow: row];
    }
  if ([[column identifier] isEqualToString: @"state"])
    {
      return step != nil ? [self wordForStep: step] : (NSString *)@"";
    }
  return step != nil ? [step detail] : (NSString *)@"";
}

- (void)tableView: (NSTableView *)table willDisplayCell: (id)cell forTableColumn: (NSTableColumn *)column row: (NSInteger)row
{
  FLLoginStep *step = [_run stepWithIdentifier: [[FLLoginChange stepIdentifiers] objectAtIndex: row]];

  if ([cell respondsToSelector: @selector(setTextColor:)])
    {
      [cell setTextColor: [step state] == FLLoginStepFailed ? [NSColor redColor] : [NSColor controlTextColor]];
    }
}

- (BOOL)tableView: (NSTableView *)table shouldSelectRow: (NSInteger)row
{
  /* A list to read: a selected row would look like something to act on. */
  return NO;
}

#pragma mark - Acting

/* A pasted address (mqtts://host:8883) says port and TLS as well: they go where the user sees and can correct them. */
- (void)takeApartServerText
{
  NSNumber *port = nil, *tls = nil;
  NSString *host = [FLLoginChange hostInServerText: [_server stringValue] port: &port tls: &tls];

  if (host == nil)
    {
      return;
    }
  [_server setStringValue: host];
  if (port != nil)
    {
      [_port setStringValue: [port stringValue]];
    }
  if (tls != nil)
    {
      [_tls setState: [tls boolValue] ? NSOnState : NSOffState];
    }
}

- (void)controlTextDidEndEditing: (NSNotification *)notification
{
  if ([notification object] == _server)
    {
      [self takeApartServerText];
    }
}

- (void)startTestOnly: (BOOL)testOnly
{
  NSString *problem = nil;
  NSDictionary *login;
  FLLoginChange *run;
  BOOL valid = YES;
  NSNumber *port;

  /* The field being typed in has not handed over its text yet. */
  [_panel makeFirstResponder: nil];
  [self takeApartServerText];
  port = [self numberInField: _port valid: &valid];
  login = [FLLoginChange loginWithServer: [_server stringValue]
                                    port: valid ? port : (NSNumber *)nil
                                     tls: [_tls state] == NSOnState
                                    user: [_user stringValue]
                                password: [_password stringValue]
                              passphrase: [_passphrase stringValue]
                                 problem: &problem];
  if (login == nil)
    {
      [self showProblem: problem];
      return;
    }
  run = AUTORELEASE([[FLLoginChange alloc] initWithTool: _tool name: _name login: login testOnly: testOnly]);
  [run setDelegate: self];
  /* A sheet's events may be handled in the modal mode: the command's lines have to arrive there too. */
  [run setRunLoopModes: [NSArray arrayWithObjects: NSDefaultRunLoopMode, NSModalPanelRunLoopMode,
                                 NSEventTrackingRunLoopMode, nil]];
  if (![run startWithProblem: &problem])
    {
      [self showProblem: problem];
      return;
    }
  [_run setDelegate: nil];
  ASSIGN(_run, run);
  [_result setTextColor: [NSColor controlTextColor]];
  [_result setStringValue: testOnly ? _(@"Testing...") : _(@"Changing...")];
  [_resultDetail setStringValue: @""];
  [self update];
}

- (void)testOnly: (id)sender
{
  [self startTestOnly: YES];
}

- (void)change: (id)sender
{
  [self startTestOnly: NO];
}

- (void)cancel: (id)sender
{
  if (![self isBusy])
    {
      /* The secrets go with the sheet: it is built anew for the next device. */
      [_password setStringValue: @""];
      [_passphrase setStringValue: @""];
      _open = NO;
      [self endSheet];
      return;
    }
  /* The sheet stays: what became of the device is known only when the command has ended. */
  [_run cancel];
  [self update];
}

- (void)loginChangeDidProgress: (FLLoginChange *)change
{
  [self update];
}

- (void)loginChangeDidFinish: (FLLoginChange *)change
{
  [self showResult];
  [self update];
}

@end
