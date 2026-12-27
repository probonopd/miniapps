/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLNowPane.h"
#import "FLSavedMessages.h"
#import "FLSavedMessagesController.h"
#import <GNUstepBase/GNUstep.h>

@implementation FLNowPane

+ (BOOL)appliesToDevice: (FLDevice *)device
{
  return [device kind] == FLDeviceKindTelevision;
}

+ (NSString *)title
{
  return _(@"Now");
}

- (void)dealloc
{
  [[NSNotificationCenter defaultCenter] removeObserver: self];
  RELEASE(_labels);
  RELEASE(_presentation);
  RELEASE(_shownOptions);
  RELEASE(_optionsDevice);
  RELEASE(_stations);
  RELEASE(_channelNames);
  RELEASE(_powerButtons);
  RELEASE(_pendingUntil);
  RELEASE(_askedDevice);
  [super dealloc];
}

- (void)setDevice: (FLDevice *)device
{
  if (device != _device)
    {
      _pendingVolume = -1;
    }
  [super setDevice: device];
}

/* The menu behind "Saved": the messages to pick from, then what can be done with the list. */
- (void)rebuildSavedMenu
{
  NSMenuItem *item;

  [_saved removeAllItems];
  /* A pull-down shows its first item as its title. */
  [_saved addItemWithTitle: _(@"Saved")];
  if ([FLSavedMessagesController addSavedMessagesToMenu: [_saved menu] target: self action: @selector(pickSaved:)] > 0)
    {
      [[_saved menu] addItem: [NSMenuItem separatorItem]];
    }
  item = (NSMenuItem *)[[_saved menu] addItemWithTitle: _(@"Save Typed Message")
                                                action: @selector(saveTyped:)
                                         keyEquivalent: @""];
  [item setTarget: self];
  item = (NSMenuItem *)[[_saved menu] addItemWithTitle: _(@"Manage Saved Messages...")
                                                action: @selector(manageSaved:)
                                         keyEquivalent: @""];
  [item setTarget: self];
}

- (void)pickSaved: (id)sender
{
  NSArray *messages = [[FLSavedMessages sharedMessages] messages];
  NSInteger index = [sender tag];

  if (index >= 0 && index < (NSInteger)[messages count])
    {
      /* Into the field, not sent: picking is not yet deciding to disturb someone. */
      [_message setStringValue: [messages objectAtIndex: (NSUInteger)index]];
      [_presentation showOptions: [[FLSavedMessages sharedMessages] optionsAtIndex: (NSUInteger)index] device: _device];
    }
}

- (void)saveTyped: (id)sender
{
  NSString *problem = nil;
  FLMessageOptions *options = [_presentation optionsWithProblem: &problem];

  if (options == nil || ![[FLSavedMessages sharedMessages] addMessage: [_message stringValue] options: options problem: &problem])
    {
      [_host showProblem: problem];
    }
}

/* A message is presented as the device is set, until the user says otherwise: the controls follow the
   device and its settings as long as they still show what was put there. */
- (void)showDefaultsIfUntouched
{
  NSString *problem = nil;
  FLMessageOptions *now = [_presentation optionsWithProblem: &problem];
  FLMessageOptions *defaults = [FLMessageOptionsFields defaultsOfDevice: _device];

  if (_shownOptions == nil || _device != _optionsDevice || ([now isEqual: _shownOptions] && ![defaults isEqual: _shownOptions]))
    {
      [_presentation showOptions: nil device: _device];
      ASSIGN(_shownOptions, defaults);
      ASSIGN(_optionsDevice, _device);
    }
}

- (void)clearMessage: (id)sender
{
  [self send: [FLCommand clearMessageOnDevice: _device] problem: nil];
}

- (void)manageSaved: (id)sender
{
  [NSApp sendAction: @selector(showSavedMessages:) to: nil from: self];
}

