/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>
#import "Testing.h"
#import "FLCall.h"
#import "FLFleet.h"
#import "t_FLHelpers.h"

/* Engine, signer, publisher and delegate of a call in one: it records what the call asked of each. */
@interface Recorder : NSObject <FLCallEngine, FLCallSigner, FLCallPublisher, FLCallDelegate>
{
@public
  NSMutableArray *commands;
  NSMutableArray *parameters;
  NSMutableArray *published;
  NSMutableArray *states;
  NSString *signedOffer;
  NSString *signedTopic;
  BOOL refuseToSign;
  BOOL offline;
}
@end

@implementation Recorder

- (id)init
{
  self = [super init];
  commands = [NSMutableArray new];
  parameters = [NSMutableArray new];
  published = [NSMutableArray new];
  states = [NSMutableArray new];
  return self;
}

- (void)sendCommand: (NSString *)name parameters: (NSDictionary *)p
{
  [commands addObject: name];
  [parameters addObject: p != nil ? (id)p : (id)[NSNull null]];
}

- (NSDictionary *)signedRequestWithOffer: (NSString *)offer forTopic: (NSString *)topic problem: (NSString **)problem
{
  if (refuseToSign)
    {
      *problem = @"no key";
      return nil;
    }
  signedOffer = [offer copy];
  signedTopic = [topic copy];
  return [NSDictionary dictionaryWithObject: offer forKey: @"payload"];
}

- (BOOL)publish: (FLCommand *)command problem: (NSString **)problem
{
  if (offline)
    {
      return NO;
    }
  [published addObject: command];
  return YES;
}

- (void)callDidChange: (FLCall *)call
{
  [states addObject: [NSNumber numberWithInt: (int)[call state]]];
}

@end

static NSDictionary *
Sent(Recorder *r, NSUInteger i)
{
  return [NSJSONSerialization JSONObjectWithData: [[r->published objectAtIndex: i] payload] options: 0 error: NULL];
}

static NSDictionary *
Event(NSString *type, NSString *key, NSString *value)
{
  return [NSDictionary dictionaryWithObjectsAndKeys: @"webrtc", @"class", type, @"type", value, key, nil];
}

static FLCall *
NewCall(Recorder *r, BOOL babyphone)
{
  FLCall *call = [[[FLCall alloc] initWithCallTopic: @"tv/echo/call" peerName: @"Echo" ownName: @"Desk"
                                           ownTopic: @"fleet/desk" babyphone: babyphone] autorelease];

  [call setEngine: r];
  [call setSigner: r];
  [call setPublisher: r];
  [call setDelegate: r];
  return call;
}

static NSString *
Below(FLCall *call, NSString *what)
{
  return [NSString stringWithFormat: @"tv/echo/call/%@/%@", what, [call identifier]];
}

