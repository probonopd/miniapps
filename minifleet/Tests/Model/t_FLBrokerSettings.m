/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>
#import <sys/stat.h>
#import "Testing.h"
#import "FLBrokerSettings.h"
#import "t_FLHelpers.h"

int
main(void)
{
  NSAutoreleasePool *pool = [NSAutoreleasePool new];
  NSError *error = nil;
  FLBrokerSettings *s;

  UseEnglish();

  s = [FLBrokerSettings settingsWithString:
    @"# comment\nhost = broker.example.org \nport=8884\nuser=me\npassword=a=b c\n\nunknown=1\n" error: &error];
  PASS(s != nil, "a file in minitv's format is read");
  PASS_EQUAL([s host], @"broker.example.org", "host is trimmed");
  PASS([s port] == 8884, "port is read");
  PASS_EQUAL([s user], @"me", "user is read");
  PASS_EQUAL([s password], @"a=b c", "a password keeps its = and inner spaces");
  PASS([s usesTLS], "TLS is on unless switched off");
  PASS([s validationProblem] == nil, "complete settings are valid");

  s = [FLBrokerSettings settingsWithString: @"host=h.example.org\n" error: &error];
  PASS([s port] == 8883, "the port defaults to the TLS port");

  error = nil;
  s = [FLBrokerSettings settingsWithString: @"host=h.example.org\nport=abc\n" error: &error];
  PASS(s == nil && error != nil, "a port that is no number is an error, not a default");
  error = nil;
  s = [FLBrokerSettings settingsWithString: @"host=h.example.org\nport=70000\n" error: &error];
  PASS(s == nil && error != nil, "a port out of range is an error");

  s = [FLBrokerSettings settingsWithString: @"port=8883\n" error: &error];
  PASS(s != nil && [s validationProblem] != nil, "no host: nothing to connect to");

  s = [FLBrokerSettings settingsWithString: @"host=broker.example.org\ntls=off\n" error: &error];
  PASS([s usesTLS] == NO, "tls=off is read");
  PASS([s validationProblem] != nil, "no TLS to a host on the internet is refused");
  s = [FLBrokerSettings settingsWithString: @"host=127.0.0.1\ntls=off\nport=1883\n" error: &error];
  PASS([s validationProblem] == nil, "no TLS is accepted on this computer");
  PASS([FLBrokerSettings isLocalHost: @"localhost"], "localhost is local");
  PASS([FLBrokerSettings isLocalHost: @"192.168.1.20"], "192.168/16 is local");
  PASS([FLBrokerSettings isLocalHost: @"10.1.2.3"], "10/8 is local");
  PASS([FLBrokerSettings isLocalHost: @"172.20.0.1"], "172.16/12 is local");
  PASS(![FLBrokerSettings isLocalHost: @"172.32.0.1"], "172.32 is not local");
  PASS(![FLBrokerSettings isLocalHost: @"192.168.1.20.example.org"], "a name that starts like an address is not local");

  {
    NSString *path = [NSTemporaryDirectory() stringByAppendingPathComponent:
      [NSString stringWithFormat: @"t_FLBrokerSettings-%d/mqtt.conf", (int)getpid()]];
    NSString *dir = [path stringByDeletingLastPathComponent];
    FLBrokerSettings *back;
    struct stat st;

    [[NSFileManager defaultManager] removeFileAtPath: dir handler: nil];
    s = [[FLBrokerSettings new] autorelease];
    [s setHost: @"broker.example.org"];
    [s setPort: 8883];
    [s setUser: @"user"];
    [s setUsesTLS: YES];
    [s setPassword: @"p=w#1 "];
    PASS(![s writeToFile: path error: &error],
         "a password that ends in a blank is refused: the file could not give it back, and the login would fail silently");
    [s setPassword: @"p=w#1"];
    PASS([s writeToFile: path error: &error], "the settings are written, the folder is made");
    PASS(stat([path fileSystemRepresentation], &st) == 0 && (st.st_mode & 0777) == 0600, "the file is mode 0600");
    back = [FLBrokerSettings settingsWithContentsOfFile: path error: &error];
    PASS_EQUAL([back host], @"broker.example.org", "host survives the round trip");
    PASS_EQUAL([back password], @"p=w#1", "the password survives the round trip");
    PASS_EQUAL([back user], @"user", "user survives the round trip");
    PASS([[s description] rangeOfString: @"p=w"].location == NSNotFound, "the description does not show the password");
    PASS([[s description] rangeOfString: @"broker.example"].location == NSNotFound, "nor the host");

    [s setPassword: @"line\nbreak"];
    PASS(![s writeToFile: path error: &error], "a password with a line break cannot be stored and is refused");
    back = [FLBrokerSettings settingsWithContentsOfFile: path error: &error];
    PASS_EQUAL([back password], @"p=w#1", "and the file is left as it was");
    [[NSFileManager defaultManager] removeFileAtPath: dir handler: nil];

    error = nil;
    PASS([FLBrokerSettings settingsWithContentsOfFile: path error: &error] == nil && error != nil,
         "a missing file is an error");
  }

  [pool release];
  return 0;
}
