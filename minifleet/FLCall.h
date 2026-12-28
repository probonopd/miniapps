/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>
#import "FLCommand.h"
#import "FLMessage.h"

typedef enum {
  FLCallStateIdle = 0,
  FLCallStatePreparing,    /* the call engine makes the offer */
  FLCallStateCalling,      /* the offer is with the device */
  FLCallStateConnecting,   /* answered; picture and sound find their way */
  FLCallStateConnected,
  FLCallStateEnded
} FLCallState;

@class FLCall;

/** The call engine (minicall's helper): takes the commands of its ctrl_stdio module. */
@protocol FLCallEngine <NSObject>
- (void)sendCommand: (NSString *)name parameters: (NSDictionary *)parameters;
@end

/** Signs a babyphone request as minicall does; nil with the reason when it cannot. */
@protocol FLCallSigner <NSObject>
- (NSDictionary *)signedRequestWithOffer: (NSString *)offer forTopic: (NSString *)topic problem: (NSString **)problem;
@end

@protocol FLCallPublisher <NSObject>
- (BOOL)publish: (FLCommand *)command problem: (NSString **)problem;
@end

@protocol FLCallDelegate <NSObject>
- (void)callDidChange: (FLCall *)call;
@end

/**
 * One call from this computer to a device's call app, as minicall makes it between two devices
 * (minicall/java/org/minicall/Signaling.java): the offer goes to <call topic>/offer, the answer and the
 * hang-up come back below <call topic>/answer/ID and <call topic>/bye/ID. A babyphone is the same call with
 * a signed offer; the device then answers unseen and plays nothing.
 */
@interface FLCall : NSObject
{
  NSString *_callTopic;
  NSString *_peerName;
  NSString *_ownName;
  NSString *_ownTopic;
  NSString *_identifier;
  NSString *_screen;
  NSString *_problem;
  NSString *_remoteScreen;
  BOOL _babyphone;
  FLCallState _state;
  BOOL _wasConnected;
  NSTimeInterval _answerTimeout;
  NSTimeInterval _connectTimeout;
  id <FLCallEngine> _engine;
  id <FLCallSigner> _signer;
  id <FLCallPublisher> _publisher;
  id <FLCallDelegate> _delegate;
}

- (id)initWithCallTopic: (NSString *)callTopic
               peerName: (NSString *)peerName
                ownName: (NSString *)ownName
               ownTopic: (NSString *)ownTopic
              babyphone: (BOOL)babyphone;

/* None of these is retained: their owner outlives the call. */
- (void)setEngine: (id <FLCallEngine>)engine;
- (void)setSigner: (id <FLCallSigner>)signer;
- (void)setPublisher: (id <FLCallPublisher>)publisher;
- (void)setDelegate: (id <FLCallDelegate>)delegate;

/** The shape of the picture wanted from the device ("1280x720"): it cuts its camera to it. */
- (void)setScreen: (NSString *)screen;
/** minicall's own limits by default (15 s each); shorter in tests. */
- (void)setAnswerTimeout: (NSTimeInterval)answer connectTimeout: (NSTimeInterval)connect;

- (NSString *)identifier;
- (NSString *)callTopic;
- (NSString *)peerName;
- (BOOL)isBabyphone;
/** Under way, but not yet connected. */
- (BOOL)isPending;
/** Whether the two ends ever reached each other. */
- (BOOL)wasConnected;
- (FLCallState)state;
/** Why the call ended when nobody hung up, in words for the user; nil otherwise. */
- (NSString *)problem;
/** The device's screen shape from its answer ("960x480"), nil before or when it sends none. */
- (NSString *)remoteScreen;

- (void)start;
- (void)hangUp;
/** An event object of the engine (class "webrtc"). */
- (void)handleEngineEvent: (NSDictionary *)event;
/** The engine is gone (it crashed or could not start). */
- (void)engineDidExitWithProblem: (NSString *)problem;
/** Any message from the broker; YES when it belonged to this call. */
- (BOOL)handleMessage: (FLMessage *)message;

@end