- (void)buildView
{
  NSMutableArray *labels = [NSMutableArray array];
  NSMutableArray *power = [NSMutableArray array];
  NSArray *actions = [FLCommand powerActions];
  /* In the order of +powerActions. The last three get an ellipsis: they ask before they act. */
  NSArray *titles = [NSArray arrayWithObjects: _(@"Standby"), _(@"Wake"), _(@"Deep Standby..."),
                             _(@"Power Off..."), _(@"Restart..."), nil];
  NSUInteger i;

  [labels addObject: [self addLabel: _(@"Channel:")]];
  _channel = AUTORELEASE([[NSPopUpButton alloc] initWithFrame: NSZeroRect pullsDown: NO]);
  [_channel setTarget: self];
  [_channel setAction: @selector(channelChosen:)];
  [_view addSubview: _channel];

  /* Only while the radio plays: its stations are the device's own list, which a TV channel has no use for. */
  [labels addObject: [self addLabel: _(@"Station:")]];
  _station = AUTORELEASE([[NSPopUpButton alloc] initWithFrame: NSZeroRect pullsDown: NO]);
  [_station setTarget: self];
  [_station setAction: @selector(stationChosen:)];
  [_view addSubview: _station];

  [labels addObject: [self addLabel: _(@"Volume:")]];
  _volume = AUTORELEASE([[NSSlider alloc] initWithFrame: NSMakeRect(0, 0, 200, FL_FIELD_HEIGHT)]);
  [_volume setMinValue: 0];
  [_volume setMaxValue: 100];
  /* One command when the knob is let go: the broker allows ten messages a second. */
  [_volume setContinuous: NO];
  [_volume setTarget: self];
  [_volume setAction: @selector(volumeChanged:)];
  [_view addSubview: _volume];
  _volumeValue = [self addLabel: @""];
  [_volumeValue setAlignment: NSLeftTextAlignment];

  /* What the power button on the device's own screen does; only for devices that take it over MQTT. */
  [labels addObject: [self addLabel: _(@"TV:")]];
  _powerValue = [self addLabel: @""];
  [_powerValue setAlignment: NSLeftTextAlignment];
  _turnOff = [self addButton: _(@"Turn Off") action: @selector(turnOff:)];
  _turnOn = [self addButton: _(@"Turn On") action: @selector(turnOn:)];

  [labels addObject: [self addLabel: _(@"Screen:")]];
  _screenValue = [self addLabel: @""];
  [_screenValue setAlignment: NSLeftTextAlignment];
  _screenOff = [self addButton: _(@"Screen Off") action: @selector(screenOff:)];
  _screenOn = [self addButton: _(@"Screen On") action: @selector(screenOn:)];

  [labels addObject: [self addLabel: _(@"Message:")]];
  _message = [self addFieldWithAction: @selector(sendMessage:)];
  _messageSend = [self addButton: _(@"Send") action: @selector(sendMessage:)];
  /* Next to Send: ending a message is as common as sending one. */
  _messageClear = [self addButton: _(@"Clear") action: @selector(clearMessage:)];
  _saved = AUTORELEASE([[NSPopUpButton alloc] initWithFrame: NSZeroRect pullsDown: YES]);
  [_saved setFont: [NSFont systemFontOfSize: 13]];
  [_saved setAutoenablesItems: NO];
  [_view addSubview: _saved];
  [self rebuildSavedMenu];
  [[NSNotificationCenter defaultCenter] addObserver: self
                                           selector: @selector(rebuildSavedMenu)
                                               name: FLSavedMessagesDidChangeNotification
                                             object: [FLSavedMessages sharedMessages]];

  _presentation = [[FLMessageOptionsFields alloc] initInView: _view];
  [labels addObjectsFromArray: [_presentation labels]];

  [labels addObject: [self addLabel: _(@"Play:")]];
  _address = [self addFieldWithAction: @selector(play:)];
  [[_address cell] setPlaceholderString: @"https://"];
  _play = [self addButton: _(@"Play") action: @selector(play:)];

  [labels addObject: [self addLabel: _(@"Call:")]];
  _contact = [self addFieldWithAction: @selector(call:)];
  [[_contact cell] setPlaceholderString: _(@"Name of a contact on the device")];
  _call = [self addButton: _(@"Call") action: @selector(call:)];
  _hangUp = [self addButton: _(@"Hang Up") action: @selector(hangUp:)];

  [labels addObject: [self addLabel: _(@"Video Call:")]];
  _room = [self addFieldWithAction: @selector(joinVideoCall:)];
  [[_room cell] setPlaceholderString: _(@"Room")];
  _join = [self addButton: _(@"Join") action: @selector(joinVideoCall:)];
  _leave = [self addButton: _(@"Leave") action: @selector(leaveVideoCall:)];

  /* Calls from this computer to the device's call app, where the rows above make the device call. */
  [labels addObject: [self addLabel: _(@"From here:")]];
  _babyphone = [self addButton: _(@"Babyphone") action: @selector(startBabyphone:)];
  _callHere = [self addButton: _(@"Call") action: @selector(startCallFromHere:)];

  _home = [self addButton: _(@"Go to TV") action: @selector(goHome:)];
  _reloadPlaylist = [self addButton: _(@"Reload Playlist") action: @selector(reloadPlaylist:)];

  _powerLine = AUTORELEASE([[NSBox alloc] initWithFrame: NSMakeRect(0, 0, 100, 1)]);
  [_powerLine setBoxType: NSBoxSeparator];
  [_view addSubview: _powerLine];
  _pendingVolume = -1;
  _powerTitle = [self addLabel: _(@"Power:")];
  [labels addObject: _powerTitle];
  for (i = 0; i < [actions count]; i++)
    {
      NSButton *button = [self addButton: [titles objectAtIndex: i] action: @selector(power:)];

      [button setTag: (NSInteger)i];
      [power addObject: button];
    }
  ASSIGN(_labels, labels);
  ASSIGN(_powerButtons, power);
}

