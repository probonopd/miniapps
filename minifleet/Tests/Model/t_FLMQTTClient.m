/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
/*
 * Against the fake fleet (Tests/fakefleet.py) and a local TLS server only; never against a real broker.
 */
#import <Foundation/Foundation.h>
#import <signal.h>
#import <unistd.h>
#import "Testing.h"
#import "FLMQTTClient.h"
#import "FLFleet.h"
#import "t_FLHelpers.h"

@interface Recorder : NSObject <FLMQTTClientDelegate>
{
@public
  FLFleet *fleet;
  NSMutableArray *problems;
  BOOL everConnected;
}
@end

@implementation Recorder
- (id)init
{
  self = [super init];
  fleet = [FLFleet new];
  problems = [NSMutableArray new];
  return self;
}
- (void)clientDidChangeState: (FLMQTTClient *)client
{
  if ([client state] == FLClientStateConnected)
    {
      everConnected = YES;
    }
}
- (void)client: (FLMQTTClient *)client didFailWithProblem: (NSString *)problem
{
  [problems addObject: problem];
}
- (void)client: (FLMQTTClient *)client didReceiveMessage: (FLMessage *)message
{
  [fleet handleMessage: message];
}
@end

static BOOL
Wait(BOOL (*done)(void), NSTimeInterval seconds)
{
  NSDate *end = [NSDate dateWithTimeIntervalSinceNow: seconds];

  while (!done() && [end timeIntervalSinceNow] > 0)
    {
      [[NSRunLoop currentRunLoop] runMode: NSDefaultRunLoopMode beforeDate: [NSDate dateWithTimeIntervalSinceNow: 0.05]];
    }
  return done();
}

static Recorder *recorder;
static FLMQTTClient *client;
static NSString *logPath;

static BOOL Connected(void) { return [client state] == FLClientStateConnected; }
static BOOL HasFleet(void) { return [[recorder->fleet devices] count] >= 6; }
static BOOL VolumeIs50(void) { return [[recorder->fleet deviceWithTopic: @"tv/living"] volume] == 50; }
static BOOL HasGarage(void) { return [recorder->fleet deviceWithTopic: @"tv/garage"] != nil; }
static BOOL LivingOffline(void)
{
  return [[recorder->fleet deviceWithTopic: @"tv/living"] availabilityAtDate: [NSDate date]] == FLAvailabilityOffline;
}
static BOOL HasShellOutput(void)
{
  NSString *last = [[[[recorder->fleet deviceWithTopic: @"tv/living"] activity] lastObject] text];
  return last != nil && [last rangeOfString: @"fake output of: uptime"].location != NSNotFound;
}
static BOOL HasProblem(void) { return [recorder->problems count] > 0; }
static BOOL Never(void) { return NO; }

static NSTask *
Launch(NSString *tool, NSArray *arguments, BOOL waitForReady)
{
  NSTask *task = [[NSTask new] autorelease];
  NSPipe *out = [NSPipe pipe];

  [task setLaunchPath: tool];
  [task setArguments: arguments];
  [task setStandardOutput: out];
  if (!waitForReady)
    {
      /* openssl draws its progress there. */
      [task setStandardError: [NSFileHandle fileHandleWithNullDevice]];
    }
  [task launch];
  if (waitForReady)
    {
      /* The fake fleet prints one line when it listens. */
      [[out fileHandleForReading] availableData];
    }
  return task;
}

static FLBrokerSettings *
Local(int port, BOOL tls, NSString *host, NSString *cafile)
{
  FLBrokerSettings *s = [[FLBrokerSettings new] autorelease];

  [s setHost: host];
  [s setPort: port];
  [s setUsesTLS: tls];
  [s setCAFile: cafile];
  return s;
}

/* One attempt against the local TLS server; what the client reported. */
static NSString *
TLSAttempt(int port, NSString *host, NSString *cafile)
{
  NSString *problem = nil;

  recorder = [[Recorder new] autorelease];
  client = [[[FLMQTTClient alloc] initWithSettings: Local(port, YES, host, cafile)
                                           filters: [FLFleet subscriptionFilters]] autorelease];
  [client setDelegate: recorder];
  if (![client startWithProblem: &problem])
    {
      return problem;
    }
  Wait(HasProblem, 6.0);
  [client stop];
  if (recorder->everConnected)
    {
      return @"CONNECTED";
    }
  return [recorder->problems count] > 0 ? [recorder->problems objectAtIndex: 0] : (id)@"NOTHING";
}

