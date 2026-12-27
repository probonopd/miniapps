/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLSheet.h"
#import "FLDevice.h"
#import "FLSchedule.h"
#import "FLMessageOptions.h"

/**
 * The sheet in which one scheduled message is written: its text, how it is presented, and when it runs.
 * The end is asked as the last time it may still run. The sheet stays open after Save until its owner
 * closes it, so that what the device answers can be shown where the mistake can be corrected.
 */
@interface FLScheduleEntryPanel : FLSheet
{
  NSTextField *_message;
  NSPopUpButton *_saved;
  NSPopUpButton *_mode;
  NSTextField *_optionsSummary;
  NSButton *_optionsChange;
  NSTextField *_from;
  NSTextField *_last;
  NSTextField *_every;
  NSButton *_enabled;
  NSTextField *_summary;
  NSTextField *_problem;
  NSButton *_sendNow;
  NSButton *_cancel;
  NSButton *_save;
  FLScheduleEntry *_shown;
  FLMessageOptions *_options;
  FLDevice *_device;
  id _target;
  SEL _saveAction;
  SEL _sendAction;
}

+ (FLScheduleEntryPanel *)sharedPanel;

/**
 * Shows the entry on the window. Save sends `saveAction` to `target`, Send Now `sendAction`, both with
 * this panel; -entry is then what the user wrote. Cancel closes the sheet and sends nothing.
 */
- (void)beginSheetForWindow: (NSWindow *)window
                      entry: (FLScheduleEntry *)entry
                      isNew: (BOOL)isNew
                     device: (FLDevice *)device
                     target: (id)target
                 saveAction: (SEL)saveAction
                 sendAction: (SEL)sendAction;

/** The entry as it is in the sheet; nil, with the reason shown in the sheet, when it cannot be one. */
- (FLScheduleEntry *)entry;
- (FLDevice *)device;
/** In red in the sheet; nil or empty clears it. */
- (void)showProblem: (NSString *)problem;
/** While the device's answer is awaited nothing can be changed or sent again. */
- (void)setBusy: (BOOL)busy;
- (BOOL)isOpen;
- (void)close;

@end
