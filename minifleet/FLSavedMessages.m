/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLSavedMessages.h"
#import <GNUstepBase/GNUstep.h>

NSString * const FLSavedMessagesDidChangeNotification = @"FLSavedMessagesDidChangeNotification";
const NSUInteger FLSavedMessageMaxLength = 1000;

static NSString * const FLSavedMessagesKey = @"SavedMessages";
static const NSUInteger FLMenuTitleLength = 60;

@implementation FLSavedMessages

+ (FLSavedMessages *)sharedMessages
{
  static FLSavedMessages *shared = nil;

  if (shared == nil)
    {
      shared = [[FLSavedMessages alloc] initWithDefaults: [NSUserDefaults standardUserDefaults]];
    }
  return shared;
}

+ (NSString *)menuTitleForMessage: (NSString *)message
{
  NSString *line = [[message componentsSeparatedByCharactersInSet: [NSCharacterSet newlineCharacterSet]]
                     componentsJoinedByString: @" "];

  if ([line length] > FLMenuTitleLength)
    {
      line = [[line substringToIndex: FLMenuTitleLength - 3] stringByAppendingString: @"..."];
    }
  return line;
}

- (id)initWithDefaults: (NSUserDefaults *)defaults
{
  self = [super init];
  if (self != nil)
    {
      id stored = [defaults objectForKey: FLSavedMessagesKey];
      NSUInteger i;

      ASSIGN(_defaults, defaults);
      _messages = [NSMutableArray new];
      _options = [NSMutableArray new];
      /* Defaults can be written by hand: only what is a text, alone or with its options, is taken. */
      if ([stored isKindOfClass: [NSArray class]])
        {
          for (i = 0; i < [stored count]; i++)
            {
              id entry = [stored objectAtIndex: i];
              id text = [entry isKindOfClass: [NSDictionary class]] ? [entry objectForKey: @"text"] : entry;

              if ([text isKindOfClass: [NSString class]])
                {
                  [_messages addObject: text];
                  [_options addObject: [FLMessageOptions optionsWithDictionary:
                    [entry isKindOfClass: [NSDictionary class]] ? entry : nil]];
                }
            }
        }
    }
  return self;
}

- (void)dealloc
{
  RELEASE(_defaults);
  RELEASE(_messages);
  RELEASE(_options);
  [super dealloc];
}

- (NSArray *)messages
{
  return AUTORELEASE([_messages copy]);
}

- (void)didChange
{
  NSMutableArray *stored = [NSMutableArray array];
  NSUInteger i;

  /* A message without options is stored as the bare text, one with them as the text among them. */
  for (i = 0; i < [_messages count]; i++)
    {
      NSMutableDictionary *entry = [NSMutableDictionary dictionaryWithDictionary: [[_options objectAtIndex: i] dictionary]];

      if ([entry count] == 0)
        {
          [stored addObject: [_messages objectAtIndex: i]];
        }
      else
        {
          [entry setObject: [_messages objectAtIndex: i] forKey: @"text"];
          [stored addObject: entry];
        }
    }
  [_defaults setObject: stored forKey: FLSavedMessagesKey];
  /* At once: the list must survive the app being killed, not only being quit. */
  [_defaults synchronize];
  [[NSNotificationCenter defaultCenter] postNotificationName: FLSavedMessagesDidChangeNotification object: self];
}

/* The message as it is stored, or nil with the reason why it cannot be. `own` is the index of the message
   being replaced, which may keep its text. */
- (NSString *)acceptableMessage: (NSString *)message replacing: (NSUInteger)own problem: (NSString **)problem
{
  NSString *text = [message stringByTrimmingCharactersInSet: [NSCharacterSet whitespaceAndNewlineCharacterSet]];
  NSString *trouble = nil;
  NSUInteger index;

  if ([text length] == 0)
    {
      trouble = _(@"Enter a message to save.");
    }
  else if ([text length] > FLSavedMessageMaxLength)
    {
      trouble = [NSString stringWithFormat: _(@"A saved message can have %d characters at most."),
                          (int)FLSavedMessageMaxLength];
    }
  else if ((index = [_messages indexOfObject: text]) != NSNotFound && index != own)
    {
      trouble = _(@"This message is saved already.");
    }
  if (trouble != nil)
    {
      if (problem != NULL)
        {
          *problem = trouble;
        }
      return nil;
    }
  return text;
}

- (BOOL)addMessage: (NSString *)message problem: (NSString **)problem
{
  return [self addMessage: message options: nil problem: problem];
}

- (BOOL)addMessage: (NSString *)message options: (FLMessageOptions *)options problem: (NSString **)problem
{
  NSString *text = [self acceptableMessage: message replacing: NSNotFound problem: problem];

  if (text == nil)
    {
      return NO;
    }
  if ([options validationProblem] != nil)
    {
      if (problem != NULL)
        {
          *problem = [options validationProblem];
        }
      return NO;
    }
  [_messages addObject: text];
  [_options addObject: options != nil ? AUTORELEASE([options copy]) : [FLMessageOptions options]];
  [self didChange];
  return YES;
}

- (FLMessageOptions *)optionsAtIndex: (NSUInteger)index
{
  return AUTORELEASE([[_options objectAtIndex: index] copy]);
}

- (BOOL)setOptions: (FLMessageOptions *)options atIndex: (NSUInteger)index problem: (NSString **)problem
{
  FLMessageOptions *copy = options != nil ? AUTORELEASE([options copy]) : [FLMessageOptions options];

  if ([copy validationProblem] != nil)
    {
      if (problem != NULL)
        {
          *problem = [copy validationProblem];
        }
      return NO;
    }
  if (![[_options objectAtIndex: index] isEqual: copy])
    {
      [_options replaceObjectAtIndex: index withObject: copy];
      [self didChange];
    }
  return YES;
}

- (BOOL)replaceMessageAtIndex: (NSUInteger)index withMessage: (NSString *)message problem: (NSString **)problem
{
  NSString *text = [self acceptableMessage: message replacing: index problem: problem];

  if (text == nil)
    {
      return NO;
    }
  if (![[_messages objectAtIndex: index] isEqualToString: text])
    {
      [_messages replaceObjectAtIndex: index withObject: text];
      [self didChange];
    }
  return YES;
}

- (void)removeMessageAtIndex: (NSUInteger)index
{
  [_messages removeObjectAtIndex: index];
  [_options removeObjectAtIndex: index];
  [self didChange];
}

- (void)moveMessageAtIndex: (NSUInteger)from toIndex: (NSUInteger)to
{
  NSString *message = RETAIN([_messages objectAtIndex: from]);
  FLMessageOptions *options = RETAIN([_options objectAtIndex: from]);

  if (from != to)
    {
      [_messages removeObjectAtIndex: from];
      [_options removeObjectAtIndex: from];
      [_messages insertObject: message atIndex: to];
      [_options insertObject: options atIndex: to];
      [self didChange];
    }
  RELEASE(message);
  RELEASE(options);
}

@end
