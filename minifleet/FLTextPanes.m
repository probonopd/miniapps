/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLTextPanes.h"
#import <GNUstepBase/GNUstep.h>

@implementation FLPlaylistPane

+ (BOOL)appliesToDevice: (FLDevice *)device
{
  return [device hasPlaylist];
}

+ (NSString *)title
{
  return _(@"Playlist");
}

- (void)dealloc
{
  RELEASE(_shownText);
  RELEASE(_shownMessage);
  [super dealloc];
}

- (void)buildView
{
  _text = [self addTextViewEditable: YES scrollView: &_scroll];
  _revert = [self addButton: _(@"Revert") action: @selector(revert:)];
  _send = [self addButton: _(@"Send to Device") action: @selector(sendPlaylist:)];
  _note = [self addNote: @""];
}

- (void)layoutInBounds: (NSRect)bounds
{
  CGFloat width = NSWidth(bounds) - 2 * FL_CONTENT_SIDE_MARGIN;
  CGFloat buttonY = NSHeight(bounds) - FL_CONTENT_BOTTOM_MARGIN - FL_BUTTON_HEIGHT;
  CGFloat buttonsX = [FLPane placeButtons: [NSArray arrayWithObjects: _revert, _send, nil]
                                 endingAt: FL_CONTENT_SIDE_MARGIN + width
                                        y: buttonY];

  [_scroll setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, FL_CONTENT_TOP_MARGIN, width,
                                buttonY - FL_SPACE_12 - FL_CONTENT_TOP_MARGIN)];
  [_note setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, buttonY + 3, buttonsX - FL_SPACE_12 - FL_CONTENT_SIDE_MARGIN,
                              FL_SMALL_LABEL_HEIGHT)];
}

- (BOOL)isEdited
{
  return _shownText != nil && ![[_text string] isEqualToString: _shownText];
}

- (void)showDeviceText
{
  NSString *text = [[_device messageForSuffix: @"playlist"] text];

  ASSIGN(_shownMessage, [_device messageForSuffix: @"playlist"]);
  _awaitingAnswer = NO;
  ASSIGNCOPY(_shownText, text != nil ? text : (NSString *)@"");
  [_text setString: _shownText];
}

- (void)setDevice: (FLDevice *)device
{
  /* Another device: its playlist, whatever was typed for the one before. */
  if (![[device topic] isEqual: [_device topic]])
    {
      DESTROY(_shownText);
      _awaitingAnswer = NO;
    }
  [super setDevice: device];
}

- (void)reload
{
  BOOL can = [self deviceIsReachable] && [_device supportsPlay];

  /* What the user typed is not thrown away because the device reported in. */
  /* Except after "Send to Device": the playlist the device then publishes is its answer, and it may differ
     from what was sent (the device cleans it up or refuses it). */
  if (![self isEdited] || (_awaitingAnswer && [_device messageForSuffix: @"playlist"] != _shownMessage))
    {
      [self showDeviceText];
    }
  [_text setEditable: can];
  [_send setEnabled: can];
  [_revert setEnabled: can];
  if (can)
    {
      [_note setStringValue: @""];
    }
  else if ([self deviceIsReachable])
    {
      [_note setStringValue: _(@"This device does not accept a playlist over MQTT (url=on in its mqtt.conf).")];
    }
  else
    {
      [_note setStringValue: _(@"The device is offline.")];
    }
}

- (void)revert: (id)sender
{
  [self showDeviceText];
}

- (void)sendPlaylist: (id)sender
{
  NSString *problem = nil;
  FLCommand *command = [FLCommand setPlaylist: [_text string] device: _device problem: &problem];

  if ([self send: command problem: problem])
    {
      _awaitingAnswer = YES;
    }
}

@end

@implementation FLShellPane

+ (BOOL)appliesToDevice: (FLDevice *)device
{
  return [device kind] == FLDeviceKindTelevision;
}

+ (NSString *)title
{
  return _(@"Shell");
}

- (void)buildView
{
  _output = [self addTextViewEditable: NO scrollView: &_scroll];
  _command = [self addFieldWithAction: @selector(run:)];
  _run = [self addButton: _(@"Run") action: @selector(run:)];
  _note = [self addNote: @""];
}

- (void)layoutInBounds: (NSRect)bounds
{
  CGFloat width = NSWidth(bounds) - 2 * FL_CONTENT_SIDE_MARGIN;
  CGFloat noteY = NSHeight(bounds) - FL_CONTENT_BOTTOM_MARGIN - FL_SMALL_LABEL_HEIGHT;
  CGFloat fieldY = noteY - FL_SPACE_8 - FL_FIELD_HEIGHT;
  CGFloat buttonX = [FLPane placeButtons: [NSArray arrayWithObject: _run]
                                endingAt: FL_CONTENT_SIDE_MARGIN + width
                                       y: fieldY + 1];

  [_scroll setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, FL_CONTENT_TOP_MARGIN, width,
                                fieldY - FL_SPACE_12 - FL_CONTENT_TOP_MARGIN)];
  [_command setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, fieldY, buttonX - FL_SPACE_8 - FL_CONTENT_SIDE_MARGIN,
                                 FL_FIELD_HEIGHT)];
  [_note setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, noteY, width, FL_SMALL_LABEL_HEIGHT)];
}

- (void)setDevice: (FLDevice *)device
{
  if (![[device topic] isEqual: [_device topic]])
    {
      /* Forces the transcript to be written again for the other device. */
      _shown = NSNotFound;
    }
  [super setDevice: device];
}

- (void)reload
{
  BOOL can = [self deviceIsReachable] && [_device supportsShell];
  NSArray *activity = [_device activity];
  NSMutableString *transcript;
  NSUInteger i;

  [_command setEnabled: can];
  [_run setEnabled: can];
  if (can)
    {
      [_note setStringValue: _(@"Runs as the TV app's user. Output is cut at 16 KB, a command at 30 seconds.")];
    }
  else if ([self deviceIsReachable])
    {
      [_note setStringValue: _(@"Shell commands are switched off on this device (shell=on in its mqtt.conf).")];
    }
  else
    {
      [_note setStringValue: _(@"The device is offline.")];
    }
  if ([_device activitySerial] == _shown)
    {
      return;
    }
  _shown = [_device activitySerial];
  transcript = [NSMutableString string];
  for (i = 0; i < [activity count]; i++)
    {
      NSString *text = [[activity objectAtIndex: i] text];

      /* Command output as the fleet model words it, and refusals of the shell command. */
      if ([text hasPrefix: @"$ "] || [text hasPrefix: @"cmd/shell"])
        {
          [transcript appendString: text];
          if (![text hasSuffix: @"\n"])
            {
              [transcript appendString: @"\n"];
            }
        }
    }
  [_output setString: transcript];
  [_output scrollRangeToVisible: NSMakeRange([transcript length], 0)];
}

- (void)run: (id)sender
{
  NSString *problem = nil;
  FLCommand *command = [FLCommand shell: [_command stringValue] device: _device problem: &problem];

  if ([self send: command problem: problem])
    {
      [_command setStringValue: @""];
    }
}

@end