int
main(void)
{
  NSAutoreleasePool *pool = [NSAutoreleasePool new];
  int port = 20000 + (int)(getpid() % 20000);
  NSString *dir = [NSTemporaryDirectory() stringByAppendingPathComponent:
    [NSString stringWithFormat: @"t_FLMQTTClient-%d", (int)getpid()]];
  NSTask *fake;
  NSString *problem = nil;

  UseEnglish();
  [[NSFileManager defaultManager] createDirectoryAtPath: dir withIntermediateDirectories: YES attributes: nil error: NULL];
  logPath = [dir stringByAppendingPathComponent: @"published.log"];

  /* --- settings that must not connect at all --- */
  client = [[[FLMQTTClient alloc] initWithSettings: Local(1883, NO, @"broker.example.org", @"")
                                           filters: [FLFleet subscriptionFilters]] autorelease];
  PASS(![client startWithProblem: &problem] && problem != nil && [client state] == FLClientStateStopped,
       "without TLS no connection to a host outside the local network is even tried");

  /* --- the fake fleet --- */
  fake = Launch(@"/usr/bin/env", [NSArray arrayWithObjects: @"python3", @"../fakefleet.py",
                                          [NSString stringWithFormat: @"%d", port], logPath, nil], YES);
  recorder = [[Recorder new] autorelease];
  client = [[[FLMQTTClient alloc] initWithSettings: Local(port, NO, @"127.0.0.1", @"")
                                           filters: [FLFleet subscriptionFilters]] autorelease];
  [client setDelegate: recorder];
  PASS([client startWithProblem: &problem], "the client starts");
  PASS(Wait(Connected, 5.0), "and connects");
  PASS(Wait(HasFleet, 5.0), "the retained messages bring the devices");
  {
    FLFleet *fleet = recorder->fleet;
    NSArray *topics = [[fleet devices] valueForKey: @"topic"];
    NSArray *want = [NSArray arrayWithObjects: @"minitv-0a1b2c3d", @"reader/paper", @"tv/echo", @"tv/echo/moto",
                             @"tv/kitchen", @"tv/living", nil];

    PASS_EQUAL(topics, want, "all devices are found, also the one with a one-level topic, and no call app of a device apart");
    PASS([[fleet deviceWithTopic: @"tv/living"] messageForSuffix: @"scale"] != nil, "other data of a device arrives too");
    PASS([[[fleet deviceWithTopic: @"tv/living"] channelNames] count] == 4, "the channel list arrives");
    PASS([[[fleet deviceWithTopic: @"tv/living"] radioStations] count] == 3, "and the radio stations");
  }
  {
    FLDevice *tv = [recorder->fleet deviceWithTopic: @"tv/living"];
    NSString *log;

    PASS([client publish: [FLCommand setVolume: 50 device: tv problem: NULL] problem: &problem], "a command is sent");
    PASS(Wait(VolumeIs50, 5.0), "the device carries it out and reports the new state");
    PASS([client publish: [FLCommand shell: @"uptime" device: tv problem: NULL] problem: &problem], "a shell command is sent");
    PASS(Wait(HasShellOutput, 5.0), "its output comes back as activity");
    log = [NSString stringWithContentsOfFile: logPath];
    PASS([log rangeOfString: @"{\"topic\": \"tv/living/set/volume\", \"payload\": \"50\", \"retain\": false}"].location != NSNotFound,
         "the broker got exactly the command, not retained");
    PASS([[log componentsSeparatedByString: @"\n"] count] == 3, "and nothing else was published (two commands)");
  }
  kill([fake processIdentifier], SIGUSR1);
  PASS(Wait(HasGarage, 5.0), "a device that appears later is found while connected");
  kill([fake processIdentifier], SIGUSR2);
  PASS(Wait(LivingOffline, 5.0), "a device that goes offline is seen at once");

  /* --- the broker goes away and comes back --- */
  [fake terminate];
  [fake waitUntilExit];
  PASS(Wait(HasProblem, 8.0) && [client state] == FLClientStateConnecting, "a lost broker is reported and the client keeps trying");
  fake = Launch(@"/usr/bin/env", [NSArray arrayWithObjects: @"python3", @"../fakefleet.py",
                                          [NSString stringWithFormat: @"%d", port], logPath, nil], YES);
  PASS(Wait(Connected, 20.0), "it connects again by itself when the broker is back");
  [client stop];
  PASS([client state] == FLClientStateStopped, "stop stops");
  PASS(![client publish: [FLCommand goHomeOnDevice: [recorder->fleet deviceWithTopic: @"tv/living"]] problem: &problem],
       "nothing is sent when not connected");
  [fake terminate];
  [fake waitUntilExit];

  /* --- TLS: certificate and name are verified --- */
  {
    NSString *key = [dir stringByAppendingPathComponent: @"key.pem"];
    NSString *cert = [dir stringByAppendingPathComponent: @"cert.pem"];
    NSTask *make = Launch(@"/usr/bin/env", [NSArray arrayWithObjects: @"openssl", @"req", @"-x509", @"-newkey", @"rsa:2048",
      @"-nodes", @"-keyout", key, @"-out", cert, @"-days", @"2", @"-subj", @"/CN=localhost",
      @"-addext", @"subjectAltName=DNS:localhost", nil], NO);
    NSTask *server;
    NSString *untrusted, *wrongName, *trusted;

    [make waitUntilExit];
    server = Launch(@"/usr/bin/env", [NSArray arrayWithObjects: @"openssl", @"s_server", @"-quiet", @"-accept",
      [NSString stringWithFormat: @"127.0.0.1:%d", port + 1], @"-key", key, @"-cert", cert, nil], NO);
    Wait(Never, 1.0);
    untrusted = TLSAttempt(port + 1, @"localhost", @"");
    wrongName = TLSAttempt(port + 1, @"127.0.0.1", cert);
    trusted = TLSAttempt(port + 1, @"localhost", cert);
    [server terminate];
    [server waitUntilExit];
    PASS([untrusted rangeOfString: @"certificate was not accepted"].location != NSNotFound,
         "a certificate that no authority vouches for is refused");
    PASS([wrongName rangeOfString: @"certificate was not accepted"].location != NSNotFound,
         "a trusted certificate for another name is refused");
    PASS([trusted rangeOfString: @"certificate"].location == NSNotFound && ![trusted isEqual: @"CONNECTED"],
         "the same certificate, trusted and with the right name, passes TLS (the server then speaks no MQTT)");
  }

  [[NSFileManager defaultManager] removeFileAtPath: dir handler: nil];
  [pool release];
  return 0;
}
