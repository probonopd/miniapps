/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>
#import "Testing.h"
#import "FLLoginChange.h"
#import "t_FLLoginHelpers.h"

/*
 * Fleet's reader against the real `minitunnel NAME set-login`, started by Tests/real-set-login.sh inside
 * minitunnel's own test set-up: its test broker and a device on the loopback interface, the configuration in
 * temporary directories named by the environment. Run alone it does nothing: it must never meet the real
 * configuration of this computer.
 */

static NSString *
Env(const char *name)
{
  const char *value = getenv(name);

  return value != NULL ? [NSString stringWithUTF8String: value] : (NSString *)nil;
}

static NSDictionary *
Back(void)
{
  /* The login the device came with. */
  return [FLLoginChange loginWithServer: Env("FLEET_REAL_SERVER")
                                   port: [NSNumber numberWithInt: [Env("FLEET_REAL_PORT") intValue]]
                                    tls: NO user: @"old" password: @"old-password" passphrase: @"owner-secret" problem: NULL];
}

static NSDictionary *
Login(NSString *password)
{
  return [FLLoginChange loginWithServer: Env("FLEET_REAL_SERVER")
                                   port: [NSNumber numberWithInt: [Env("FLEET_REAL_PORT") intValue]]
                                    tls: NO user: @"new" password: password passphrase: @"owner-secret" problem: NULL];
}

