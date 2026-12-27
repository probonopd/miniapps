/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>
#import "Testing.h"
#import "t_FLHelpers.h"
#import "FLMessageOptions.h"
#import "FLCommand.h"
#import "FLSavedMessages.h"

static NSDictionary *
Payload(FLCommand *command)
{
  return [NSJSONSerialization JSONObjectWithData: [command payload] options: 0 error: NULL];
}

static NSString *
Text(FLCommand *command)
{
  return [[[NSString alloc] initWithData: [command payload] encoding: NSUTF8StringEncoding] autorelease];
}

int main(void)
{
  NSAutoreleasePool *pool = [NSAutoreleasePool new];
  FLDevice *d = [[[FLDevice alloc] initWithTopic: @"tv/den"] autorelease];
  FLMessageOptions *o = [FLMessageOptions options];
  FLMessageOptions *back;
  NSUserDefaults *defaults = [NSUserDefaults standardUserDefaults];
  FLSavedMessages *saved;
  NSString *problem = nil;
  NSDictionary *want;
  FLCommand *c;

  UseEnglish();
  [d setMessage: Msg(@"tv/den/status", @"{\"state\":\"online\"}", YES) forSuffix: @"status"];

  /* --- nothing chosen: the device decides --- */
  PASS([o isEmpty], "new options say nothing");
  PASS([o validationProblem] == nil, "and are fine");
  PASS_EQUAL([o summary], @"As set on the device", "which the summary says");
  PASS([[o dictionary] count] == 0, "and no key is sent");
  c = [FLCommand showMessage: @"Dinner" options: o device: d problem: &problem];
  PASS_EQUAL(Text(c), @"Dinner", "a message without options goes out as the plain text");

  /* --- the device's limits (Settings.java NUMBERS, MessageSpec.check) --- */
  [o setMode: @"loud"];
  PASS([o validationProblem] != nil, "a mode the device does not know is refused");
  [o setMode: @"both"];
  [o setShowSeconds: [NSNumber numberWithInt: 3601]];
  PASS([o validationProblem] != nil, "more than 3600 seconds on screen is refused");
  [o setShowSeconds: [NSNumber numberWithInt: -1]];
  PASS([o validationProblem] != nil, "so is less than 0");
  [o setShowSeconds: [NSNumber numberWithInt: 0]];
  PASS([o validationProblem] == nil, "0 is allowed: until a key is pressed");
  [o setRepeatCount: [NSNumber numberWithInt: 0]];
  PASS([o validationProblem] != nil, "spoken 0 times is refused");
  [o setRepeatCount: [NSNumber numberWithInt: 11]];
  PASS([o validationProblem] != nil, "and 11 times");
  [o setRepeatCount: [NSNumber numberWithInt: 3]];
  [o setPause: [NSNumber numberWithInt: 61]];
  PASS([o validationProblem] != nil, "a pause of more than 60 seconds is refused");
  [o setPause: [NSNumber numberWithInt: 10]];
  PASS([o validationProblem] == nil, "all in range is fine");
  PASS(![o isEmpty], "and no longer nothing");

  /* --- what goes to the device --- */
  [o setShowSeconds: [NSNumber numberWithInt: 30]];
  c = [FLCommand showMessage: @" Dinner is ready " options: o device: d problem: &problem];
  want = [NSDictionary dictionaryWithObjectsAndKeys: @"Dinner is ready", @"text", @"both", @"mode",
                       [NSNumber numberWithInt: 30], @"show_seconds", [NSNumber numberWithInt: 3], @"repeat",
                       [NSNumber numberWithInt: 10], @"pause", nil];
  PASS_EQUAL([c topic], @"tv/den/cmd/message", "a message with options goes to cmd/message");
  PASS_EQUAL(Payload(c), want, "as an object with the device's key names");
  PASS(![c isRetained], "not retained");
  [o setRepeatCount: [NSNumber numberWithInt: 99]];
  PASS([FLCommand showMessage: @"x" options: o device: d problem: &problem] == nil && problem != nil,
       "options out of range never leave this computer");
  [o setRepeatCount: nil];
  [o setPause: nil];
  [o setMode: @"speech"];
  [o setShowSeconds: nil];
  c = [FLCommand showMessage: @"{\"a\":1}" options: o device: d problem: &problem];
  want = [NSDictionary dictionaryWithObjectsAndKeys: @"{\"a\":1}", @"text", @"speech", @"mode", nil];
  PASS_EQUAL(Payload(c), want, "with options, a text that looks like an object is still the text");

  /* --- ending a message --- */
  c = [FLCommand clearMessageOnDevice: d];
  PASS_EQUAL([c topic], @"tv/den/cmd/message", "clearing goes to cmd/message");
  PASS([[c payload] length] == 0 && ![c isRetained], "as an empty text, which ends the active message; not retained");
  PASS([FLCommand clearMessageOnDevice: nil] == nil, "no device, no command");

  /* --- in words --- */
  [o setMode: @"both"];
  [o setShowSeconds: [NSNumber numberWithInt: 30]];
  [o setRepeatCount: [NSNumber numberWithInt: 2]];
  PASS_EQUAL([o summary], @"On screen and spoken, 30 s, 2 times", "the summary names what was chosen");
  [o setShowSeconds: [NSNumber numberWithInt: 0]];
  [o setRepeatCount: nil];
  [o setMode: @"text"];
  PASS_EQUAL([o summary], @"On screen, until a key is pressed", "0 seconds in words");
  PASS_EQUAL([o timingSummary], @"until a key is pressed", "the part that is not the mode, for where the mode is shown apart");
  PASS_EQUAL([[FLMessageOptions options] timingSummary], @"", "which is empty when nothing is set");

  /* --- stored and read back --- */
  [o setPause: [NSNumber numberWithInt: 7]];
  back = [FLMessageOptions optionsWithDictionary: [o dictionary]];
  PASS_EQUAL(back, o, "options survive their dictionary");
  PASS_EQUAL([[o copy] autorelease], o, "and a copy is equal");
  back = [FLMessageOptions optionsWithDictionary:
            [NSDictionary dictionaryWithObjectsAndKeys: @"loud", @"mode", @"7", @"repeat", @"ivona", @"voice", nil]];
  PASS([back isEmpty], "stored values of the wrong kind or out of range are dropped, the device decides then");

  /* --- saved messages keep their options --- */
  [defaults removeObjectForKey: @"SavedMessages"];
  saved = [[[FLSavedMessages alloc] initWithDefaults: defaults] autorelease];
  [saved addMessage: @"Plain" problem: NULL];
  PASS([saved addMessage: @"Dinner" options: o problem: &problem], "a message is saved with options");
  [o setMode: @"speech"];
  PASS_EQUAL([[saved optionsAtIndex: 1] mode], @"text", "which are its own from then on");
  PASS([[saved optionsAtIndex: 0] isEmpty], "a message saved without has none");
  [saved moveMessageAtIndex: 1 toIndex: 0];
  [saved replaceMessageAtIndex: 0 withMessage: @"Dinner is ready" problem: NULL];
  saved = [[[FLSavedMessages alloc] initWithDefaults: defaults] autorelease];
  PASS_EQUAL([[saved messages] objectAtIndex: 0], @"Dinner is ready", "after a move and a new text");
  PASS_EQUAL([[saved optionsAtIndex: 0] pause], [NSNumber numberWithInt: 7], "the options are still with their message, also after a restart");
  PASS([[saved optionsAtIndex: 1] isEmpty], "and not with the other one");
  PASS([saved setOptions: o atIndex: 1 problem: &problem], "options can be given later");
  PASS_EQUAL([[saved optionsAtIndex: 1] mode], @"speech", "and are kept");
  [o setPause: [NSNumber numberWithInt: 500]];
  PASS(![saved setOptions: o atIndex: 1 problem: &problem], "but not ones the device would refuse");
  [saved removeMessageAtIndex: 0];
  PASS_EQUAL([[saved optionsAtIndex: 0] mode], @"speech", "removing a message takes its options along, not the next one's");

  [defaults removeObjectForKey: @"SavedMessages"];
  [defaults synchronize];
  [pool release];
  return 0;
}
