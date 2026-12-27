/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLPane.h"

/** The settings a TV publishes (its config topic); a changed value is sent to set/<name>. */
@interface FLSettingsPane : FLPane
{
  NSTableView *_table;
  NSScrollView *_scroll;
  NSTextField *_note;
  NSArray *_keys;
  NSButtonCell *_switchCell;
}
@end

/** Everything the device published, value by value, and a way to publish to any topic below it. */
@interface FLDataPane : FLPane
{
  NSTableView *_table;
  NSScrollView *_scroll;
  NSArray *_rows;
  FLCommand *_pending;
  FLDevice *_pendingDevice;
  NSTextField *_topicLabel;
  NSTextField *_topic;
  NSTextField *_payloadLabel;
  NSTextField *_payload;
  NSButton *_retain;
  NSButton *_publish;
}
@end

/** What happened while the window was open: replies, errors, status changes, commands sent. */
@interface FLActivityPane : FLPane
{
  NSTableView *_table;
  NSScrollView *_scroll;
  NSUInteger _shown;
  NSDateFormatter *_time;
}
@end