int
main(void)
{
  NSAutoreleasePool *pool = [NSAutoreleasePool new];
  NSString *tool = Env("FLEET_REAL_MINITUNNEL");
  NSString *config = Env("XDG_CONFIG_HOME");
  NSString *problem = nil;
  NSMutableDictionary *odd;
  NSDictionary *names;
  FLLoginChange *change;
  Watcher *watcher;
  FLLoginStep *step;
  NSEnumerator *e;

  START_SET("the real set-login command")
    if (tool == nil || Env("FLEET_REAL_SERVER") == nil || config == nil
        || [config isEqualToString: [NSHomeDirectory() stringByAppendingPathComponent: @".config"]]
        || [[NSFileManager defaultManager] fileExistsAtPath: [config stringByAppendingPathComponent: @"minitunnel/devices/tv.json"]] == NO)
      {
        SKIP("only inside Tests/real-set-login.sh, with a temporary configuration")
      }

    names = [FLLoginChange namesByTopicWithTool: tool problem: &problem];
    PASS_EQUAL([names objectForKey: Env("FLEET_REAL_TOPIC")], @"tv", "the device is found by its topic in `minitunnel list`");
    PASS([names count] == 1, "and nothing else is");

    watcher = AUTORELEASE([Watcher new]);
    change = RunLogin(tool, @"tv", Login(@"new-secret"), YES, watcher);
    NSLog(@"test only: %@ / %@", States(change), [change resultText]);
    PASS([change outcome] == FLLoginOutcomeDone, "a test passes");
    PASS(![change commitBegan], "and does not ask the device to switch");
    PASS(![watcher->effects containsObject: [NSNumber numberWithInt: FLLoginCancelRefused]], "it can be stopped at every step");
    PASS([[change stepWithIdentifier: @"confirm"] state] == FLLoginStepDone, "the device proved the login in both directions");

    watcher = AUTORELEASE([Watcher new]);
    change = RunLogin(tool, @"tv", Login(@"wrong-password"), NO, watcher);
    NSLog(@"bad password: %@ / %@ / %@", States(change), [[change stepWithIdentifier: @"local"] detail], [change resultText]);
    PASS([change outcome] == FLLoginOutcomeUnchanged, "a wrong password: unchanged");
    PASS([[change stepWithIdentifier: @"local"] state] == FLLoginStepFailed, "found by this computer's own check");
    PASS([[change stepWithIdentifier: @"connect"] state] == FLLoginStepPending, "before the device was contacted");
    e = [[change steps] objectEnumerator];
    while ((step = [e nextObject]) != nil)
      {
        PASS([[step detail] rangeOfString: @"wrong-password"].location == NSNotFound
             && [[step detail] rangeOfString: @"owner-secret"].location == NSNotFound, "no secret in a detail");
      }

    watcher = AUTORELEASE([Watcher new]);
    change = RunLogin(tool, @"tv", [FLLoginChange loginWithServer: Env("FLEET_REAL_SERVER")
                                                             port: [NSNumber numberWithInt: [Env("FLEET_REAL_PORT") intValue]]
                                                              tls: NO user: @"new" password: @"new-secret"
                                                       passphrase: @"not the passphrase" problem: NULL], NO, watcher);
    NSLog(@"wrong passphrase: %d / %@ / %@", [change outcome], States(change), [change resultText]);
    PASS([change outcome] == FLLoginOutcomeUnchanged || [change outcome] == FLLoginOutcomeRefused,
         "a wrong owner key passphrase changes nothing");

    odd = [NSMutableDictionary dictionaryWithDictionary: Login(@"new-secret")];
    [odd setObject: @"x" forKey: @"tsl"];
    watcher = AUTORELEASE([Watcher new]);
    change = RunLogin(tool, @"tv", odd, NO, watcher);
    NSLog(@"bad input: %@", [change resultText]);
    PASS([change outcome] == FLLoginOutcomeRefused, "input the command refuses ends as refused (exit 2)");
    PASS([[change resultText] hasPrefix: @"minitunnel: "] && [[change resultText] rangeOfString: @"\n"].location == NSNotFound,
         "with its one line of reason");
    PASS_EQUAL(States(change), @"----------", "and without a step");

    watcher = AUTORELEASE([Watcher new]);
    change = RunLogin(tool, @"tv", Login(@"new-secret"), NO, watcher);
    NSLog(@"change: %@ / %@ / callapp: %@", States(change), [change resultText], [[change stepWithIdentifier: @"callapp"] detail]);
    /* As Fleet sends it (no "callapp" key) the command also goes for the call app; the device of this test says
       that it has none, so the real command skips that step and is done (exit 0). */
    PASS([change outcome] == FLLoginOutcomeDone, "the device is changed, and it has no call app to change");
    PASS([change commitDone], "the device took the new login into use");
    PASS([[change stepWithIdentifier: @"record"] state] == FLLoginStepDone, "and this computer recorded it");
    PASS([[change stepWithIdentifier: @"callapp"] state] == FLLoginStepSkipped, "the call app step is skipped");
    PASS([watcher->effects containsObject: [NSNumber numberWithInt: FLLoginCancelRefused]],
         "from the commit on it could not be stopped");

    watcher = AUTORELEASE([Watcher new]);
    change = RunLogin(tool, @"tv", Login(@"new-secret"), YES, watcher);
    NSLog(@"test after the change: %d / %@ / %@", [change outcome], States(change), [change resultText]);
    PASS([change outcome] == FLLoginOutcomeDone, "a test after the change passes over the new login");
    odd = [NSMutableDictionary dictionaryWithDictionary: Back()];
    [odd setObject: [NSNumber numberWithBool: NO] forKey: @"callapp"];
    watcher = AUTORELEASE([Watcher new]);
    change = RunLogin(tool, @"tv", odd, NO, watcher);
    NSLog(@"change back, call app left alone: %@ / %@", States(change), [change resultText]);
    PASS([change outcome] == FLLoginOutcomeDone, "a change that leaves the call app alone is done (exit 0)");
    PASS([change commitDone] && [[change stepWithIdentifier: @"callapp"] state] == FLLoginStepSkipped,
         "with the call app skipped");

    watcher = AUTORELEASE([Watcher new]);
    watcher->cancelAtStep = @"trial";
    change = RunLogin(tool, @"tv", Login(@"new-secret"), NO, watcher);
    NSLog(@"stopped in trial: %d / %@ / %@", [change outcome], States(change), [change resultText]);
    PASS(watcher->cancelTaken, "a change is stopped in its trial");
    PASS([change outcome] == FLLoginOutcomeUnchanged || [change outcome] == FLLoginOutcomeStopped,
         "and ends with the login it had");
    PASS(![change commitBegan], "before the commit");

    /* The contract: stopped before the commit, the device goes back at once and takes the next change. */
    watcher = AUTORELEASE([Watcher new]);
    change = RunLogin(tool, @"tv", Login(@"new-secret"), YES, watcher);
    NSLog(@"test after the stop: %@ / %@ / %@", States(change), [[change stepWithIdentifier: @"connect"] detail],
          [change resultText]);
    PASS([change outcome] == FLLoginOutcomeDone, "after the stop the device takes the next request at once");
  END_SET("the real set-login command")

  [pool release];
  return 0;
}
