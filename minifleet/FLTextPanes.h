/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLPane.h"

/** The TV's playlist (M3U) as text; "Send to Device" replaces it there. */
@interface FLPlaylistPane : FLPane
{
  NSTextView *_text;
  NSScrollView *_scroll;
  NSButton *_revert;
  NSButton *_send;
  NSTextField *_note;
  NSString *_shownText;
  FLMessage *_shownMessage;
  BOOL _awaitingAnswer;
}
@end

/** Runs a shell command on the device (where it allows that) and shows what came back. */
@interface FLShellPane : FLPane
{
  NSTextView *_output;
  NSScrollView *_scroll;
  NSTextField *_command;
  NSButton *_run;
  NSTextField *_note;
  NSUInteger _shown;
}
@end
