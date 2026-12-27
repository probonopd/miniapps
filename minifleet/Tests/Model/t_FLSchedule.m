/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>
#import "Testing.h"
#import "t_FLHelpers.h"
#import "FLSchedule.h"
#import "FLMessageOptions.h"
#import "FLFleet.h"
#import "FLDevice.h"

static id
JSON(NSString *text)
{
  return [NSJSONSerialization JSONObjectWithData: [text dataUsingEncoding: NSUTF8StringEncoding] options: 0 error: NULL];
}

static FLScheduleEntry *
Entry(NSString *text)
{
  return [FLScheduleEntry entryWithDictionary: JSON(text)];
}

/* A moment of today in the local time zone, as the device's clock would show it. */
static NSDate *
Today(int hour, int minute, int second)
{
  NSCalendar *calendar = [NSCalendar currentCalendar];
  NSDateComponents *c = [calendar components: NSYearCalendarUnit | NSMonthCalendarUnit | NSDayCalendarUnit
                                    fromDate: [NSDate date]];

  [c setHour: hour];
  [c setMinute: minute];
  [c setSecond: second];
  return [calendar dateFromComponents: c];
}

static NSString *
Clock(NSDate *date)
{
  NSDateComponents *c = [[NSCalendar currentCalendar] components: NSHourCalendarUnit | NSMinuteCalendarUnit | NSSecondCalendarUnit
                                                        fromDate: date];

  return [NSString stringWithFormat: @"%02d:%02d:%02d", (int)[c hour], (int)[c minute], (int)[c second]];
}

