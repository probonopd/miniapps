/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLCall.h"
#import <GNUstepBase/GNUstep.h>
#include <stdlib.h>

/* minicall's DEVICE_NO_ANSWER_MS and CONNECT_MS: a device answers by itself within seconds. */
static const NSTimeInterval FLCallAnswerSeconds = 15.0;
static const NSTimeInterval FLCallConnectSeconds = 15.0;
/* minicall's Signaling.BABYPHONE_NOT_ALLOWED. */
static NSString * const FLCallBabyphoneNotAllowed = @"babyphone not allowed";

@implementation FLCall

/* Part of two topics, so only what minicall accepts there ([A-Za-z0-9_-]{1,64}). */
+ (NSString *)newIdentifier
{
  static const char letters[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
  NSMutableString *identifier = [[NSMutableString alloc] initWithCapacity: 20];
  int i;

  for (i = 0; i < 20; i++)
    {
      [identifier appendFormat: @"%c", letters[arc4random_uniform((uint32_t)(sizeof(letters) - 1))]];
    }
  return identifier;
}

- (id)initWithCallTopic: (NSString *)callTopic
               peerName: (NSString *)peerName
                ownName: (NSString *)ownName
               ownTopic: (NSString *)ownTopic
              babyphone: (BOOL)babyphone
{
  self = [super init];
  if (self != nil)
    {
      _callTopic = [callTopic copy];
      _peerName = [peerName copy];
      _ownName = [ownName copy];
      _ownTopic = [ownTopic copy];
      _babyphone = babyphone;
      _identifier = [FLCall newIdentifier];
      _screen = @"1280x720";
      _answerTimeout = FLCallAnswerSeconds;
      _connectTimeout = FLCallConnectSeconds;
    }
  return self;
}

- (void)dealloc
{
  [NSObject cancelPreviousPerformRequestsWithTarget: self];
  RELEASE(_callTopic);
  RELEASE(_peerName);
  RELEASE(_ownName);
  RELEASE(_ownTopic);
  RELEASE(_identifier);
  RELEASE(_screen);
  RELEASE(_problem);
  RELEASE(_remoteScreen);
  [super dealloc];
}

- (void)setEngine: (id <FLCallEngine>)engine
{
  _engine = engine;
}

- (void)setSigner: (id <FLCallSigner>)signer
{
  _signer = signer;
}

- (void)setPublisher: (id <FLCallPublisher>)publisher
{
  _publisher = publisher;
}

- (void)setDelegate: (id <FLCallDelegate>)delegate
{
  _delegate = delegate;
}

- (void)setScreen: (NSString *)screen
{
  ASSIGNCOPY(_screen, screen);
}

- (void)setAnswerTimeout: (NSTimeInterval)answer connectTimeout: (NSTimeInterval)connect
{
  _answerTimeout = answer;
  _connectTimeout = connect;
}

- (NSString *)identifier
{
  return _identifier;
}

- (NSString *)callTopic
{
  return _callTopic;
}

- (NSString *)peerName
{
  return _peerName;
}

- (BOOL)isBabyphone
{
  return _babyphone;
}

- (BOOL)isPending
{
  return _state >= FLCallStatePreparing && _state <= FLCallStateConnecting;
}

- (BOOL)wasConnected
{
  return _wasConnected;
}

- (FLCallState)state
{
  return _state;
}

- (NSString *)problem
{
  return _problem;
}

- (NSString *)remoteScreen
{
  return _remoteScreen;
}

- (void)setState: (FLCallState)state
{
  _state = state;
  if (state == FLCallStateConnected)
    {
      _wasConnected = YES;
    }
  [_delegate callDidChange: self];
}

- (void)cancelTimeouts
{
  [NSObject cancelPreviousPerformRequestsWithTarget: self selector: @selector(noOffer) object: nil];
  [NSObject cancelPreviousPerformRequestsWithTarget: self selector: @selector(noAnswer) object: nil];
  [NSObject cancelPreviousPerformRequestsWithTarget: self selector: @selector(noConnection) object: nil];
}

/* tellDevice: NO when the device never got the offer or has itself ended the call. */
- (void)endWithProblem: (NSString *)problem tellDevice: (BOOL)tellDevice
{
  if (_state == FLCallStateEnded)
    {
      return;
    }
  [self cancelTimeouts];
  if (_state != FLCallStateIdle)
    {
      [_engine sendCommand: @"webrtc_close" parameters: nil];
    }
  if (tellDevice && _state > FLCallStatePreparing)
    {
      [_publisher publish: [FLCommand endCallWithID: _identifier callTopic: _callTopic] problem: NULL];
    }
  ASSIGNCOPY(_problem, problem);
  if (problem != nil)
    {
      /* The window is gone once closed; the log is where a failed call can be looked up later. */
      NSLog(@"call with %@ ended: %@", _peerName, problem);
    }
  [self setState: FLCallStateEnded];
}

- (void)start
{
  if (_state != FLCallStateIdle)
    {
      return;
    }
  [self setState: FLCallStatePreparing];
  [_engine sendCommand: @"webrtc_offer" parameters: nil];
  /* The engine finds this computer's addresses first; one that never finishes must not leave the call standing. */
  [self performSelector: @selector(noOffer) withObject: nil afterDelay: _answerTimeout];
}

- (void)hangUp
{
  [self endWithProblem: nil tellDevice: YES];
}

- (void)noOffer
{
  [self endWithProblem: _(@"The call engine did not get ready: it could not find this computer's network addresses in time.")
            tellDevice: NO];
}

- (void)noAnswer
{
  [self endWithProblem: [NSString stringWithFormat:
    _(@"%@ does not answer: off, without network, or minicall does not run there."), _peerName]
            tellDevice: YES];
}

- (NSString *)noConnectionProblem
{
  return [NSString stringWithFormat:
    _(@"%@ answered, but no connection came about. This computer and the device are probably on different networks that do not let them reach each other."),
    _peerName];
}

/* Why it is a failure when the other side ends the call now, or nil when it is an ordinary end. The device
   waits for the connection as long as this computer does and started earlier, so it usually gives up first. */
- (NSString *)problemIfClosedNow
{
  if (_wasConnected || _state == FLCallStateIdle || _state == FLCallStateEnded)
    {
      return nil;
    }
  if (_state == FLCallStateConnecting)
    {
      return [self noConnectionProblem];
    }
  return [NSString stringWithFormat: _(@"%@ ended the call before it was connected."), _peerName];
}

- (void)noConnection
{
  [self endWithProblem: [self noConnectionProblem] tellDevice: YES];
}

- (void)sendOffer: (NSString *)sdp
{
  NSMutableDictionary *offer = [NSMutableDictionary dictionary];
  NSDictionary *request = offer;
  NSString *problem = nil;

  [offer setObject: _identifier forKey: @"id"];
  [offer setObject: _ownName forKey: @"name"];
  [offer setObject: _ownTopic forKey: @"from"];
  [offer setObject: @"offer" forKey: @"type"];
  [offer setObject: sdp forKey: @"sdp"];
  [offer setObject: _screen forKey: @"screen"];
  if (_babyphone)
    {
      NSData *data;
      NSDictionary *signedOffer;

      [offer setObject: [NSNumber numberWithBool: YES] forKey: @"babyphone"];
      data = [NSJSONSerialization dataWithJSONObject: offer options: 0 error: NULL];
      /* Signed as a whole, the DTLS fingerprint in the SDP included: only this computer can complete the
         connection. The id once more outside: only so that a device that refuses can say so. */
      signedOffer = [_signer signedRequestWithOffer: AUTORELEASE([[NSString alloc] initWithData: data
                                                                                    encoding: NSUTF8StringEncoding])
                                           forTopic: _callTopic
                                            problem: &problem];
      if (signedOffer == nil)
        {
          [self endWithProblem: [NSString stringWithFormat: _(@"The babyphone request could not be signed: %@"),
                                          problem != nil ? problem : (NSString *)@"?"]
                    tellDevice: NO];
          return;
        }
      request = [NSDictionary dictionaryWithObjectsAndKeys: signedOffer, @"signed", _identifier, @"id", nil];
    }
  if (![_publisher publish: [FLCommand callOffer: request toCallTopic: _callTopic] problem: &problem])
    {
      [self endWithProblem: problem != nil ? problem : _(@"Not connected to the broker.") tellDevice: NO];
      return;
    }
  [self setState: FLCallStateCalling];
  [self performSelector: @selector(noAnswer) withObject: nil afterDelay: _answerTimeout];
}

- (void)handleEngineEvent: (NSDictionary *)event
{
  NSString *type = [event objectForKey: @"type"];

  if (![[event objectForKey: @"class"] isEqual: @"webrtc"] || ![type isKindOfClass: [NSString class]])
    {
      return;
    }
  if ([type isEqualToString: @"OFFER"] && _state == FLCallStatePreparing)
    {
      NSString *sdp = [event objectForKey: @"sdp"];

      if (![sdp isKindOfClass: [NSString class]] || [sdp length] == 0)
        {
          [self endWithProblem: _(@"The call engine made no offer.") tellDevice: NO];
          return;
        }
      [self cancelTimeouts];
      [self sendOffer: sdp];
    }
  else if ([type isEqualToString: @"ESTABLISHED"] && _state == FLCallStateConnecting)
    {
      [self cancelTimeouts];
      [self setState: FLCallStateConnected];
    }
  else if ([type isEqualToString: @"CLOSED"] && _state != FLCallStateIdle && _state != FLCallStateEnded)
    {
      NSString *why = [event objectForKey: @"param"];

      NSString *problem = [self problemIfClosedNow];

      if ([why isKindOfClass: [NSString class]] && ![why isEqualToString: @"closed"])
        {
          /* The engine's error text means nothing to the user: it goes to the log only. */
          NSLog(@"call engine: %@", why);
          if (_state == FLCallStatePreparing)
            {
              problem = _(@"This computer could not reach the internet to find its network address. Check its network connection.");
            }
          else if (_wasConnected)
            {
              problem = [NSString stringWithFormat: _(@"The connection to %@ was lost."), _peerName];
            }
          else
            {
              problem = [NSString stringWithFormat:
                _(@"No connection to %@ came about. Check that this computer and the device are online and can reach each other."),
                _peerName];
            }
        }
      [self endWithProblem: problem tellDevice: YES];
    }
}

- (void)engineDidExitWithProblem: (NSString *)problem
{
  if (_state == FLCallStateIdle || _state == FLCallStateEnded)
    {
      return;
    }
  /* The engine is gone: no command for it any more. */
  _engine = nil;
  [self endWithProblem: problem != nil ? problem : _(@"The call engine stopped.") tellDevice: YES];
}

- (void)refusedBecause: (NSString *)why
{
  NSString *problem;

  if ([why isEqualToString: FLCallBabyphoneNotAllowed])
    {
      problem = [NSString stringWithFormat:
        _(@"%@ does not allow this computer as a babyphone. Its minicall.conf lacks the babyphone-key= line for this computer (Device > Set Up Calls...)."),
        _peerName];
    }
  else if ([[why lowercaseString] rangeOfString: @"busy"].location != NSNotFound)
    {
      problem = [NSString stringWithFormat: _(@"%@ is busy right now."), _peerName];
    }
  else if ([why isEqualToString: @"not accepted"])
    {
      problem = [NSString stringWithFormat:
        _(@"%@ does not accept calls from this computer. Its minicall.conf lacks the contact= line for this computer (Device > Set Up Calls...)."),
        _peerName];
    }
  else
    {
      problem = [NSString stringWithFormat: _(@"%@ did not accept: %@"), _peerName, why];
    }
  [self endWithProblem: problem tellDevice: NO];
}

- (BOOL)handleMessage: (FLMessage *)message
{
  NSString *topic = [message topic];

  if ([topic isEqualToString: [NSString stringWithFormat: @"%@/answer/%@", _callTopic, _identifier]])
    {
      NSDictionary *answer = [message JSONDictionary];
      id error = [answer objectForKey: @"error"];
      id sdp = [answer objectForKey: @"sdp"];
      id screen = [answer objectForKey: @"screen"];

      /* MQTT may deliver twice: only the first answer counts. */
      if (_state != FLCallStateCalling)
        {
          return YES;
        }
      if ([error isKindOfClass: [NSString class]])
        {
          [self refusedBecause: error];
        }
      else if ([sdp isKindOfClass: [NSString class]] && [sdp length] > 0)
        {
          if ([screen isKindOfClass: [NSString class]] && [screen length] > 0)
            {
              ASSIGNCOPY(_remoteScreen, screen);
            }
          [self cancelTimeouts];
          [_engine sendCommand: @"webrtc_remote"
                    parameters: [NSDictionary dictionaryWithObjectsAndKeys: @"answer", @"type", sdp, @"sdp", nil]];
          [self setState: FLCallStateConnecting];
          [self performSelector: @selector(noConnection) withObject: nil afterDelay: _connectTimeout];
        }
      else
        {
          [self endWithProblem: [NSString stringWithFormat: _(@"%@ sent an answer that cannot be read."), _peerName]
                    tellDevice: YES];
        }
      return YES;
    }
  if ([topic isEqualToString: [NSString stringWithFormat: @"%@/bye/%@", _callTopic, _identifier]])
    {
      /* Our own hang-up comes back from the broker too; then the call has ended already. */
      [self endWithProblem: [self problemIfClosedNow] tellDevice: NO];
      return YES;
    }
  return NO;
}

@end