/* The buttons at the right form two columns of one width, so that every row ends the same way. */
- (CGFloat)buttonColumnWidth
{
  NSArray *buttons = [NSArray arrayWithObjects: _turnOff, _turnOn, _screenOff, _screenOn, _messageSend, _messageClear, _saved,
                              _play, _call, _hangUp, _join, _leave, _babyphone, _callHere, nil];
  CGFloat width = 0;
  NSUInteger i;

  for (i = 0; i < [buttons count]; i++)
    {
      width = MAX(width, [FLPane widthOfButton: [buttons objectAtIndex: i]]);
    }
  return width;
}

- (void)layoutInBounds: (NSRect)bounds
{
  CGFloat labelWidth = [FLPane widthOfLabels: _labels];
  CGFloat left = FL_CONTENT_SIDE_MARGIN;
  CGFloat x = left + labelWidth + FL_SPACE_8;
  CGFloat right = NSWidth(bounds) - FL_CONTENT_SIDE_MARGIN;
  CGFloat y = FL_CONTENT_TOP_MARGIN;
  CGFloat column = [self buttonColumnWidth];
  CGFloat second = right - column;
  CGFloat first = second - FL_BUTTON_INTERSPACE - column;
  CGFloat fieldWidth = first - FL_BUTTON_INTERSPACE - x;
  NSMutableArray *powerViews = [NSMutableArray arrayWithObjects: _powerLine, _powerTitle, nil];
  NSUInteger row = 0, i;
  CGFloat px, lowest, shift;

#define LABEL() [[_labels objectAtIndex: row++] setFrame: \
    NSMakeRect(left, y + 3, labelWidth, FL_LABEL_HEIGHT)]
