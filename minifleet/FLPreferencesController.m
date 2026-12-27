/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLPreferencesController.h"
#import "FLBrokerSettings.h"
#import "FLPane.h"
#import <GNUstepBase/GNUstep.h>

NSString * const FLBrokerSettingsDidChangeNotification = @"FLBrokerSettingsDidChangeNotification";

static const CGFloat FLPreferencesWidth = 500.0;

@implementation FLPreferencesController

+ (FLPreferencesController *)sharedController
{
  static FLPreferencesController *shared = nil;

  if (shared == nil)
    {
      shared = [FLPreferencesController new];
    }
  return shared;
}

- (NSTextField *)label: (NSString *)text
{
  NSTextField *label = AUTORELEASE([[NSTextField alloc] initWithFrame: NSZeroRect]);

  [label setStringValue: text];
  [label setBezeled: NO];
  [label setDrawsBackground: NO];
  [label setEditable: NO];
  [label setSelectable: NO];
  [label setAlignment: NSRightTextAlignment];
  [label setFont: [NSFont systemFontOfSize: 13]];
  [[_window contentView] addSubview: label];
  return label;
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
  NSArray *titles = [NSArray arrayWithObjects: _(@"Server:"), _(@"Port:"), _(@"User Name:"), _(@"Password:"),
                             _(@"Certificate Authority:"), nil];
  NSMutableArray *labels = [NSMutableArray array];
  NSMutableArray *fields = [NSMutableArray array];
  FLPaneView *content;
  CGFloat labelWidth, x, y, height;
  NSUInteger i;

  self = [super init];
  if (self == nil)
    {
      return nil;
    }
  /* Five field rows, the TLS checkbox, a two-line note and the buttons. */
  height = FL_CONTENT_TOP_MARGIN + 6 * FL_ROW_PITCH + 2 * FL_SMALL_LABEL_HEIGHT + FL_SPACE_16
    + FL_BUTTON_HEIGHT + FL_CONTENT_BOTTOM_MARGIN;
  _window = [[NSWindow alloc] initWithContentRect: NSMakeRect(200, 200, FLPreferencesWidth, height)
                                        styleMask: (NSTitledWindowMask | NSClosableWindowMask)
                                          backing: NSBackingStoreBuffered
                                            defer: NO];
  [_window setTitle: _(@"Fleet Preferences")];
  [_window setReleasedWhenClosed: NO];
  content = AUTORELEASE([[FLPaneView alloc] initWithFrame: NSMakeRect(0, 0, FLPreferencesWidth, height)]);
  [_window setContentView: content];

  for (i = 0; i < [titles count]; i++)
    {
      NSTextField *field = AUTORELEASE([[(i == 3 ? [NSSecureTextField class] : [NSTextField class]) alloc]
                                         initWithFrame: NSZeroRect]);

      [labels addObject: [self label: [titles objectAtIndex: i]]];
      [field setFont: [NSFont systemFontOfSize: 13]];
      [content addSubview: field];
      [fields addObject: field];
    }
  _host = [fields objectAtIndex: 0];
  _port = [fields objectAtIndex: 1];
  _user = [fields objectAtIndex: 2];
  _password = [fields objectAtIndex: 3];
  _CAFile = [fields objectAtIndex: 4];
  [[_CAFile cell] setPlaceholderString: _(@"System certificates")];
  _tls = AUTORELEASE([[NSButton alloc] initWithFrame: NSZeroRect]);
  [_tls setButtonType: NSSwitchButton];
  [_tls setTitle: _(@"Use TLS")];
  [_tls setFont: [NSFont systemFontOfSize: 13]];
  [content addSubview: _tls];
  _note = AUTORELEASE([[NSTextField alloc] initWithFrame: NSZeroRect]);
  [_note setBezeled: NO];
  [_note setDrawsBackground: NO];
  [_note setEditable: NO];
  [_note setSelectable: NO];
  [_note setFont: [NSFont systemFontOfSize: 11]];
  [_note setTextColor: [NSColor disabledControlTextColor]];
  [_note setStringValue: [NSString stringWithFormat:
    _(@"Stored in %@, readable only by you. The connection exists only while the Fleet window is open."),
    [[FLBrokerSettings defaultPath] stringByAbbreviatingWithTildeInPath]]];
  [content addSubview: _note];
  _import = [self button: _(@"Import...") action: @selector(import:)];
  _save = [self button: _(@"Save") action: @selector(save:)];
  [_save setKeyEquivalent: @"\r"];

  labelWidth = [FLPane widthOfLabels: labels];
  x = FL_CONTENT_SIDE_MARGIN + labelWidth + FL_SPACE_8;
  y = FL_CONTENT_TOP_MARGIN;
  for (i = 0; i < [fields count]; i++)
    {
      CGFloat width = (i == 1) ? 70 : FLPreferencesWidth - FL_CONTENT_SIDE_MARGIN - x;

      [[labels objectAtIndex: i] setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y + 3, labelWidth, FL_LABEL_HEIGHT)];
      [[fields objectAtIndex: i] setFrame: NSMakeRect(x, y, width, FL_FIELD_HEIGHT)];
      y += FL_ROW_PITCH;
      if (i == 3)
        {
          [_tls setFrame: NSMakeRect(x, y + 2, FLPreferencesWidth - FL_CONTENT_SIDE_MARGIN - x, FL_CHECKBOX_HEIGHT)];
          y += FL_ROW_PITCH;
        }
    }
  [_note setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y, FLPreferencesWidth - 2 * FL_CONTENT_SIDE_MARGIN,
                              2 * FL_SMALL_LABEL_HEIGHT)];
  y += 2 * FL_SMALL_LABEL_HEIGHT + FL_SPACE_16;
  [FLPane placeButtons: [NSArray arrayWithObjects: _import, _save, nil]
              endingAt: FLPreferencesWidth - FL_CONTENT_SIDE_MARGIN
                     y: y];
  return self;
}

