/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>

typedef enum {
  FLLoginStepPending = 0,
  FLLoginStepRunning,
  FLLoginStepDone,
  FLLoginStepFailed,
  FLLoginStepSkipped
} FLLoginStepState;

typedef enum {
  FLLoginOutcomeNone = 0,        /* not started, or still running */
  FLLoginOutcomeDone,            /* all of it; with a test: every check passed and nothing was changed */
  FLLoginOutcomeUnchanged,       /* failed, the device uses the old login */
  FLLoginOutcomeChangedPartly,   /* the device uses the new login, a later step failed */
  FLLoginOutcomeDeviceSilent,    /* the command cannot tell: the device has the old or the new login and did not answer */
  FLLoginOutcomeRefused,         /* the command did not take the input */
  FLLoginOutcomeStopped,         /* ended by -cancel before the device took the new login into use */
  FLLoginOutcomeUnknown          /* the command ended without saying how, or said what is not understood */
} FLLoginOutcome;

/* What -cancel does at the moment: the sheet says it in words before the user presses the button. */
typedef enum {
  FLLoginCancelNothingRunning = 0,
  FLLoginCancelBeforeDevice,     /* stops; the device has not been asked to do anything yet */
  FLLoginCancelDuringTrial,      /* stops; the device keeps the old login, an unconfirmed trial ends by itself */
  FLLoginCancelRefused,          /* the device is taking the new login into use: stopping would lose which one it has */
  FLLoginCancelStopping          /* already asked to stop */
} FLLoginCancelEffect;

@interface FLLoginStep : NSObject
{
  NSString *_identifier;
  NSString *_detail;
  FLLoginStepState _state;
}
- (NSString *)identifier;
- (FLLoginStepState)state;
/** What the command said about the step, in English as it came; empty when it said nothing. */
- (NSString *)detail;
@end

@class FLLoginChange;

@protocol FLLoginChangeDelegate <NSObject>
/** A step changed. */
- (void)loginChangeDidProgress: (FLLoginChange *)change;
/** The command ended; -outcome and -resultText say how. */
- (void)loginChangeDidFinish: (FLLoginChange *)change;
@end

/**
 * One run of `minitunnel NAME set-login [--test-only]` (minitunnel/LOGIN-CONTRACT.md): the command changes the
 * MQTT login of a device, this class starts it, hands it the login on its standard input and reads what it
 * reports. Nothing here talks to a broker or a device, and nothing here decides whether a change is safe.
 */
@interface FLLoginChange : NSObject
{
  NSString *_tool;
  NSString *_name;
  NSDictionary *_login;
  NSMutableArray *_steps;
  NSTask *_task;
  NSFileHandle *_output;
  NSFileHandle *_errors;
  NSMutableData *_pending;
  NSMutableData *_errorText;
  NSArray *_modes;
  NSString *_resultWord;
  NSString *_resultText;
  NSString *_notUnderstood;
  id <FLLoginChangeDelegate> _delegate;
  FLLoginOutcome _outcome;
  BOOL _testOnly;
  BOOL _cancelled;
  BOOL _outputEnded;
  BOOL _errorsEnded;
}

/** The steps of the contract, in its order. */
+ (NSArray *)stepIdentifiers;

/**
 * The devices minitunnel knows on this computer by the topic each is at (topic -> name), from what
 * `minitunnel list` prints. Devices whose file it cannot read are left out.
 */
+ (NSDictionary *)namesByTopicInList: (NSString *)list;
/** Runs `minitunnel list`; nil and the reason when that fails. */
+ (NSDictionary *)namesByTopicWithTool: (NSString *)tool problem: (NSString **)problem;

/**
 * What the user typed as server: a host name or address, optionally with a scheme (mqtt, mqtts, tcp, ssl, tls)
 * and a port. Returns the host, nil when there is none in it; `port` and `tls` are set only when the text
 * says them (nil when not).
 */
+ (NSString *)hostInServerText: (NSString *)text port: (NSNumber **)port tls: (NSNumber **)tls;
/** The object the command reads, nil and the reason when a value cannot be right. */
+ (NSDictionary *)loginWithServer: (NSString *)server
                             port: (NSNumber *)port
                              tls: (BOOL)tls
                             user: (NSString *)user
                         password: (NSString *)password
                       passphrase: (NSString *)passphrase
                          problem: (NSString **)problem;

- (id)initWithTool: (NSString *)tool name: (NSString *)name login: (NSDictionary *)login testOnly: (BOOL)testOnly;
- (void)setDelegate: (id <FLLoginChangeDelegate>)delegate;
- (void)setRunLoopModes: (NSArray *)modes;

- (BOOL)startWithProblem: (NSString **)problem;
- (BOOL)isRunning;
- (BOOL)isTestOnly;
/** FLLoginStep objects, one per step of the contract. */
- (NSArray *)steps;
- (FLLoginStep *)stepWithIdentifier: (NSString *)identifier;

- (FLLoginCancelEffect)cancelEffect;
/**
 * Asks the command to stop when that loses nothing (see FLLoginCancelEffect); NO when it was not asked.
 * The command still ends by itself: wait for -loginChangeDidFinish:.
 */
- (BOOL)cancel;

- (FLLoginOutcome)outcome;
/** The command's own last words (English), or what it wrote as an error; empty when it gave none. */
- (NSString *)resultText;
/** YES when the device was asked to take the new login into use (the commit step began; skipped is not begun). */
- (BOOL)commitBegan;
/** YES when the commit step succeeded: the device uses the new login. */
- (BOOL)commitDone;

@end
