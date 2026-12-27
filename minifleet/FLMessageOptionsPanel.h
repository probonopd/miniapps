/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLSheet.h"
#import "FLDevice.h"
#import "FLMessageOptions.h"

/**
 * The sheet in which the presentation of a message is chosen. Every control can be left as it is, which
 * leaves that choice to the device; the device's own settings are shown as what an empty field stands for.
 */
@interface FLMessageOptionsPanel : FLSheet
{
  NSPopUpButton *_mode;
  NSTextField *_showSeconds;
  NSTextField *_repeatCount;
  NSTextField *_pause;
  NSTextField *_problem;
  id _target;
  SEL _action;
}

+ (FLMessageOptionsPanel *)sharedPanel;
/** Fills a pop-up with the ways a message can be presented; the first leaves it to the device and names
    what the device (may be nil) is set to. Used by the sheet and wherever the mode is chosen directly. */
+ (void)fillModePopUp: (NSPopUpButton *)popUp device: (FLDevice *)device;
+ (void)selectMode: (NSString *)mode inPopUp: (NSPopUpButton *)popUp;
/** nil for the first item. */
+ (NSString *)modeOfPopUp: (NSPopUpButton *)popUp;
/**
 * Shows the options on the window. When the user confirms, `action` is sent to `target` with the new
 * FLMessageOptions; when they cancel, nothing is sent. `device` (may be nil) lends its settings as hints.
 */
- (void)beginSheetForWindow: (NSWindow *)window
                    options: (FLMessageOptions *)options
                     device: (FLDevice *)device
                     target: (id)target
                     action: (SEL)action;

@end