int
main(void)
{
  NSAutoreleasePool *pool = [NSAutoreleasePool new];
  Recorder *r = [[Recorder new] autorelease];
  FLCall *call = NewCall(r, NO);
  NSDictionary *o;
  FLFleet *fleet = [[FLFleet new] autorelease];

  UseEnglish();

  /* A video call that comes about. */
  PASS([[call identifier] length] == 20, "a call has an id that fits into a topic");
  [call start];
  PASS([call state] == FLCallStatePreparing, "starting asks the engine first");
  PASS_EQUAL([r->commands lastObject], @"webrtc_offer", "for an offer");
  PASS([r->published count] == 0, "nothing is published before the engine has made it");
  [call handleEngineEvent: Event(@"OFFER", @"sdp", @"v=0 offer")];
  PASS([call state] == FLCallStateCalling, "with the offer the device is called");
  PASS_EQUAL([[r->published objectAtIndex: 0] topic], @"tv/echo/call/offer", "at its call topic");
  PASS(![[r->published objectAtIndex: 0] isRetained], "never retained");
  o = Sent(r, 0);
  PASS_EQUAL([o objectForKey: @"id"], [call identifier], "the offer carries the id");
  PASS_EQUAL([o objectForKey: @"from"], @"fleet/desk", "this computer's topic, by which the device knows the contact");
  PASS_EQUAL([o objectForKey: @"name"], @"Desk", "its name");
  PASS_EQUAL([o objectForKey: @"type"], @"offer", "the type");
  PASS_EQUAL([o objectForKey: @"sdp"], @"v=0 offer", "the engine's offer");
  PASS_EQUAL([o objectForKey: @"screen"], @"1280x720", "and the shape of the picture wanted");
  PASS([o objectForKey: @"babyphone"] == nil && [o objectForKey: @"signed"] == nil, "a video call is not a babyphone request");

  PASS(![call handleMessage: Msg(@"tv/echo/call/answer/other", @"{\"type\":\"answer\",\"sdp\":\"x\"}", NO)],
       "an answer to another call is not ours");
  PASS([call state] == FLCallStateCalling, "and changes nothing");
  PASS([call handleMessage: Msg(Below(call, @"answer"), @"{\"type\":\"answer\",\"sdp\":\"v=0 answer\",\"screen\":\"960x480\"}", NO)],
       "the device's answer is ours");
  PASS([call state] == FLCallStateConnecting, "then the connection is made");
  PASS([call isPending] && ![call wasConnected], "until then the call is pending");
  PASS_EQUAL([r->commands lastObject], @"webrtc_remote", "the engine gets the answer");
  PASS_EQUAL([[r->parameters lastObject] objectForKey: @"sdp"], @"v=0 answer", "its SDP");
  PASS_EQUAL([[r->parameters lastObject] objectForKey: @"type"], @"answer", "as an answer");
  PASS_EQUAL([call remoteScreen], @"960x480", "the device's screen shape is kept");
  [call handleMessage: Msg(Below(call, @"answer"), @"{\"type\":\"answer\",\"sdp\":\"again\"}", NO)];
  PASS([r->commands count] == 2, "an answer delivered twice goes to the engine once");
  [call handleEngineEvent: Event(@"ESTABLISHED", nil, nil)];
  PASS([call state] == FLCallStateConnected, "established");
  [call hangUp];
  PASS([call state] == FLCallStateEnded && [call problem] == nil, "hanging up ends it without a problem");
  PASS_EQUAL([r->commands lastObject], @"webrtc_close", "the engine closes");
  PASS_EQUAL([[r->published lastObject] topic], Below(call, @"bye"), "and the device is told");
  [call hangUp];
  PASS([r->published count] == 2, "once");
  [fleet handleMessage: Msg(@"tv/echo/status", @"{\"state\":\"online\"}", YES)];
  [fleet handleMessage: Msg(@"tv/echo/call/status", @"{\"online\":true,\"name\":\"Echo\"}", YES)];
  PASS_EQUAL([[fleet deviceWithTopic: @"tv/echo"] reachableCallTopic], @"tv/echo/call", "a TV's call app is called at <topic>/call");
  [fleet handleMessage: Msg(@"phone/moto/status", @"{\"online\":true,\"name\":\"Moto\"}", YES)];
  PASS_EQUAL([[fleet deviceWithTopic: @"phone/moto"] reachableCallTopic], @"phone/moto", "a phone at its own topic");
  [fleet handleMessage: Msg(@"phone/moto/status", @"{\"online\":false,\"name\":\"Moto\"}", YES)];
  PASS([[fleet deviceWithTopic: @"phone/moto"] reachableCallTopic] == nil, "and not at all while it is offline");

  /* A babyphone: the same call, signed. */
  r = [[Recorder new] autorelease];
  call = NewCall(r, YES);
  [call start];
  [call handleEngineEvent: Event(@"OFFER", @"sdp", @"v=0 baby")];
  o = Sent(r, 0);
  PASS_EQUAL([o objectForKey: @"id"], [call identifier], "a babyphone request repeats the id outside the signature");
  PASS([[o objectForKey: @"signed"] isKindOfClass: [NSDictionary class]] && [o count] == 2, "and is otherwise only the signed request");
  PASS_EQUAL(r->signedTopic, @"tv/echo/call", "signed for the device it goes to");
  o = [NSJSONSerialization JSONObjectWithData: [r->signedOffer dataUsingEncoding: NSUTF8StringEncoding] options: 0 error: NULL];
  PASS_EQUAL([o objectForKey: @"babyphone"], [NSNumber numberWithBool: YES], "what is signed says babyphone");
  PASS_EQUAL([o objectForKey: @"sdp"], @"v=0 baby", "and holds the offer with its fingerprint");
  PASS_EQUAL([o objectForKey: @"from"], @"fleet/desk", "and the sender");
  [call handleMessage: Msg(Below(call, @"answer"), @"{\"error\":\"babyphone not allowed\"}", NO)];
  PASS([call state] == FLCallStateEnded, "a refusal ends the call");
  PASS([[call problem] rangeOfString: @"babyphone-key="].location != NSNotFound, "and says which line the device lacks");
  PASS([r->published count] == 1, "nothing to say bye to after a refusal");

  r = [[Recorder new] autorelease];
  r->refuseToSign = YES;
  call = NewCall(r, YES);
  [call start];
  [call handleEngineEvent: Event(@"OFFER", @"sdp", @"v=0")];
  PASS([call state] == FLCallStateEnded && [r->published count] == 0, "a request that cannot be signed is never sent unsigned");
  PASS([[call problem] rangeOfString: @"no key"].location != NSNotFound, "and the reason is shown");

  /* What can go wrong. */
  r = [[Recorder new] autorelease];
  call = NewCall(r, NO);
  [call start];
  [call handleEngineEvent: Event(@"OFFER", @"sdp", @"v=0")];
  [call handleMessage: Msg(Below(call, @"answer"), @"{\"type\":\"answer\",\"sdp\":\"a\"}", NO)];
  [call handleMessage: Msg(Below(call, @"bye"), @"{}", NO)];
  PASS([call problem] != nil && [[call problem] rangeOfString: @"no connection"].location != NSNotFound,
       "a device that gives up before the connection stands leaves a reason");

  r = [[Recorder new] autorelease];
  call = NewCall(r, NO);
  [call start];
  [call handleEngineEvent: Event(@"OFFER", @"sdp", @"v=0")];
  [call handleMessage: Msg(Below(call, @"answer"), @"{\"type\":\"answer\",\"sdp\":\"a\"}", NO)];
  [call handleEngineEvent: Event(@"CLOSED", @"param", @"closed")];
  PASS([call problem] != nil, "so does an engine closing before the connection stands");

  r = [[Recorder new] autorelease];
  call = NewCall(r, NO);
  [call start];
  [call handleEngineEvent: Event(@"CLOSED", @"param", @"Operation timed out [110]")];
  PASS([[call problem] rangeOfString: @"network address"].location != NSNotFound,
       "an engine failing before the offer is told in words, not with its error text");

  r = [[Recorder new] autorelease];
  call = NewCall(r, NO);
  [call start];
  [call handleEngineEvent: Event(@"OFFER", @"sdp", @"v=0")];
  [call handleMessage: Msg(Below(call, @"answer"), @"{\"error\":\"busy\"}", NO)];
  PASS_EQUAL([call problem], @"Echo is busy right now.", "busy");

  r = [[Recorder new] autorelease];
  call = NewCall(r, NO);
  [call start];
  [call handleEngineEvent: Event(@"OFFER", @"sdp", @"v=0")];
  [call handleMessage: Msg(Below(call, @"answer"), @"{\"error\":\"not accepted\"}", NO)];
  PASS([[call problem] rangeOfString: @"contact="].location != NSNotFound, "a stranger is told which line the device lacks");

  r = [[Recorder new] autorelease];
  r->offline = YES;
  call = NewCall(r, NO);
  [call start];
  [call handleEngineEvent: Event(@"OFFER", @"sdp", @"v=0")];
  PASS([call state] == FLCallStateEnded && [call problem] != nil, "without the broker the call ends at once");

  r = [[Recorder new] autorelease];
  call = NewCall(r, NO);
  [call setAnswerTimeout: 0.05 connectTimeout: 0.05];
  [call start];
  [call handleEngineEvent: Event(@"OFFER", @"sdp", @"v=0")];
  [[NSRunLoop currentRunLoop] runUntilDate: [NSDate dateWithTimeIntervalSinceNow: 0.3]];
  PASS([call state] == FLCallStateEnded, "a device that does not answer ends the call");
  PASS([[call problem] rangeOfString: @"does not answer"].location != NSNotFound, "with that reason");
  PASS_EQUAL([[r->published lastObject] topic], Below(call, @"bye"), "and a bye, in case the offer arrives late");

  r = [[Recorder new] autorelease];
  call = NewCall(r, NO);
  [call setAnswerTimeout: 0.05 connectTimeout: 0.05];
  [call start];
  [call handleEngineEvent: Event(@"OFFER", @"sdp", @"v=0")];
  [call handleMessage: Msg(Below(call, @"answer"), @"{\"type\":\"answer\",\"sdp\":\"a\"}", NO)];
  [[NSRunLoop currentRunLoop] runUntilDate: [NSDate dateWithTimeIntervalSinceNow: 0.3]];
  PASS([call state] == FLCallStateEnded && [[call problem] rangeOfString: @"no connection"].location != NSNotFound,
       "an answered call that does not connect ends instead of hanging");

  r = [[Recorder new] autorelease];
  call = NewCall(r, NO);
  [call setAnswerTimeout: 0.05 connectTimeout: 0.05];
  [call start];
  [call handleEngineEvent: Event(@"OFFER", @"sdp", @"v=0")];
  [call handleMessage: Msg(Below(call, @"answer"), @"{\"type\":\"answer\",\"sdp\":\"a\"}", NO)];
  [call handleEngineEvent: Event(@"ESTABLISHED", nil, nil)];
  [[NSRunLoop currentRunLoop] runUntilDate: [NSDate dateWithTimeIntervalSinceNow: 0.3]];
  PASS([call state] == FLCallStateConnected, "an established call is not ended by the timeouts");
  [call handleMessage: Msg(Below(call, @"bye"), @"{}", NO)];
  PASS([call state] == FLCallStateEnded && [call problem] == nil, "the device hanging up ends it");
  PASS([r->published count] == 1, "without a bye back");

  r = [[Recorder new] autorelease];
  call = NewCall(r, NO);
  [call setAnswerTimeout: 0.05 connectTimeout: 0.05];
  [call start];
  [[NSRunLoop currentRunLoop] runUntilDate: [NSDate dateWithTimeIntervalSinceNow: 0.3]];
  PASS([call state] == FLCallStateEnded && [[call problem] rangeOfString: @"did not get ready"].location != NSNotFound,
       "an engine that makes no offer ends the call instead of leaving it preparing");
  PASS([r->published count] == 0 && [[r->commands lastObject] isEqual: @"webrtc_close"], "the device hears nothing, the engine is closed");

  r = [[Recorder new] autorelease];
  call = NewCall(r, NO);
  [call start];
  [call engineDidExitWithProblem: @"cannot start"];
  PASS([call state] == FLCallStateEnded, "an engine that is gone ends the call");
  PASS_EQUAL([call problem], @"cannot start", "with its reason");
  PASS([r->commands count] == 1, "and gets no further command");

  [pool release];
  return 0;
}
