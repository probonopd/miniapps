/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>
#import "Testing.h"
#import "t_FLHelpers.h"
#import "FLSavedMessages.h"

static int changes = 0;

@interface Counter : NSObject
@end

@implementation Counter
- (void)changed: (NSNotification *)notification
{
  changes++;
}
@end

int main(void)
{
  NSAutoreleasePool *pool = [NSAutoreleasePool new];
  /* The test tool's own defaults domain, emptied before and after: never the app's. */
  NSUserDefaults *defaults = [NSUserDefaults standardUserDefaults];
  FLSavedMessages *saved, *again;
  Counter *counter = [[Counter new] autorelease];
  NSString *problem = nil;
  NSArray *want;
  NSMutableString *longText = [NSMutableString string];
  int i;

  UseEnglish();
  [defaults removeObjectForKey: @"SavedMessages"];
  saved = [[[FLSavedMessages alloc] initWithDefaults: defaults] autorelease];
  [[NSNotificationCenter defaultCenter] addObserver: counter
                                           selector: @selector(changed:)
                                               name: FLSavedMessagesDidChangeNotification
                                             object: saved];
  PASS([[saved messages] count] == 0, "a new list is empty");

  /* --- adding --- */
  PASS([saved addMessage: @"  Dinner is ready  " problem: &problem], "a message is added");
  want = [NSArray arrayWithObject: @"Dinner is ready"];
  PASS_EQUAL([saved messages], want, "without the blanks around it");
  PASS(changes == 1, "and announced");
  PASS(![saved addMessage: @"   " problem: &problem] && problem != nil, "an empty message is refused, with a reason");
  problem = nil;
  PASS(![saved addMessage: @"Dinner is ready" problem: &problem] && problem != nil, "the same message twice is refused");
  for (i = 0; i < 1001; i++)
    {
      [longText appendString: @"x"];
    }
  PASS(![saved addMessage: longText problem: &problem], "a message too long to be spoken is refused");
  PASS(![saved addMessage: nil problem: NULL], "no message, with nowhere to put the reason, is refused quietly");
  PASS(changes == 1, "a refusal announces nothing");
  [saved addMessage: @"Bedtime" problem: NULL];
  [saved addMessage: @"The taxi is here" problem: NULL];

  /* --- kept --- */
  again = [[[FLSavedMessages alloc] initWithDefaults: defaults] autorelease];
  want = [NSArray arrayWithObjects: @"Dinner is ready", @"Bedtime", @"The taxi is here", nil];
  PASS_EQUAL([again messages], want, "another list on the same defaults has the messages, in order");

  /* --- editing --- */
  PASS([saved replaceMessageAtIndex: 1 withMessage: @"Time for bed" problem: &problem], "a message is changed");
  PASS_EQUAL([[saved messages] objectAtIndex: 1], @"Time for bed", "in its place");
  PASS([saved replaceMessageAtIndex: 1 withMessage: @"Time for bed " problem: &problem], "to itself is no duplicate");
  PASS(![saved replaceMessageAtIndex: 1 withMessage: @"Dinner is ready" problem: &problem], "to another one's text is");
  PASS(![saved replaceMessageAtIndex: 1 withMessage: @"" problem: &problem], "to nothing is refused (deleting is its own action)");
  PASS_EQUAL([[saved messages] objectAtIndex: 1], @"Time for bed", "a refused change leaves the message");

  /* --- order --- */
  [saved moveMessageAtIndex: 2 toIndex: 0];
  want = [NSArray arrayWithObjects: @"The taxi is here", @"Dinner is ready", @"Time for bed", nil];
  PASS_EQUAL([saved messages], want, "the last moves to the top");
  [saved moveMessageAtIndex: 0 toIndex: 2];
  want = [NSArray arrayWithObjects: @"Dinner is ready", @"Time for bed", @"The taxi is here", nil];
  PASS_EQUAL([saved messages], want, "and back to the end");
  i = changes;
  [saved moveMessageAtIndex: 1 toIndex: 1];
  PASS(changes == i, "a move to where it is changes nothing");
  PASS_EXCEPTION([saved moveMessageAtIndex: 7 toIndex: 0], NSRangeException, "a move of what is not there is a programming error");

  /* --- removing --- */
  [saved removeMessageAtIndex: 0];
  again = [[[FLSavedMessages alloc] initWithDefaults: defaults] autorelease];
  want = [NSArray arrayWithObjects: @"Time for bed", @"The taxi is here", nil];
  PASS_EQUAL([again messages], want, "removed, order and edits are all kept");

  /* --- one line for a menu --- */
  PASS_EQUAL([FLSavedMessages menuTitleForMessage: @"Short"], @"Short", "a short message is its own title");
  PASS([[FLSavedMessages menuTitleForMessage: longText] length] <= 60, "a long one is cut");
  PASS_EQUAL([FLSavedMessages menuTitleForMessage: @"two\nlines"], @"two lines", "line breaks become blanks");

  /* --- defaults somebody else wrote into --- */
  [defaults setObject: @"not a list" forKey: @"SavedMessages"];
  PASS([[[[[FLSavedMessages alloc] initWithDefaults: defaults] autorelease] messages] count] == 0,
       "a stored value that is no list of texts gives an empty list");

  [[NSNotificationCenter defaultCenter] removeObserver: counter];
  [defaults removeObjectForKey: @"SavedMessages"];
  [defaults synchronize];
  [pool release];
  return 0;
}
