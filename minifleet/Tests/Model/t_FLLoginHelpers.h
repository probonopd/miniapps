/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
/* What the tests of the login change share: a delegate that records, and a run to its end. */
#import <Foundation/Foundation.h>
#import "FLLoginChange.h"

@interface Watcher : NSObject <FLLoginChangeDelegate>
{
@public
  NSMutableArray *effects;
  NSString *cancelAtStep;
  BOOL cancelTaken;
  BOOL finished;
  int finishCount;
}
@end

@implementation Watcher

- (id)init
{
  self = [super init];
  effects = [NSMutableArray new];
  return self;
}

- (void)loginChangeDidProgress: (FLLoginChange *)change
{
  [effects addObject: [NSNumber numberWithInt: [change cancelEffect]]];
  if (cancelAtStep != nil && [[change stepWithIdentifier: cancelAtStep] state] == FLLoginStepRunning)
    {
      cancelTaken = [change cancel];
      cancelAtStep = nil;
    }
}

- (void)loginChangeDidFinish: (FLLoginChange *)change
{
  finished = YES;
  finishCount++;
}

@end

static inline FLLoginChange *
RunLogin(NSString *tool, NSString *name, NSDictionary *login, BOOL testOnly, Watcher *watcher)
{
  FLLoginChange *change = AUTORELEASE([[FLLoginChange alloc] initWithTool: tool name: name login: login testOnly: testOnly]);
  /* Longer than the command waits for a device, so that its own verdict is what the test sees. */
  NSDate *limit = [NSDate dateWithTimeIntervalSinceNow: 120];
  NSString *problem = nil;

  [change setDelegate: watcher];
  if (![change startWithProblem: &problem])
    {
      NSLog(@"start failed: %@", problem);
      return change;
    }
  while (!watcher->finished && [limit timeIntervalSinceNow] > 0)
    {
      [[NSRunLoop currentRunLoop] runMode: NSDefaultRunLoopMode beforeDate: [NSDate dateWithTimeIntervalSinceNow: 0.1]];
    }
  return change;
}

static inline NSString *
States(FLLoginChange *change)
{
  NSMutableString *text = [NSMutableString string];
  NSEnumerator *e = [[change steps] objectEnumerator];
  FLLoginStep *step;

  while ((step = [e nextObject]) != nil)
    {
      [text appendFormat: @"%C", [@"-rofs" characterAtIndex: [step state]]];
    }
  return text;
}
