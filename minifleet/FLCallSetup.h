/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>
#import "FLCall.h"

/**
 * What this computer is to the devices it calls: a name and a topic for their contact= line, and a key for
 * their babyphone-key= line. The key is minicall's (made and used by the minitunnel program, as on a phone);
 * its private half stays in a file only the user can read.
 */
@interface FLCallSetup : NSObject <FLCallSigner>
{
  NSString *_directory;
  NSString *_signerPath;
  NSString *_name;
  NSString *_topic;
}

/** From the user defaults (FLCallName, FLCallTopic), else made from the host name. */
+ (FLCallSetup *)sharedSetup;
/** A name or a topic with only what minicall takes in a contact line and a topic. */
+ (NSString *)nameFromHostName: (NSString *)host;
+ (NSString *)topicForName: (NSString *)name;

- (id)initWithDirectory: (NSString *)directory signerPath: (NSString *)signerPath name: (NSString *)name topic: (NSString *)topic;
- (NSString *)name;
- (NSString *)topic;
/** The minitunnel program this setup signs with: the one inside the application. */
- (NSString *)signerPath;
/** Where the call engine's sockets and files are; made on demand, for the user only. */
- (NSString *)directoryWithProblem: (NSString **)problem;
/** The public half of the key, made at the first call. */
- (NSString *)publicKeyWithProblem: (NSString **)problem;
/** The two lines for a device's minicall.conf (or minicall-add.conf), one per line. */
- (NSString *)linesForDeviceWithProblem: (NSString **)problem;

@end
