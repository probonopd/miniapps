/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>
#import "FLMessageOptions.h"

/** Posted by a list after every change to it. */
extern NSString * const FLSavedMessagesDidChangeNotification;

/** The longest message a TV speaks (cmd/say); a saved message can always be both shown and spoken. */
extern const NSUInteger FLSavedMessageMaxLength;

/**
 * The texts the user keeps for sending again, each with how it is to be presented: one ordered list for
 * the whole app, stored in the user defaults with every change.
 */
@interface FLSavedMessages : NSObject
{
  NSUserDefaults *_defaults;
  NSMutableArray *_messages;
  NSMutableArray *_options;   /* one FLMessageOptions per message */
}

/** The app's list, in the standard user defaults. */
+ (FLSavedMessages *)sharedMessages;
/** The message as one line that fits a menu. */
+ (NSString *)menuTitleForMessage: (NSString *)message;

- (id)initWithDefaults: (NSUserDefaults *)defaults;
- (NSArray *)messages;
/** Appends the message without the blanks around it. Refused when empty, too long or already in the list. */
- (BOOL)addMessage: (NSString *)message problem: (NSString **)problem;
/** The options are copied; nil is none. Options the device would refuse are refused here. */
- (BOOL)addMessage: (NSString *)message options: (FLMessageOptions *)options problem: (NSString **)problem;
/** A copy; never nil. */
- (FLMessageOptions *)optionsAtIndex: (NSUInteger)index;
- (BOOL)setOptions: (FLMessageOptions *)options atIndex: (NSUInteger)index problem: (NSString **)problem;
- (BOOL)replaceMessageAtIndex: (NSUInteger)index withMessage: (NSString *)message problem: (NSString **)problem;
- (void)removeMessageAtIndex: (NSUInteger)index;
/** `to` is the index the message has afterwards. */
- (void)moveMessageAtIndex: (NSUInteger)from toIndex: (NSUInteger)to;

@end