#define FIRST(button) [button setFrame: NSMakeRect(first, y + 1, column, FL_BUTTON_HEIGHT)]
#define SECOND(button) [button setFrame: NSMakeRect(second, y + 1, column, FL_BUTTON_HEIGHT)]
#define FIELD(view) [view setFrame: NSMakeRect(x, y, fieldWidth, FL_FIELD_HEIGHT)]

  /* The two buttons of this row have long titles in some languages; they take their own widths, so that
     the columns below stay as narrow as the short titles allow. */
  LABEL();
  px = [FLPane placeButtons: [NSArray arrayWithObjects: _home, _reloadPlaylist, nil] endingAt: right y: y + 1];
  [_channel setFrame: NSMakeRect(x, y, MIN(fieldWidth, px - FL_BUTTON_INTERSPACE - x), FL_FIELD_HEIGHT)];
  y += FL_ROW_PITCH;

  /* A row that does not apply takes no room: the rows below move up. */
  [[_labels objectAtIndex: row] setHidden: !_stationShown];
  [_station setHidden: !_stationShown];
  LABEL();
  if (_stationShown)
    {
      [_station setFrame: [_channel frame].size.width > 0
        ? NSMakeRect(x, y, NSWidth([_channel frame]), FL_FIELD_HEIGHT) : NSMakeRect(x, y, fieldWidth, FL_FIELD_HEIGHT)];
      y += FL_ROW_PITCH;
    }

  LABEL();
  FIELD(_volume);
  [_volumeValue setFrame: NSMakeRect(first, y + 3, column, FL_LABEL_HEIGHT)];
  y += FL_ROW_PITCH;

  [[_labels objectAtIndex: row] setHidden: !_powerButtonShown];
  [_powerValue setHidden: !_powerButtonShown];
  [_turnOff setHidden: !_powerButtonShown];
  [_turnOn setHidden: !_powerButtonShown];
  LABEL();
  if (_powerButtonShown)
    {
      [_powerValue setFrame: NSMakeRect(x, y + 3, fieldWidth, FL_LABEL_HEIGHT)];
      FIRST(_turnOff);
      SECOND(_turnOn);
      y += FL_ROW_PITCH;
    }

  LABEL();
  [_screenValue setFrame: NSMakeRect(x, y + 3, fieldWidth, FL_LABEL_HEIGHT)];
  FIRST(_screenOff);
  SECOND(_screenOn);
  y += FL_ROW_PITCH;

  LABEL();
  FIELD(_message);
  FIRST(_messageSend);
  SECOND(_messageClear);
  y += FL_ROW_PITCH;

  /* How the message is presented; the messages kept for sending again stand at the end of the first row. */
  SECOND(_saved);
  y = [_presentation layoutAtY: y labelX: left labelWidth: labelWidth modeRight: x + fieldWidth right: right];
  row += [[_presentation labels] count];

  LABEL();
  FIELD(_address);
  FIRST(_play);
  y += FL_ROW_PITCH;

  LABEL();
  FIELD(_contact);
  FIRST(_call);
  SECOND(_hangUp);
  y += FL_ROW_PITCH;

  LABEL();
  FIELD(_room);
  FIRST(_join);
  SECOND(_leave);
  y += FL_ROW_PITCH;

  LABEL();
  FIRST(_babyphone);
  SECOND(_callHere);
  y += FL_ROW_PITCH + FL_SPACE_8;

  [_powerLine setFrame: NSMakeRect(left, y, right - left, 1)];
  y += 1 + FL_SPACE_16;
  LABEL();
  px = x;
  for (i = 0; i < [_powerButtons count]; i++)
    {
      NSButton *button = [_powerButtons objectAtIndex: i];
      CGFloat width = [FLPane widthOfButton: button];

      /* A long translation wraps to a second line rather than leaving the window. */
      if (px + width > right && px > x)
        {
          px = x;
          y += FL_BUTTON_HEIGHT + FL_BUTTON_INTERSPACE;
        }
      [button setFrame: NSMakeRect(px, y + 1, width, FL_BUTTON_HEIGHT)];
      px += width + FL_BUTTON_INTERSPACE;
    }
  y += FL_ROW_PITCH;

  /* Power stands at the bottom, apart from what is used every day; in a short window it follows the rows. */
  lowest = y;
  shift = floor(NSHeight(bounds) - FL_CONTENT_BOTTOM_MARGIN - lowest);
  if (shift > 0)
    {
      [powerViews addObjectsFromArray: _powerButtons];
      for (i = 0; i < [powerViews count]; i++)
        {
          NSView *view = [powerViews objectAtIndex: i];

          [view setFrameOrigin: NSMakePoint(NSMinX([view frame]), NSMinY([view frame]) + shift)];
        }
    }