- (void)dealloc
{
  RELEASE(_window);
  [super dealloc];
}

- (void)showSettings: (FLBrokerSettings *)settings
{
  [_host setStringValue: [settings host]];
  [_port setStringValue: [NSString stringWithFormat: @"%d", (int)[settings port]]];
  [_user setStringValue: [settings user]];
  [_password setStringValue: [settings password]];
  [_tls setState: [settings usesTLS] ? NSOnState : NSOffState];
  [_CAFile setStringValue: [settings CAFile]];
}

- (void)showWindow
{
  NSString *path = [FLBrokerSettings defaultPath];
  NSError *error = nil;
  FLBrokerSettings *settings = [FLBrokerSettings settingsWithContentsOfFile: path error: &error];
  BOOL wasVisible = [_window isVisible];

  if (!wasVisible)
    {
      /* No file yet: the empty form with the defaults. */
      [self showSettings: settings != nil ? settings : AUTORELEASE([FLBrokerSettings new])];
      [_window center];
    }
  [_window makeKeyAndOrderFront: self];
  if (!wasVisible && settings == nil && [[NSFileManager defaultManager] fileExistsAtPath: path])
    {
      /* A file that is there but cannot be used is said, or Save would replace it without a word. */
      [self complain: [NSString stringWithFormat: _(@"The settings file cannot be used: %@ Save replaces it."),
                                [error localizedDescription]]];
    }
}

- (void)complain: (NSString *)text
{
  NSAlert *alert = AUTORELEASE([[NSAlert alloc] init]);

  [alert setMessageText: text];
  [alert addButtonWithTitle: _(@"OK")];
  [alert beginSheetModalForWindow: _window modalDelegate: nil didEndSelector: NULL contextInfo: NULL];
}

