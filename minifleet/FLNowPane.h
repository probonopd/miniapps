/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLPane.h"
#import "FLMessageOptionsFields.h"

/** What a TV is doing, and the controls to change it. */
@interface FLNowPane : FLPane
{
  NSArray *_labels;
  NSPopUpButton *_channel;
  NSArray *_channelNames;
  NSPopUpButton *_station;
  NSArray *_stations;
  BOOL _stationShown;
  NSTextField *_powerValue;
  NSButton *_turnOff;
  NSButton *_turnOn;
  BOOL _powerButtonShown;
  NSSlider *_volume;
  NSTextField *_volumeValue;
  NSTextField *_screenValue;
  NSButton *_screenOff;
  NSButton *_screenOn;
  NSTextField *_message;
  NSButton *_messageSend;
  NSButton *_messageClear;
  NSPopUpButton *_saved;
  FLMessageOptionsFields *_presentation;
  FLMessageOptions *_shownOptions;
  FLDevice *_optionsDevice;
  NSTextField *_address;
  NSButton *_play;
  NSTextField *_contact;
  NSButton *_call;
  NSButton *_hangUp;
  NSTextField *_room;
  NSButton *_join;
  NSButton *_leave;
  NSButton *_babyphone;
  NSButton *_callHere;
  NSButton *_home;
  NSButton *_reloadPlaylist;
  NSTextField *_powerTitle;
  NSArray *_powerButtons;
  NSBox *_powerLine;
  FLDevice *_askedDevice;
  NSInteger _pendingVolume;
  NSDate *_pendingUntil;
}

/** Asks first where the device may not come back by itself, then sends the power action. */
- (void)requestPowerAction: (NSString *)action;

@end