#undef LABEL
#undef FIRST
#undef SECOND
#undef FIELD
}

- (void)reload
{
  BOOL live = [self deviceIsReachable];
  NSArray *names = [_device channelNames];
  NSInteger volume = [_device volume];
  BOOL relayout = NO;
  NSUInteger i;

  if (![names isEqual: _channelNames])
    {
      ASSIGN(_channelNames, names);
      [_channel removeAllItems];
      [_channel addItemsWithTitles: names];
    }
  if ([names containsObject: [_device currentChannel]])
    {
      [_channel selectItemWithTitle: [_device currentChannel]];
    }
  else
    {
      /* Something else plays (an address, another app) or nothing: no channel is the truth then. */
      [_channel selectItem: nil];
    }
  [_channel setEnabled: live && [names count] > 0];
  [self refreshStationsLive: live];
  [_powerValue setStringValue: [_device isTurnedOn] ? _(@"On") : _(@"Off")];
  [_turnOff setEnabled: live];
  [_turnOn setEnabled: live];
  if (_powerButtonShown != [_device supportsPowerButton])
    {
      _powerButtonShown = [_device supportsPowerButton];
      relayout = YES;
    }
  if (_stationShown != ([_device isOnRadio] && [_device radioStations] != nil))
    {
      _stationShown = !_stationShown;
      relayout = YES;
    }
  if (relayout)
    {
      [self layoutInBounds: [_view bounds]];
      [_view setNeedsDisplay: YES];
    }
  [_volume setEnabled: live && volume >= 0];
  /* The state that reports the new volume takes a moment; until then the knob stays where it was put. */
  if (_pendingVolume >= 0 && volume != _pendingVolume && [_pendingUntil timeIntervalSinceNow] > 0)
    {
      volume = _pendingVolume;
    }
  else
    {
      _pendingVolume = -1;
    }
  if (volume >= 0)
    {
      [_volume setIntegerValue: volume];
      [_volumeValue setStringValue: [NSString stringWithFormat: @"%d %%", (int)volume]];
    }
  else
    {
      [_volumeValue setStringValue: @""];
    }
  [_screenValue setStringValue: [_device screenDescription]];
  [_screenOff setEnabled: live];
  [_screenOn setEnabled: live];
  [_message setEnabled: live];
  [_messageSend setEnabled: live];
  [_messageClear setEnabled: live];
  [self showDefaultsIfUntouched];
  [_presentation setEnabled: live];
  [_address setEnabled: live && [_device supportsPlay]];
  [_play setEnabled: live && [_device supportsPlay]];
  [_contact setEnabled: live];
  [_call setEnabled: live];
  [_hangUp setEnabled: live];
  [_room setEnabled: live && [_device supportsVideoCall]];
  [_join setEnabled: live && [_device supportsVideoCall]];
  [_leave setEnabled: live && [_device supportsVideoCall]];
  [_babyphone setEnabled: [_host isConnected] && [_device reachableCallTopic] != nil];
  [_callHere setEnabled: [_host isConnected] && [_device reachableCallTopic] != nil];
  [_home setEnabled: live];
  [_reloadPlaylist setEnabled: live];
  /* Power is the agent's business, not the TV app's: Wake must work exactly when the TV says nothing. */
  for (i = 0; i < [_powerButtons count]; i++)
    {
      [[_powerButtons objectAtIndex: i] setEnabled: [_host isConnected] && _device != nil];
    }
}

