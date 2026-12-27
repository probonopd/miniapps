/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>
#import "Testing.h"
#import "FLLoginChange.h"
#import "t_FLHelpers.h"
#import "t_FLLoginHelpers.h"

/* The fake command (Tests/fakeminitunnel.py) plays what the login's user name asks for. */
static NSString *tool = nil;

static NSDictionary *
Login(NSString *user)
{
  return [FLLoginChange loginWithServer: @"broker.invalid" port: [NSNumber numberWithInt: 8883] tls: YES
                                   user: user password: @"s3cret pass" passphrase: @"" problem: NULL];
}

static FLLoginChange *
Run(NSString *name, NSString *user, BOOL testOnly, Watcher *watcher)
{
  return RunLogin(tool, name, Login(user), testOnly, watcher);
}

int
main(void)
{
  NSAutoreleasePool *pool = [NSAutoreleasePool new];
  NSString *record = [NSTemporaryDirectory() stringByAppendingPathComponent:
    [NSString stringWithFormat: @"fl-login-record-%d.json", (int)getpid()]];
  NSDictionary *names, *login, *recorded;
  NSNumber *port, *tls;
  NSString *problem;
  FLLoginChange *change;
  Watcher *watcher;

  UseEnglish();
  /* A child gets the environment this tool was started with, so the record's place is handed on by a wrapper. */
  tool = [NSTemporaryDirectory() stringByAppendingPathComponent:
    [NSString stringWithFormat: @"fl-login-tool-%d.sh", (int)getpid()]];
  [[NSString stringWithFormat: @"#!/bin/sh\nFAKE_MINITUNNEL_RECORD='%@' exec '%@' \"$@\"\n", record,
     [[[NSFileManager defaultManager] currentDirectoryPath] stringByAppendingPathComponent: @"../fakeminitunnel.py"]]
    writeToFile: tool atomically: YES encoding: NSUTF8StringEncoding error: NULL];
  [[NSFileManager defaultManager] setAttributes: [NSDictionary dictionaryWithObject: [NSNumber numberWithInt: 0700]
                                                                            forKey: NSFilePosixPermissions]
                                   ofItemAtPath: tool error: NULL];

  START_SET("devices minitunnel knows")
    names = [FLLoginChange namesByTopicInList:
      @"living           tv/living  SHA256:abc\nkitchen          echo/kitchen  SHA256:def\n"
      @"broken: devices/broken.json: unexpected end of JSON input\nodd  a topic with blanks  SHA256:x\n\n"];
    PASS_EQUAL([names objectForKey: @"tv/living"], @"living", "a device is found by its topic");
    PASS_EQUAL([names objectForKey: @"echo/kitchen"], @"kitchen", "and the next one");
    PASS_EQUAL([names objectForKey: @"a topic with blanks"], @"odd", "a topic may have blanks");
    PASS([names count] == 3, "a device whose file cannot be read is not offered");
    problem = nil;
    names = [FLLoginChange namesByTopicWithTool: tool problem: &problem];
    PASS_EQUAL([names objectForKey: @"projector/attic"], @"beamer", "the list comes from the command");
    PASS([names objectForKey: @"tv/living/call"] == nil, "a call app has no name: it cannot be served");
    PASS([FLLoginChange namesByTopicWithTool: @"/nonexistent/minitunnel" problem: &problem] == nil && [problem length] > 0,
         "without the command there is no list, and a reason");
  END_SET("devices minitunnel knows")

  START_SET("what the user typed")
    port = tls = nil;
    PASS_EQUAL([FLLoginChange hostInServerText: @" broker.example.org " port: &port tls: &tls], @"broker.example.org",
               "a host name");
    PASS(port == nil && tls == nil, "which says nothing about port and TLS");
    PASS_EQUAL([FLLoginChange hostInServerText: @"mqtts://broker.example.org:8884/" port: &port tls: &tls],
               @"broker.example.org", "a URL gives its host");
    PASS([port intValue] == 8884 && tls != nil && [tls boolValue], "and its port and TLS");
    PASS_EQUAL([FLLoginChange hostInServerText: @"mqtt://10.0.0.2" port: &port tls: &tls], @"10.0.0.2", "mqtt:// URL");
    PASS(port == nil && tls != nil && ![tls boolValue], "means no TLS");
    PASS_EQUAL([FLLoginChange hostInServerText: @"[fe80::1]:1883" port: &port tls: &tls], @"fe80::1", "IPv6 in brackets");
    PASS([port intValue] == 1883, "with its port");
    PASS_EQUAL([FLLoginChange hostInServerText: @"fe80::1" port: &port tls: &tls], @"fe80::1", "IPv6 without a port");
    PASS([FLLoginChange hostInServerText: @"" port: NULL tls: NULL] == nil, "nothing is no server");
    PASS([FLLoginChange hostInServerText: @"http://example.org" port: NULL tls: NULL] == nil, "http is not MQTT");
    PASS([FLLoginChange hostInServerText: @"mqtts://user:pw@example.org" port: NULL tls: NULL] == nil,
         "a login inside the address is refused");
    PASS([FLLoginChange hostInServerText: @"example.org:99999" port: NULL tls: NULL] == nil, "no such port");
    PASS([FLLoginChange hostInServerText: @"example.org/path" port: NULL tls: NULL] == nil, "a path is refused");

    login = [FLLoginChange loginWithServer: @"mqtts://broker.example.org:8883" port: [NSNumber numberWithInt: 8883]
                                       tls: YES user: @"u" password: @"p" passphrase: nil problem: &problem];
    PASS_EQUAL([login objectForKey: @"server"], @"broker.example.org", "the command gets the host");
    PASS_EQUAL([login objectForKey: @"passphrase"], @"", "no passphrase is an empty one");
    PASS([[login allKeys] count] == 6, "the six values of the contract");
    problem = nil;
    PASS([FLLoginChange loginWithServer: @"broker.example.org:1883" port: [NSNumber numberWithInt: 8883]
                                    tls: YES user: @"u" password: @"p" passphrase: @"" problem: &problem] == nil
         && [problem length] > 0, "two different ports are refused, not picked from");
    PASS([FLLoginChange loginWithServer: @"mqtt://broker.example.org" port: [NSNumber numberWithInt: 8883]
                                    tls: YES user: @"u" password: @"p" passphrase: @"" problem: &problem] == nil,
         "mqtt:// with TLS on is refused");
    PASS([FLLoginChange loginWithServer: @"broker.example.org" port: nil
                                    tls: YES user: @"u" password: @"p" passphrase: @"" problem: &problem] == nil,
         "no port is refused");
    PASS([FLLoginChange loginWithServer: @"broker.example.org" port: [NSNumber numberWithInt: 70000]
                                    tls: YES user: @"u" password: @"p" passphrase: @"" problem: &problem] == nil,
         "port 70000 is refused");
    PASS([FLLoginChange loginWithServer: @"broker.example.org" port: [NSNumber numberWithInt: 8883]
                                    tls: YES user: @"u" password: @"p\nq" passphrase: @"" problem: &problem] == nil,
         "a password with a line break is refused");
  END_SET("what the user typed")

  START_SET("a change that works")
    watcher = AUTORELEASE([Watcher new]);
    change = Run(@"living", @"ok", NO, watcher);
    PASS(watcher->finished && watcher->finishCount == 1, "the end is told once");
    PASS([change outcome] == FLLoginOutcomeDone, "it is done");
    PASS_EQUAL(States(change), @"ooooooooos", "every step is reported, the call app skipped");
    PASS_EQUAL([[change stepWithIdentifier: @"local"] detail], @"broker.invalid:8883", "a step's detail is kept");
    PASS_EQUAL([[change stepWithIdentifier: @"callapp"] detail], @"no call app on this device", "also of a skipped one");
    PASS_EQUAL([change resultText], @"The device uses the new login.", "the command's last words");
    PASS([change commitDone] && ![change isRunning], "the device has the new login");
    PASS([change cancelEffect] == FLLoginCancelNothingRunning && ![change cancel], "nothing left to stop");
    recorded = [NSJSONSerialization JSONObjectWithData: [NSData dataWithContentsOfFile: record] options: 0 error: NULL];
    PASS_EQUAL([recorded objectForKey: @"args"], ([NSArray arrayWithObjects: @"living", @"set-login", nil]),
               "the command is run as the contract says, the password not among the arguments");
    login = [NSJSONSerialization JSONObjectWithData: [[recorded objectForKey: @"input"] dataUsingEncoding: NSUTF8StringEncoding]
                                            options: 0 error: NULL];
    PASS_EQUAL([login objectForKey: @"password"], @"s3cret pass", "the password goes in on standard input");
    PASS_EQUAL([login objectForKey: @"server"], @"broker.invalid", "with the server");
    PASS([[login objectForKey: @"port"] intValue] == 8883, "and the port");
    PASS([[[login objectForKey: @"tls"] description] isEqualToString: @"1"]
         && [[[recorded objectForKey: @"input"] stringByReplacingOccurrencesOfString: @" " withString: @""]
              rangeOfString: @"\"tls\":true"].location != NSNotFound, "TLS is a JSON boolean");
    PASS([watcher->effects count] > 0 && [[watcher->effects objectAtIndex: 0] intValue] == FLLoginCancelBeforeDevice,
         "while this computer checks, stopping costs nothing");
    PASS([watcher->effects containsObject: [NSNumber numberWithInt: FLLoginCancelDuringTrial]], "then the trial");
    PASS([[watcher->effects lastObject] intValue] == FLLoginCancelRefused, "and from the commit on no stopping");
  END_SET("a change that works")

  START_SET("a test")
    watcher = AUTORELEASE([Watcher new]);
    change = Run(@"echo", @"ok", YES, watcher);
    PASS([change outcome] == FLLoginOutcomeDone && [change isTestOnly], "a test passes");
    PASS_EQUAL(States(change), @"ooooooosss", "the change itself is skipped");
    PASS(![change commitBegan], "the device was not asked to switch");
    recorded = [NSJSONSerialization JSONObjectWithData: [NSData dataWithContentsOfFile: record] options: 0 error: NULL];
    PASS_EQUAL([recorded objectForKey: @"args"], ([NSArray arrayWithObjects: @"echo", @"set-login", @"--test-only", nil]),
               "a test is asked for with --test-only");
    PASS(![watcher->effects containsObject: [NSNumber numberWithInt: FLLoginCancelRefused]],
         "a test can be stopped at every step");
  END_SET("a test")

  START_SET("failures the command reports")
    watcher = AUTORELEASE([Watcher new]);
    change = Run(@"living", @"fail-local", NO, watcher);
    PASS([change outcome] == FLLoginOutcomeUnchanged, "the login does not work from here: unchanged");
    PASS_EQUAL(States(change), @"f---------", "and the device was never asked");
    PASS_EQUAL([[change stepWithIdentifier: @"local"] detail], @"refused by the fake", "with the reason");

    watcher = AUTORELEASE([Watcher new]);
    change = Run(@"living", @"fail-probe", NO, watcher);
    PASS([change outcome] == FLLoginOutcomeUnchanged && ![change commitBegan], "the device cannot log in: unchanged");
    PASS_EQUAL(States(change), @"ooof------", "it stops at that step");

    watcher = AUTORELEASE([Watcher new]);
    change = Run(@"living", @"partly", NO, watcher);
    PASS([change outcome] == FLLoginOutcomeChangedPartly && [change commitDone], "changed, a later step failed");
    PASS_EQUAL(States(change), @"oooooooof-", "the failed step is the record");
  END_SET("failures the command reports")

  START_SET("a command that does not keep the contract")
    watcher = AUTORELEASE([Watcher new]);
    change = Run(@"living", @"usage", NO, watcher);
    PASS([change outcome] == FLLoginOutcomeRefused, "exit 2 is a refused input");
    PASS_EQUAL([change resultText], @"minitunnel: set-login: port out of range", "with what the command wrote");

    watcher = AUTORELEASE([Watcher new]);
    change = Run(@"nobody", @"ok", NO, watcher);
    PASS([change outcome] == FLLoginOutcomeUnknown, "an end without a result is not taken for one");
    PASS_EQUAL([change resultText], @"minitunnel: no device nobody", "its error is shown");

    watcher = AUTORELEASE([Watcher new]);
    change = Run(@"living", @"garbage", NO, watcher);
    PASS([change outcome] == FLLoginOutcomeUnknown, "a line outside the contract makes the result unknown");
    PASS([[change resultText] rangeOfString: @"progress"].location != NSNotFound, "and is shown");

    watcher = AUTORELEASE([Watcher new]);
    change = Run(@"living", @"noresult", NO, watcher);
    PASS([change outcome] == FLLoginOutcomeUnknown && ![change commitBegan], "no result line: unknown");

    watcher = AUTORELEASE([Watcher new]);
    change = Run(@"living", @"silent", NO, watcher);
    PASS([change outcome] == FLLoginOutcomeDeviceSilent, "exit 4 with result unknown: the device did not answer");
    PASS([change commitBegan] && ![change commitDone], "after the commit was sent");
    PASS_EQUAL([change resultText], @"The device answered on neither login.", "with the command's words");

    watcher = AUTORELEASE([Watcher new]);
    change = Run(@"living", @"mismatch", NO, watcher);
    PASS([change outcome] == FLLoginOutcomeUnknown, "result and exit status that disagree: unknown");

    watcher = AUTORELEASE([Watcher new]);
    change = AUTORELEASE([[FLLoginChange alloc] initWithTool: @"/nonexistent/minitunnel" name: @"living"
                                                       login: Login(@"ok") testOnly: NO]);
    problem = nil;
    PASS(![change startWithProblem: &problem] && [problem length] > 0 && ![change isRunning],
         "without the command nothing starts");
  END_SET("a command that does not keep the contract")

  START_SET("stopping")
    watcher = AUTORELEASE([Watcher new]);
    watcher->cancelAtStep = @"local";
    change = Run(@"living", @"slow", NO, watcher);
    PASS(watcher->cancelTaken, "stopping is taken while this computer checks");
    PASS([change outcome] == FLLoginOutcomeStopped, "it ends as stopped");
    PASS_EQUAL(States(change), @"r---------", "nothing went on after it");

    watcher = AUTORELEASE([Watcher new]);
    watcher->cancelAtStep = @"trial";
    change = Run(@"living", @"slow", NO, watcher);
    PASS(watcher->cancelTaken && [change outcome] == FLLoginOutcomeStopped, "a trial can be stopped");
    PASS(![change commitBegan], "before the commit");

    watcher = AUTORELEASE([Watcher new]);
    watcher->cancelAtStep = @"trial";
    change = Run(@"living", @"slow-graceful", NO, watcher);
    PASS(watcher->cancelTaken && [change outcome] == FLLoginOutcomeUnchanged,
         "a command that says how it ended is believed over the stop");
    PASS_EQUAL(States(change), @"oooof-----", "and its last step is shown");

    watcher = AUTORELEASE([Watcher new]);
    watcher->cancelAtStep = @"live";
    change = Run(@"living", @"slow", NO, watcher);
    PASS(!watcher->cancelTaken, "a change is not stopped right before the commit");
    PASS([change outcome] == FLLoginOutcomeDone, "it runs to its end");

    watcher = AUTORELEASE([Watcher new]);
    watcher->cancelAtStep = @"commit";
    change = Run(@"living", @"slow", NO, watcher);
    PASS(!watcher->cancelTaken && [change outcome] == FLLoginOutcomeDone, "nor during the commit");

    watcher = AUTORELEASE([Watcher new]);
    watcher->cancelAtStep = @"record";
    change = Run(@"living", @"slow", NO, watcher);
    PASS(!watcher->cancelTaken && [change outcome] == FLLoginOutcomeDone, "nor while this computer records it");

    watcher = AUTORELEASE([Watcher new]);
    watcher->cancelAtStep = @"live";
    change = Run(@"living", @"slow", YES, watcher);
    PASS(watcher->cancelTaken && [change outcome] == FLLoginOutcomeStopped, "a test can be stopped at its last step");
  END_SET("stopping")

  [[NSFileManager defaultManager] removeFileAtPath: record handler: nil];
  [[NSFileManager defaultManager] removeFileAtPath: tool handler: nil];
  [pool release];
  return 0;
}
