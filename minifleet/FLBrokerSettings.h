/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>

extern NSString * const FLBrokerSettingsErrorDomain;

/**
 * How to reach the MQTT broker: the content of the settings file
 * (~/Library/ApplicationSupport/Fleet/mqtt.conf, "key=value" lines as in
 * minitv's mqtt.conf: host, port, user, password, tls, cafile).
 */
@interface FLBrokerSettings : NSObject <NSCopying>
{
  NSString *_host;
  NSInteger _port;
  NSString *_user;
  NSString *_password;
  BOOL _usesTLS;
  NSString *_CAFile;
}

+ (NSString *)defaultPath;
+ (FLBrokerSettings *)settingsWithString: (NSString *)text error: (NSError **)error;
+ (FLBrokerSettings *)settingsWithContentsOfFile: (NSString *)path error: (NSError **)error;

/** Whether host names this computer or a private network (the only place where no TLS is accepted). */
+ (BOOL)isLocalHost: (NSString *)host;

- (NSString *)host;
- (void)setHost: (NSString *)host;
- (NSInteger)port;
- (void)setPort: (NSInteger)port;
- (NSString *)user;
- (void)setUser: (NSString *)user;
- (NSString *)password;
- (void)setPassword: (NSString *)password;
- (BOOL)usesTLS;
- (void)setUsesTLS: (BOOL)flag;
- (NSString *)CAFile;
- (void)setCAFile: (NSString *)path;

/** nil if a connection can be tried with these settings, else what is wrong (for the user). */
- (NSString *)validationProblem;
- (NSString *)stringRepresentation;
/** Writes the file with mode 0600 from its first byte on. */
- (BOOL)writeToFile: (NSString *)path error: (NSError **)error;

@end
