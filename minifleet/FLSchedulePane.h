/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLPane.h"

@class FLScheduleEntryPanel;

/**
 * What a TV does by itself every day (the "schedule" of its settings; messages it brings up, and for a
 * device that can, the radio for some minutes or turning off): which entries there are, when
 * each runs next, and the ways to add, change, switch off and remove one. The device keeps the list and
 * runs it; every change here is sent as the whole list, made from the list the device has at that moment.
 */
@interface FLSchedulePane : FLPane
{
  NSTableView *_table;
  NSScrollView *_scroll;
  NSTextField *_note;
  NSButton *_add;
  NSButton *_edit;
  NSButton *_duplicate;
  NSButton *_remove;
  NSButton *_sendNow;
  NSArray *_entries;          /* FLScheduleEntry, one per row */
  NSDictionary *_edited;      /* the entry in the sheet as the device had it; nil for a new one */
  NSArray *_seen;             /* the device's list when the sheet was opened */
  NSDate *_sentAt;            /* when the list was sent; the device's answer is awaited */
  NSTimer *_answerTimer;
  FLDevice *_askedDevice;
}
@end