int main(void)
{
  NSAutoreleasePool *pool = [NSAutoreleasePool new];
  FLScheduleEntry *e;
  NSDictionary *d;
  NSArray *runs, *list, *changed;
  NSString *problem = nil;
  FLMessageOptions *o;

  UseEnglish();

  /* --- times as text --- */
  PASS([FLScheduleEntry minuteOfTimeText: @"11:00"] == 660, "HH:mm is a minute of the day");
  PASS([FLScheduleEntry minuteOfTimeText: @" 7:05 "] == 425, "one digit for the hour and blanks around are fine");
  PASS([FLScheduleEntry minuteOfTimeText: @"19"] == 1140, "an hour alone is that full hour");
  PASS([FLScheduleEntry minuteOfTimeText: @"19.30"] == 1170, "a dot between is taken like a colon");
  PASS([FLScheduleEntry minuteOfTimeText: @"24:00"] == -1 && [FLScheduleEntry minuteOfTimeText: @"12:60"] == -1
       && [FLScheduleEntry minuteOfTimeText: @""] == -1 && [FLScheduleEntry minuteOfTimeText: @"noon"] == -1
       && [FLScheduleEntry minuteOfTimeText: @"12:5"] == -1,
       "anything else is no time");
  PASS_EQUAL([FLScheduleEntry timeTextOfMinute: 425], @"07:05", "a minute of the day is written HH:mm");

  /* --- the device's end is exclusive, the user's is inclusive --- */
  e = Entry(@"{\"id\":\"trinken\",\"text\":\"Bitte trinken\",\"from\":\"11:00\",\"to\":\"19:01\",\"every\":60,\"mode\":\"speech\"}");
  PASS([e fromMinute] == 660 && [e lastMinute] == 1140, "to 19:01 on the device is until 19:00 for the user");
  runs = [e runMinutes];
  PASS([runs count] == 9 && [[runs objectAtIndex: 0] intValue] == 660 && [[runs lastObject] intValue] == 1140,
       "hourly from 11:00 until 19:00 runs nine times, the last at 19:00");
  PASS_EQUAL([e whenSummary], @"Every hour from 11:00 to 19:00 (9 times a day)", "said in a sentence");
  PASS_EQUAL([e shortWhen], @"11:00 - 19:00, hourly", "and in short for the list");
  PASS([e isEnabled], "an entry that does not say is enabled");
  PASS_EQUAL([[e options] mode], @"speech", "the presentation is that of a message");

  e = Entry(@"{\"text\":\"x\",\"from\":\"11:00\",\"to\":\"19:00\",\"every\":60}");
  PASS([e lastMinute] == 1139, "to 19:00 on the device ends at 18:59");
  PASS([[[e runMinutes] lastObject] intValue] == 1080 && [[e runMinutes] count] == 8, "so 19:00 itself does not run");
  PASS_EQUAL([e whenSummary], @"Every hour from 11:00 to 18:00 (8 times a day)", "the sentence names the last run, not the limit");

  [e setLastMinute: 1140];
  PASS_EQUAL([[e dictionary] objectForKey: @"to"], @"19:01", "until 19:00 is stored as to 19:01");
  [e setLastMinute: 1439];
  PASS_EQUAL([[e dictionary] objectForKey: @"to"], @"00:00", "until 23:59 is stored as to 00:00");
  [e setFromMinute: 5];
  PASS_EQUAL([[e dictionary] objectForKey: @"from"], @"00:05", "the start is stored HH:mm");

  /* --- once a day --- */
  e = Entry(@"{\"text\":\"Good morning\",\"from\":\"08:00\",\"to\":\"08:01\",\"every\":60}");
  PASS([[e runMinutes] count] == 1, "a window of one minute runs once");
  PASS_EQUAL([e whenSummary], @"Every day at 08:00", "once a day is said so");
  PASS_EQUAL([e shortWhen], @"08:00", "and is just its time in the list");
  e = Entry(@"{\"text\":\"x\",\"from\":\"08:00\",\"to\":\"12:00\",\"every\":600}");
  PASS_EQUAL([e whenSummary], @"Every day at 08:00", "an interval longer than the window also runs once");

  /* --- around the clock, and over midnight --- */
  e = Entry(@"{\"text\":\"x\",\"from\":\"06:00\",\"to\":\"06:00\",\"every\":120}");
  PASS([e isAroundTheClock] && [[e runMinutes] count] == 12, "from and to the same is the whole day");
  PASS([e lastMinute] == 359, "which for the user ends the minute before it starts");
  PASS_EQUAL([e whenSummary], @"Every 2 hours around the clock, counted from 06:00 (12 times a day)", "said so");
  PASS([[[e runMinutes] objectAtIndex: 9] intValue] == 0, "the runs go on past midnight");
  e = Entry(@"{\"id\":\"bettzeit\",\"text\":\"Bettzeit\",\"from\":\"21:00\",\"to\":\"05:00\",\"every\":30,\"enabled\":false}");
  runs = [e runMinutes];
  PASS([runs count] == 16 && [[runs objectAtIndex: 6] intValue] == 0 && [[runs lastObject] intValue] == 270,
       "21:00 to 05:00 runs over midnight, the last time at 04:30");
  PASS_EQUAL([e whenSummary], @"Every 30 minutes from 21:00 to 04:30 the next day (16 times a day)", "said so");
  PASS(![e isEnabled], "enabled false is off");
  e = Entry(@"{\"text\":\"x\",\"from\":\"10:00\",\"to\":\"10:10\",\"every\":1}");
  PASS_EQUAL([e whenSummary], @"Every minute from 10:00 to 10:09 (10 times a day)", "one minute is singular");
  e = Entry(@"{\"text\":\"x\",\"from\":\"10:00\",\"to\":\"12:10\",\"every\":90}");
  PASS_EQUAL([e shortWhen], @"10:00 - 11:30, every 90 min", "other intervals are given in minutes");

  /* --- the next run --- */
  e = Entry(@"{\"text\":\"x\",\"from\":\"11:00\",\"to\":\"19:01\",\"every\":60}");
  PASS_EQUAL(Clock([e nextRunAfterDate: Today(10, 0, 0)]), @"11:00:00", "before the window the next run is its start");
  PASS_EQUAL(Clock([e nextRunAfterDate: Today(11, 0, 30)]), @"12:00:00", "the minute that runs now is over");
  PASS_EQUAL(Clock([e nextRunAfterDate: Today(18, 59, 59)]), @"19:00:00", "the last run of the day is one");
  PASS([[e nextRunAfterDate: Today(19, 0, 0)] timeIntervalSinceDate: Today(11, 0, 0)] > 80000,
       "after the last run it is the first of tomorrow");
  [e setEnabled: NO];
  PASS([e nextRunAfterDate: Today(10, 0, 0)] == nil, "an entry that is off never runs");
  PASS_EQUAL([[e dictionary] objectForKey: @"enabled"], [NSNumber numberWithBool: NO], "off is stored as enabled false");

  /* --- what is not understood stays --- */
  e = Entry(@"{\"id\":\"a\",\"text\":\"x\",\"from\":\"1:00\",\"to\":\"2:00\",\"every\":30,\"speak\":true,\"color\":\"red\",\"repeat\":2}");
  [e setText: @"y"];
  d = [e dictionary];
  PASS([[d objectForKey: @"color"] isEqual: @"red"] && [[d objectForKey: @"speak"] isEqual: [NSNumber numberWithBool: YES]],
       "keys Fleet does not know stay in the entry");
  PASS([[d objectForKey: @"from"] isEqual: @"1:00"] && [[d objectForKey: @"to"] isEqual: @"2:00"],
       "times that were not changed stay as they were written");
  o = [FLMessageOptions options];
  [o setMode: @"both"];
  [o setPause: [NSNumber numberWithInt: 3]];
  [e setOptions: o];
  d = [e dictionary];
  PASS([[d objectForKey: @"mode"] isEqual: @"both"] && [[d objectForKey: @"pause"] intValue] == 3
       && [d objectForKey: @"repeat"] == nil && [d objectForKey: @"show_seconds"] == nil,
       "new options replace the old ones, what is not set is left to the device");
  PASS([d objectForKey: @"speak"] == nil, "the older speak would contradict a mode and goes with it");

  /* --- what the device would refuse --- */
  e = [FLScheduleEntry entry];
  PASS([e validationProblem] != nil, "a new entry has no text yet");
  [e setText: @"Bitte trinken"];
  PASS([e validationProblem] == nil && [[e runMinutes] count] == 1, "with a text it is a message once a day");
  [e setEvery: 0];
  PASS([e validationProblem] != nil, "every 0 minutes is refused");
  [e setEvery: 1441];
  PASS([e validationProblem] != nil, "more than a day between is refused");
  [e setEvery: 60];
  [e setText: [@"" stringByPaddingToLength: 501 withString: @"a" startingAtIndex: 0]];
  PASS([e validationProblem] != nil, "more than 500 characters are refused");
  e = Entry(@"{\"text\":\"x\",\"from\":\"25:00\",\"to\":\"2:00\",\"every\":30}");
  PASS([e fromMinute] == -1 && [e validationProblem] != nil && [[e runMinutes] count] == 0 && [e nextRunAfterDate: [NSDate date]] == nil,
       "an entry with a broken time never runs and says so");

  /* --- the list on the device --- */
  list = JSON(@"[{\"id\":\"trinken\",\"text\":\"Bitte trinken\",\"from\":\"11:00\",\"to\":\"19:01\",\"every\":60},"
              @"{\"text\":\"No id\",\"from\":\"08:00\",\"to\":\"08:01\",\"every\":60}]");
  PASS([[FLSchedule entriesOfArray: list] count] == 2, "every object of the array is an entry");
  PASS([[FLSchedule entriesOfArray: (id)@"x"] count] == 0, "something that is no array has none");
  PASS_EQUAL([FLSchedule identifierForText: @"Bitte trinken!" inArray: list], @"bitte-trinken", "an id is made from the text");
  PASS_EQUAL([FLSchedule identifierForText: @"Trinken" inArray: list], @"trinken-2", "and made different from those there are");
  PASS_EQUAL([FLSchedule identifierForText: @"\u00e4\u00f6 !" inArray: list], @"message", "a text without plain letters still gets one");

  e = Entry(@"{\"text\":\"New\",\"from\":\"09:00\",\"to\":\"09:01\",\"every\":60}");
  changed = [FLSchedule array: list byAddingEntry: e after: nil problem: &problem];
  PASS([changed count] == 3 && [[[changed lastObject] objectForKey: @"id"] isEqual: @"new"],
       "a new entry goes to the end and gets an id");
  PASS([[changed objectAtIndex: 1] isEqual: [list objectAtIndex: 1]] && [[changed objectAtIndex: 1] objectForKey: @"id"] == nil,
       "the others stay exactly as they are, also one without an id");
  changed = [FLSchedule array: list byAddingEntry: Entry(@"{\"id\":\"trinken\",\"text\":\"Bitte trinken\",\"from\":\"11:00\",\"to\":\"19:01\",\"every\":60}")
                        after: [list objectAtIndex: 0] problem: &problem];
  PASS([changed count] == 3 && [[[changed objectAtIndex: 1] objectForKey: @"id"] isEqual: @"bitte-trinken"],
       "a duplicate goes below its original, with an id of its own");

  e = [FLScheduleEntry entryWithDictionary: [list objectAtIndex: 1]];
  [e setText: @"Changed"];
  changed = [FLSchedule array: list byReplacingEntry: [list objectAtIndex: 1] withEntry: e problem: &problem];
  PASS([changed count] == 2 && [[[changed objectAtIndex: 1] objectForKey: @"text"] isEqual: @"Changed"]
       && [[changed objectAtIndex: 1] objectForKey: @"id"] == nil,
       "an entry without an id is found by what it says, and stays without one");
  e = [FLScheduleEntry entryWithDictionary: [list objectAtIndex: 0]];
  [e setEnabled: NO];
  changed = [FLSchedule array: JSON(@"[{\"id\":\"other\",\"text\":\"o\",\"from\":\"1:00\",\"to\":\"2:00\",\"every\":5},"
                                    @"{\"id\":\"trinken\",\"text\":\"Viel trinken\",\"from\":\"11:00\",\"to\":\"19:01\",\"every\":60}]")
             byReplacingEntry: [list objectAtIndex: 0] withEntry: e problem: &problem];
  PASS([changed count] == 2 && [[[changed objectAtIndex: 1] objectForKey: @"enabled"] isEqual: [NSNumber numberWithBool: NO]]
       && [[[changed objectAtIndex: 0] objectForKey: @"id"] isEqual: @"other"],
       "an entry with an id is found by it, wherever it is now");
  problem = nil;
  changed = [FLSchedule array: [NSArray array] byReplacingEntry: [list objectAtIndex: 0] withEntry: e problem: &problem];
  PASS(changed == nil && problem != nil, "an entry that is gone from the device cannot be changed");

  changed = [FLSchedule array: list byRemovingEntry: [list objectAtIndex: 0] problem: &problem];
  PASS([changed count] == 1 && [[[changed objectAtIndex: 0] objectForKey: @"text"] isEqual: @"No id"], "an entry is removed");
  {
    NSMutableArray *full = [NSMutableArray array];
    int i;

    for (i = 0; i < 20; i++)
      {
        [full addObject: [NSDictionary dictionaryWithObjectsAndKeys: [NSString stringWithFormat: @"e%d", i], @"id", @"x", @"text",
                                       @"1:00", @"from", @"2:00", @"to", [NSNumber numberWithInt: 5], @"every", nil]];
      }
    problem = nil;
    PASS([FLSchedule array: full byAddingEntry: Entry(@"{\"text\":\"New\",\"from\":\"09:00\",\"to\":\"09:01\",\"every\":60}")
                     after: nil problem: &problem] == nil && problem != nil,
         "the device keeps twenty entries at most");
  }

  /* --- the device --- */
  {
    FLFleet *fleet = AUTORELEASE([FLFleet new]);
    FLDevice *tv;
    NSDate *before = [NSDate dateWithTimeIntervalSinceNow: -1];

    Feed(fleet, @"tv/den/status", @"{\"state\":\"online\"}");
    Feed(fleet, @"tv/den/config", @"{\"device_name\":\"Den\"}");
    tv = [fleet deviceWithTopic: @"tv/den"];
    PASS([tv schedule] == nil, "a device whose settings have no schedule has none");
    Feed(fleet, @"tv/den/config", @"{\"device_name\":\"Den\",\"schedule\":[{\"text\":\"x\",\"from\":\"1:00\",\"to\":\"2:00\",\"every\":5}]}");
    PASS([[tv schedule] count] == 1, "the schedule is the array in the settings");
    PASS([tv resultOfCommand: @"set/schedule" after: before] == nil, "no answer yet");
    [fleet handleMessage: Msg(@"tv/den/result", @"{\"command\":\"set/schedule\",\"ok\":false,\"message\":\"schedule[0]: from as HH:mm\"}", NO)];
    d = [tv resultOfCommand: @"set/schedule" after: before];
    PASS([[d objectForKey: @"message"] isEqual: @"schedule[0]: from as HH:mm"] && ![[d objectForKey: @"ok"] boolValue],
         "the device's answer to a command is kept");
    PASS([tv resultOfCommand: @"set/schedule" after: [NSDate dateWithTimeIntervalSinceNow: 5]] == nil,
         "an answer from before the command was sent is not the answer to it");
    PASS([tv resultOfCommand: @"set/volume" after: before] == nil, "nor is the answer to another command");
  }

  /* --- what an entry does: a message, the radio for some minutes, turning off --- */
  e = Entry(@"{\"id\":\"a\",\"text\":\"Drink\",\"from\":\"11:00\",\"to\":\"11:01\",\"every\":60}");
  PASS_EQUAL([e action], FLScheduleActionMessage, "an entry that names no action is a message");
  PASS([e isMessage] && [e hasKnownAction], "which this app knows");
  PASS_EQUAL([e whatSummary], @"Drink", "a message is told by its text");

  e = Entry(@"{\"id\":\"w\",\"action\":\"radio\",\"station\":\"s1001\",\"station_name\":\"One FM\",\"minutes\":30,"
            @"\"from\":\"07:00\",\"to\":\"07:01\",\"every\":1440}");
  PASS_EQUAL([e action], FLScheduleActionRadio, "a radio entry");
  PASS(![e isMessage] && [e hasKnownAction], "is no message, and known");
  PASS_EQUAL([e stationID], @"s1001", "its station");
  PASS_EQUAL([e stationName], @"One FM", "the station's name");
  PASS([e minutes] == 30, "its minutes");
  PASS_EQUAL([e whatSummary], @"Radio: One FM for 30 minutes, then off", "a radio entry in a few words");
  PASS_EQUAL([e whenSummary], @"Every day at 07:00", "it runs like any entry");
  PASS([e validationProblem] == nil, "the device takes it without a text");
  [e setMinutes: 1];
  PASS_EQUAL([e whatSummary], @"Radio: One FM for 1 minute, then off", "one minute is not minutes");
  [e setMinutes: 0];
  PASS_EQUAL([e validationProblem], @"The radio plays for 1 to 1440 minutes.", "no minutes are refused");
  [e setMinutes: 1441];
  PASS([e validationProblem] != nil, "more than a day as well");
  e = Entry(@"{\"action\":\"radio\",\"minutes\":30,\"from\":\"07:00\",\"to\":\"07:01\",\"every\":1440}");
  PASS_EQUAL([e validationProblem], @"Choose a station.", "a radio entry needs its station");
  PASS_EQUAL([e whatSummary], @"Radio: no station for 30 minutes, then off", "and says so in the list");
  e = Entry(@"{\"action\":\"radio\",\"station\":\"s7\",\"minutes\":5,\"from\":\"07:00\",\"to\":\"07:01\",\"every\":1440}");
  PASS_EQUAL([e stationName], @"s7", "a station without a name is told by its id");

  e = Entry(@"{\"id\":\"n\",\"action\":\"off\",\"from\":\"22:00\",\"to\":\"22:01\",\"every\":1440}");
  PASS_EQUAL([e action], FLScheduleActionOff, "an entry that turns off");
  PASS_EQUAL([e whatSummary], @"Turn off", "in a few words");
  PASS([e validationProblem] == nil, "needs nothing but its time");
  d = [NSDictionary dictionaryWithObjectsAndKeys: @"off", @"action", @"25:00", @"from", @"22:01", @"to",
                    [NSNumber numberWithInt: 60], @"every", nil];
  PASS([[FLScheduleEntry entryWithDictionary: d] validationProblem] != nil, "but that has to be a time");

  e = Entry(@"{\"id\":\"v\",\"action\":\"volume\",\"level\":3,\"from\":\"22:00\",\"to\":\"22:01\",\"every\":1440}");
  PASS(![e hasKnownAction] && ![e isMessage], "an action of a newer device is not known");
  PASS_EQUAL([e whatSummary], @"volume (this app cannot edit it)", "and shown by its name");
  PASS([e validationProblem] != nil, "it cannot be saved from here");
  [e setEnabled: NO];
  PASS_EQUAL([[e dictionary] objectForKey: @"level"], [NSNumber numberWithInt: 3], "but switched off with all it says");

  /* An older device shows every entry that has a text as a message: none may stay on an action. */
  e = Entry(@"{\"id\":\"a\",\"text\":\"Drink\",\"mode\":\"speech\",\"repeat\":2,\"from\":\"11:00\",\"to\":\"11:01\",\"every\":60,\"x\":1}");
  [e setAction: FLScheduleActionRadio];
  [e setStationID: @"s1002" name: @"Radio Two"];
  [e setMinutes: 20];
  d = [e dictionary];
  PASS([d objectForKey: @"text"] == nil && [d objectForKey: @"mode"] == nil && [d objectForKey: @"repeat"] == nil,
       "an entry made a radio entry loses the message and how it was presented");
  PASS([[d objectForKey: @"action"] isEqual: @"radio"] && [[d objectForKey: @"station"] isEqual: @"s1002"]
       && [[d objectForKey: @"station_name"] isEqual: @"Radio Two"] && [[d objectForKey: @"minutes"] isEqual: [NSNumber numberWithInt: 20]],
       "and says the station and the minutes as the device reads them");
  PASS([[d objectForKey: @"id"] isEqual: @"a"] && [[d objectForKey: @"from"] isEqual: @"11:00"] && [d objectForKey: @"x"] != nil,
       "its id, its times and what this app does not know stay");
  [e setAction: FLScheduleActionOff];
  d = [e dictionary];
  PASS([[d objectForKey: @"action"] isEqual: @"off"] && [d objectForKey: @"station"] == nil && [d objectForKey: @"station_name"] == nil
       && [d objectForKey: @"minutes"] == nil, "made an off entry it loses the station and the minutes");
  [e setAction: FLScheduleActionMessage];
  [e setText: @"Hello"];
  d = [e dictionary];
  PASS([d objectForKey: @"action"] == nil && [[d objectForKey: @"text"] isEqual: @"Hello"],
       "a message names no action, so that every device takes it");
  PASS([e validationProblem] == nil, "and is a message again");

  /* --- ids of entries that have no text --- */
  list = JSON(@"[{\"id\":\"off\",\"action\":\"off\",\"from\":\"22:00\",\"to\":\"22:01\",\"every\":1440}]");
  e = Entry(@"{\"action\":\"off\",\"from\":\"23:00\",\"to\":\"23:01\",\"every\":1440}");
  changed = [FLSchedule array: list byAddingEntry: e after: nil problem: &problem];
  PASS_EQUAL([[changed objectAtIndex: 1] objectForKey: @"id"], @"off-2", "an off entry gets an id of its own");
  e = Entry(@"{\"action\":\"radio\",\"station\":\"s1001\",\"station_name\":\"One FM\",\"minutes\":30,\"from\":\"07:00\",\"to\":\"07:01\",\"every\":1440}");
  changed = [FLSchedule array: list byAddingEntry: e after: nil problem: &problem];
  PASS_EQUAL([[changed objectAtIndex: 1] objectForKey: @"id"], @"radio-one-fm", "a radio entry is named after its station");
  PASS([[changed objectAtIndex: 1] objectForKey: @"text"] == nil, "and gets no text by being added");

  /* --- what a device can do --- */
  {
    FLFleet *fleet = AUTORELEASE([FLFleet new]);
    FLDevice *tv;

    Feed(fleet, @"tv/old/status", @"{\"state\":\"online\",\"off\":true}");
    tv = [fleet deviceWithTopic: @"tv/old"];
    PASS([[tv scheduleActions] count] == 0, "a device that tells no schedule actions has none");
    PASS(![tv supportsScheduleAction: FLScheduleActionRadio] && ![tv supportsScheduleAction: FLScheduleActionOff],
         "so neither the radio nor turning off is offered for it");
    PASS([tv supportsScheduleAction: FLScheduleActionMessage], "messages every device with a schedule runs");
    Feed(fleet, @"tv/new/status", @"{\"state\":\"online\",\"off\":true,\"schedule_actions\":[\"radio\",\"off\",7]}");
    tv = [fleet deviceWithTopic: @"tv/new"];
    PASS([tv supportsScheduleAction: FLScheduleActionRadio] && [tv supportsScheduleAction: FLScheduleActionOff],
         "a device offers what its status lists");
    PASS([[tv scheduleActions] count] == 2, "and nothing that is no name");
    Feed(fleet, @"tv/part/status", @"{\"state\":\"online\",\"schedule_actions\":[\"off\"]}");
    tv = [fleet deviceWithTopic: @"tv/part"];
    PASS(![tv supportsScheduleAction: FLScheduleActionRadio] && [tv supportsScheduleAction: FLScheduleActionOff],
         "each action by itself");
  }

  [pool release];
  return 0;
}