- (void)refreshStationsLive: (BOOL)live
{
  NSArray *stations = [_device radioStations];
  NSString *current = [_device currentStationID];
  NSInteger selected = -1;
  NSUInteger i;

  if (![stations isEqual: _stations])
    {
      ASSIGN(_stations, stations);
      [_station removeAllItems];
      for (i = 0; i < [stations count]; i++)
        {
          /* Through the menu and by position: two stations can have one name, which the pop-up's own
             -addItemWithTitle: does not allow. Like there, the item gets no check mark: the button would
             draw it in front of the title. */
          NSMenuItem *item = (NSMenuItem *)[[_station menu] addItemWithTitle: [[stations objectAtIndex: i] objectForKey: @"name"]
                                                                      action: NULL
                                                               keyEquivalent: @""];

          [item setOnStateImage: nil];
          [item setMixedStateImage: nil];
        }
    }
  for (i = 0; i < [stations count]; i++)
    {
      if ([[[stations objectAtIndex: i] objectForKey: @"id"] isEqual: current])
        {
          selected = (NSInteger)i;
        }
    }
  /* None chosen yet, or one that is not in the list (chosen on the device from another page): no selection is
     the truth then. */
  [_station selectItemAtIndex: selected];
  [_station setEnabled: live && [stations count] > 0];
}

- (void)stationChosen: (id)sender
{
  NSInteger index = [_station indexOfSelectedItem];

  if (index >= 0 && index < (NSInteger)[_stations count])
    {
      NSDictionary *station = [_stations objectAtIndex: (NSUInteger)index];

      [self send: [FLCommand radioStationWithID: [station objectForKey: @"id"]
                                           name: [station objectForKey: @"name"]
                                         device: _device]
         problem: nil];
    }
}

- (void)turnOff: (id)sender
{
  [self send: [FLCommand turnOn: NO device: _device] problem: nil];
}

- (void)turnOn: (id)sender
{
  [self send: [FLCommand turnOn: YES device: _device] problem: nil];
}

- (void)channelChosen: (id)sender
{
  NSString *problem = nil;

  [self send: [FLCommand setChannel: [_channel titleOfSelectedItem] device: _device problem: &problem] problem: problem];
}

- (void)volumeChanged: (id)sender
{
  NSString *problem = nil;
  NSInteger volume = (NSInteger)([_volume doubleValue] + 0.5);

  [_volumeValue setStringValue: [NSString stringWithFormat: @"%d %%", (int)volume]];
  if ([self send: [FLCommand setVolume: volume device: _device problem: &problem] problem: problem])
    {
      _pendingVolume = volume;
      ASSIGN(_pendingUntil, [NSDate dateWithTimeIntervalSinceNow: 5.0]);
    }
}

- (void)screenOff: (id)sender
{
  [self send: [FLCommand setScreenOn: NO device: _device] problem: nil];
}

- (void)screenOn: (id)sender
{
  [self send: [FLCommand setScreenOn: YES device: _device] problem: nil];
}

- (void)sendMessage: (id)sender
{
  NSString *problem = nil;
  FLMessageOptions *options = [_presentation optionsWithProblem: &problem];

  /* Without options that can be, nothing is sent: the problem is shown instead. */
  [self send: options != nil ? [FLCommand showMessage: [_message stringValue] options: options device: _device problem: &problem]
                : (FLCommand *)nil
     problem: problem];
}

- (void)play: (id)sender
{
  NSString *problem = nil;

  [self send: [FLCommand play: [_address stringValue] device: _device problem: &problem] problem: problem];
}