- (void)save: (id)sender
{
  FLBrokerSettings *settings = AUTORELEASE([FLBrokerSettings new]);
  NSScanner *scanner = [NSScanner scannerWithString: [_port stringValue]];
  NSString *problem;
  NSError *error = nil;
  int port = 0;

  if (![scanner scanInt: &port] || ![scanner isAtEnd])
    {
      /* Not 0 silently: -validationProblem then says what a port is. */
      port = -1;
    }
  [settings setHost: [[_host stringValue] stringByTrimmingCharactersInSet: [NSCharacterSet whitespaceCharacterSet]]];
  [settings setPort: port];
  [settings setUser: [_user stringValue]];
  [settings setPassword: [_password stringValue]];
  [settings setUsesTLS: [_tls state] == NSOnState];
  [settings setCAFile: [[_CAFile stringValue] stringByExpandingTildeInPath]];
  problem = [settings validationProblem];
  if (problem != nil)
    {
      [self complain: problem];
      return;
    }
  if (![settings writeToFile: [FLBrokerSettings defaultPath] error: &error])
    {
      [self complain: [error localizedDescription]];
      return;
    }
  [_window close];
  [[NSNotificationCenter defaultCenter] postNotificationName: FLBrokerSettingsDidChangeNotification object: self];
}

/* A minitv mqtt.conf, or a device file of minitunnel (JSON with the same values in its "broker" object). */
- (FLBrokerSettings *)settingsFromFile: (NSString *)path error: (NSError **)error
{
  NSData *data = [NSData dataWithContentsOfFile: path];
  id json = nil;
  NSDictionary *broker;
  NSMutableString *text;
  NSEnumerator *e;
  NSString *key;

  if ([[path pathExtension] isEqualToString: @"json"] && data != nil)
    {
      NS_DURING
        {
          json = [NSJSONSerialization JSONObjectWithData: data options: 0 error: NULL];
        }
      NS_HANDLER
        {
          json = nil;
        }
      NS_ENDHANDLER
      broker = [json isKindOfClass: [NSDictionary class]] ? [json objectForKey: @"broker"] : nil;
      if (![broker isKindOfClass: [NSDictionary class]])
        {
          if (error != NULL)
            {
              *error = [NSError errorWithDomain: FLBrokerSettingsErrorDomain code: 2 userInfo:
                [NSDictionary dictionaryWithObject: _(@"This file names no broker.") forKey: NSLocalizedDescriptionKey]];
            }
          return nil;
        }
      /* Through the same parser as the settings file, so that both are checked the same way. Only the
         values this app has, and none that would end its line and begin another setting. */
      text = [NSMutableString string];
      e = [[NSArray arrayWithObjects: @"host", @"port", @"user", @"password", @"tls", @"cafile", nil] objectEnumerator];
      while ((key = [e nextObject]) != nil)
        {
          id value = [broker objectForKey: key];
          NSString *word;

          if (value == nil || value == [NSNull null])
            {
              continue;
            }
          word = [key isEqualToString: @"tls"] ? ([value boolValue] ? @"on" : @"off") : FLStringFromJSONScalar(value);
          if (word == nil || [word rangeOfCharacterFromSet: [NSCharacterSet newlineCharacterSet]].location != NSNotFound)
            {
              if (error != NULL)
                {
                  *error = [NSError errorWithDomain: FLBrokerSettingsErrorDomain code: 2 userInfo:
                    [NSDictionary dictionaryWithObject: _(@"This file names no broker.") forKey: NSLocalizedDescriptionKey]];
                }
              return nil;
            }
          [text appendFormat: @"%@=%@\n", key, word];
        }
      return [FLBrokerSettings settingsWithString: text error: error];
    }
  return [FLBrokerSettings settingsWithContentsOfFile: path error: error];
}

- (void)import: (id)sender
{
  NSOpenPanel *panel = [NSOpenPanel openPanel];
  NSError *error = nil;
  FLBrokerSettings *settings;

  [panel setCanChooseDirectories: NO];
  [panel setAllowsMultipleSelection: NO];
  [panel setTitle: _(@"Import Broker Settings")];
  if ([panel runModal] != NSOKButton || [[panel filenames] count] == 0)
    {
      return;
    }
  settings = [self settingsFromFile: [[panel filenames] objectAtIndex: 0] error: &error];
  if (settings == nil || [[settings host] length] == 0)
    {
      [self complain: error != nil ? [error localizedDescription] : _(@"This file names no broker.")];
      return;
    }
  /* Shown, not saved: the user looks at it and decides. */
  [self showSettings: settings];
}

@end
