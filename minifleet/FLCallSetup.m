/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLCallSetup.h"
#import "FLBrokerSettings.h"
#import <GNUstepBase/GNUstep.h>

static void
FLSetCallProblem(NSString **problem, NSString *text)
{
  if (problem != NULL)
    {
      *problem = text;
    }
}

@implementation FLCallSetup

+ (NSString *)nameFromHostName: (NSString *)host
{
  NSCharacterSet *allowed = [NSCharacterSet characterSetWithCharactersInString:
    @"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-"];
  NSString *label = [[host componentsSeparatedByString: @"."] objectAtIndex: 0];
  NSMutableString *name = [NSMutableString string];
  NSUInteger i;

  for (i = 0; i < [label length] && [name length] < 32; i++)
    {
      unichar c = [label characterAtIndex: i];

      if ([allowed characterIsMember: c])
        {
          [name appendFormat: @"%C", c];
        }
    }
  /* A contact name on the device: "=" and blanks would break its contact= and babyphone-key= lines. */
  return [name length] > 0 ? (NSString *)name : (NSString *)@"Computer";
}

+ (NSString *)topicForName: (NSString *)name
{
  return [@"fleet/" stringByAppendingString: [name lowercaseString]];
}

+ (FLCallSetup *)sharedSetup
{
  static FLCallSetup *shared = nil;

  if (shared == nil)
    {
      NSUserDefaults *defaults = [NSUserDefaults standardUserDefaults];
      NSString *name = [defaults stringForKey: @"FLCallName"];
      NSString *topic = [defaults stringForKey: @"FLCallTopic"];
      NSString *directory = [[[FLBrokerSettings defaultPath] stringByDeletingLastPathComponent]
                              stringByAppendingPathComponent: @"call"];

      if ([name length] == 0)
        {
          name = [self nameFromHostName: [[NSProcessInfo processInfo] hostName]];
        }
      if ([topic length] == 0)
        {
          topic = [self topicForName: name];
        }
      shared = [[FLCallSetup alloc] initWithDirectory: directory
                                           signerPath: [[NSBundle mainBundle] pathForResource: @"minitunnel" ofType: nil]
                                                 name: name
                                                topic: topic];
    }
  return shared;
}

- (id)initWithDirectory: (NSString *)directory signerPath: (NSString *)signerPath name: (NSString *)name topic: (NSString *)topic
{
  self = [super init];
  if (self != nil)
    {
      _directory = [directory copy];
      _signerPath = [signerPath copy];
      _name = [name copy];
      _topic = [topic copy];
    }
  return self;
}

- (void)dealloc
{
  RELEASE(_directory);
  RELEASE(_signerPath);
  RELEASE(_name);
  RELEASE(_topic);
  [super dealloc];
}

- (NSString *)name
{
  return _name;
}

- (NSString *)topic
{
  return _topic;
}

- (NSString *)signerPath
{
  return _signerPath;
}

- (NSString *)directoryWithProblem: (NSString **)problem
{
  NSFileManager *manager = [NSFileManager defaultManager];
  NSDictionary *private = [NSDictionary dictionaryWithObject: [NSNumber numberWithInt: 0700] forKey: NSFilePosixPermissions];
  NSError *error = nil;

  /* Sockets of a call and the key live here: nobody else may enter, whatever the umask. */
  if (![manager createDirectoryAtPath: _directory withIntermediateDirectories: YES attributes: private error: &error]
      || ![manager setAttributes: private ofItemAtPath: _directory error: &error])
    {
      FLSetCallProblem(problem, [error localizedDescription]);
      return nil;
    }
  return _directory;
}

/* Runs the signing program with input on its standard input; its one line of output, or nil and the reason. */
- (NSString *)run: (NSArray *)arguments input: (NSString *)input problem: (NSString **)problem
{
  NSTask *task;
  NSPipe *in = [NSPipe pipe], *out = [NSPipe pipe], *err = [NSPipe pipe];
  NSData *output, *errors;
  NSString *text;

  if (_signerPath == nil || ![[NSFileManager defaultManager] isExecutableFileAtPath: _signerPath])
    {
      FLSetCallProblem(problem, _(@"This copy of Fleet has no minitunnel program for signing."));
      return nil;
    }
  task = AUTORELEASE([NSTask new]);
  [task setLaunchPath: _signerPath];
  [task setArguments: arguments];
  [task setStandardInput: in];
  [task setStandardOutput: out];
  [task setStandardError: err];
  NS_DURING
    {
      [task launch];
    }
  NS_HANDLER
    {
      FLSetCallProblem(problem, [localException reason]);
      return nil;
    }
  NS_ENDHANDLER
  /* An offer is a few kilobytes: it fits into the pipe before the program reads it. */
  [[in fileHandleForWriting] writeData: [input dataUsingEncoding: NSUTF8StringEncoding]];
  [[in fileHandleForWriting] closeFile];
  output = [[out fileHandleForReading] readDataToEndOfFile];
  errors = [[err fileHandleForReading] readDataToEndOfFile];
  [task waitUntilExit];
  if ([task terminationStatus] != 0)
    {
      text = AUTORELEASE([[NSString alloc] initWithData: errors encoding: NSUTF8StringEncoding]);
      FLSetCallProblem(problem, [text stringByTrimmingCharactersInSet: [NSCharacterSet whitespaceAndNewlineCharacterSet]]);
      return nil;
    }
  text = AUTORELEASE([[NSString alloc] initWithData: output encoding: NSUTF8StringEncoding]);
  return [text stringByTrimmingCharactersInSet: [NSCharacterSet whitespaceAndNewlineCharacterSet]];
}

- (NSString *)keyFileWithProblem: (NSString **)problem
{
  return [[self directoryWithProblem: problem] stringByAppendingPathComponent: @"babyphone.key"];
}

- (NSString *)publicKeyWithProblem: (NSString **)problem
{
  NSString *file = [self keyFileWithProblem: problem];
  NSString *key;

  if (file == nil)
    {
      return nil;
    }
  key = [self run: [NSArray arrayWithObjects: @"call-key", @"--key", file, nil] input: @"" problem: problem];
  return [key length] > 0 ? key : (NSString *)nil;
}

- (NSString *)linesForDeviceWithProblem: (NSString **)problem
{
  NSString *key = [self publicKeyWithProblem: problem];

  if (key == nil)
    {
      return nil;
    }
  return [NSString stringWithFormat: @"contact=%@=mqtt:%@\nbabyphone-key=%@ %@\n", _name, _topic, _name, key];
}

- (NSDictionary *)signedRequestWithOffer: (NSString *)offer forTopic: (NSString *)topic problem: (NSString **)problem
{
  NSString *file = [self keyFileWithProblem: problem];
  NSString *line;
  id request;

  if (file == nil)
    {
      return nil;
    }
  /* The key must exist before it signs; call-key makes it. */
  if (![[NSFileManager defaultManager] fileExistsAtPath: file] && [self publicKeyWithProblem: problem] == nil)
    {
      return nil;
    }
  line = [self run: [NSArray arrayWithObjects: @"call-sign", @"--key", file, @"--to", topic, nil] input: offer problem: problem];
  if (line == nil)
    {
      return nil;
    }
  request = [NSJSONSerialization JSONObjectWithData: [line dataUsingEncoding: NSUTF8StringEncoding] options: 0 error: NULL];
  if (![request isKindOfClass: [NSDictionary class]])
    {
      FLSetCallProblem(problem, _(@"The signing program gave no signed request."));
      return nil;
    }
  return request;
}

@end