- (void)call: (id)sender
{
  NSString *problem = nil;

  [self send: [FLCommand call: [_contact stringValue] device: _device problem: &problem] problem: problem];
}

- (void)hangUp: (id)sender
{
  [self send: [FLCommand hangUpOnDevice: _device] problem: nil];
}

- (void)joinVideoCall: (id)sender
{
  NSString *problem = nil;

  [self send: [FLCommand videoCall: [_room stringValue] device: _device problem: &problem] problem: problem];
}

- (void)leaveVideoCall: (id)sender
{
  [self send: [FLCommand endVideoCallOnDevice: _device] problem: nil];
}

- (void)startBabyphone: (id)sender
{
  [_host startCallToDevice: _device babyphone: YES];
}

- (void)startCallFromHere: (id)sender
{
  [_host startCallToDevice: _device babyphone: NO];
}

- (void)goHome: (id)sender
{
  [self send: [FLCommand goHomeOnDevice: _device] problem: nil];
}

- (void)reloadPlaylist: (id)sender
{
  [self send: [FLCommand reloadPlaylistOnDevice: _device] problem: nil];
}

- (void)power: (id)sender
{
  [self requestPowerAction: [[FLCommand powerActions] objectAtIndex: (NSUInteger)[sender tag]]];
}

- (void)sendPowerAction: (NSString *)action
{
  NSString *problem = nil;

  [self send: [FLCommand power: action device: _device problem: &problem] problem: problem];
}

- (void)requestPowerAction: (NSString *)action
{
  NSAlert *alert;
  NSString *name = [_device displayName];

  if ([action isEqualToString: @"standby"] || [action isEqualToString: @"wake"])
    {
      /* Both can be undone from here, so they need no question. */
      [self sendPowerAction: action];
      return;
    }
  alert = AUTORELEASE([[NSAlert alloc] init]);
  if ([action isEqualToString: @"deep-standby"])
    {
      [alert setMessageText: [NSString stringWithFormat: _(@"Put \"%@\" into deep standby?"), name]];
      [alert setInformativeText:
        _(@"The device leaves the network. Only its remote control or HDMI-CEC can wake it again, not this app.")];
      [alert addButtonWithTitle: _(@"Deep Standby")];
    }
  else if ([action isEqualToString: @"power-off"])
    {
      [alert setMessageText: [NSString stringWithFormat: _(@"Power off \"%@\"?"), name]];
      [alert setInformativeText:
        _(@"The device can then only be switched on at the device itself or over HDMI-CEC, not from this app.")];
      [alert addButtonWithTitle: _(@"Power Off")];
    }
  else
    {
      [alert setMessageText: [NSString stringWithFormat: _(@"Restart \"%@\"?"), name]];
      [alert setInformativeText: _(@"Whatever plays on the device stops. It comes back by itself after the restart.")];
      [alert addButtonWithTitle: _(@"Restart")];
    }
  [alert addButtonWithTitle: _(@"Cancel")];
  /* Return must not be what switches a device off in someone's room. */
  [[[alert buttons] objectAtIndex: 0] setKeyEquivalent: @""];
  [[[alert buttons] objectAtIndex: 1] setKeyEquivalent: @"\r"];
  /* The question names this device; the answer must not reach another one. */
  ASSIGN(_askedDevice, _device);
  [alert beginSheetModalForWindow: [_host window]
                    modalDelegate: self
                   didEndSelector: @selector(powerAlertDidEnd:returnCode:contextInfo:)
                      contextInfo: RETAIN(action)];
}

- (void)powerAlertDidEnd: (NSAlert *)alert returnCode: (NSInteger)code contextInfo: (void *)context
{
  NSString *action = AUTORELEASE((NSString *)context);

  if (code == NSAlertFirstButtonReturn && _askedDevice == _device)
    {
      [self sendPowerAction: action];
    }
  DESTROY(_askedDevice);
}

@end
