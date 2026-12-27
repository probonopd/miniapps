/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLLoginChange.h"
#import <GNUstepBase/GNUstep.h>

static void
FLSetLoginProblem(NSString **problem, NSString *text)
{
  if (problem != NULL)
    {
      *problem = text;
    }
}

static NSString *
FLLoginText(NSData *data)
{
  NSString *text = AUTORELEASE([[NSString alloc] initWithData: data encoding: NSUTF8StringEncoding]);

  return text != nil ? [text stringByTrimmingCharactersInSet: [NSCharacterSet whitespaceAndNewlineCharacterSet]]
                     : (NSString *)@"";
}

@interface FLLoginStep (Making)
- (id)initWithIdentifier: (NSString *)identifier;
- (void)setState: (FLLoginStepState)state detail: (NSString *)detail;
@end

@implementation FLLoginStep

- (id)initWithIdentifier: (NSString *)identifier
{
  self = [super init];
  if (self != nil)
    {
      _identifier = [identifier copy];
      _detail = @"";
    }
  return self;
}

- (void)dealloc
{
  RELEASE(_identifier);
  RELEASE(_detail);
  [super dealloc];
}

- (void)setState: (FLLoginStepState)state detail: (NSString *)detail
{
  _state = state;
  ASSIGNCOPY(_detail, detail);
}

- (NSString *)identifier
{
  return _identifier;
}

- (FLLoginStepState)state
{
  return _state;
}

- (NSString *)detail
{
  return _detail;
}

@end

@implementation FLLoginChange

+ (NSArray *)stepIdentifiers
{
  return [NSArray arrayWithObjects: @"local", @"connect", @"store", @"probe", @"trial", @"confirm", @"live",
                  @"commit", @"record", @"callapp", nil];
}

+ (NSDictionary *)namesByTopicInList: (NSString *)list
{
  NSMutableDictionary *names = [NSMutableDictionary dictionary];
  NSCharacterSet *blank = [NSCharacterSet whitespaceCharacterSet];
  NSEnumerator *e = [[list componentsSeparatedByString: @"\n"] objectEnumerator];
  NSString *line;

  while ((line = [e nextObject]) != nil)
    {
      NSRange first, last;
      NSString *name, *topic;

      line = [line stringByTrimmingCharactersInSet: blank];
      first = [line rangeOfCharacterFromSet: blank];
      last = [line rangeOfCharacterFromSet: blank options: NSBackwardsSearch];
      /* "name: reason" is a device whose file minitunnel could not read: its name ends in a colon, and
         a name itself never has one. */
      if (first.location == NSNotFound || first.location == last.location
          || [[line substringToIndex: first.location] hasSuffix: @":"])
        {
          continue;
        }
      name = [line substringToIndex: first.location];
      /* Name first and key fingerprint last, neither with blanks in it; a topic may have some. */
      topic = [[line substringWithRange: NSMakeRange(first.location, last.location - first.location)]
                stringByTrimmingCharactersInSet: blank];
      if ([topic length] > 0)
        {
          [names setObject: name forKey: topic];
        }
    }
  return names;
}

+ (NSDictionary *)namesByTopicWithTool: (NSString *)tool problem: (NSString **)problem
{
  NSTask *task;
  NSPipe *out = [NSPipe pipe], *err = [NSPipe pipe];
  NSData *output, *errors;

  if (tool == nil || ![[NSFileManager defaultManager] isExecutableFileAtPath: tool])
    {
      FLSetLoginProblem(problem, _(@"This copy of Fleet has no minitunnel program."));
      return nil;
    }
  task = AUTORELEASE([NSTask new]);
  [task setLaunchPath: tool];
  [task setArguments: [NSArray arrayWithObject: @"list"]];
  [task setStandardInput: [NSFileHandle fileHandleWithNullDevice]];
  [task setStandardOutput: out];
  [task setStandardError: err];
  NS_DURING
    {
      [task launch];
    }
  NS_HANDLER
    {
      FLSetLoginProblem(problem, [localException reason]);
      return nil;
    }
  NS_ENDHANDLER
  /* A line per device: both fit into their pipes, so reading one after the other cannot block the program. */
  output = [[out fileHandleForReading] readDataToEndOfFile];
  errors = [[err fileHandleForReading] readDataToEndOfFile];
  [task waitUntilExit];
  if ([task terminationStatus] != 0)
    {
      FLSetLoginProblem(problem, FLLoginText(errors));
      return nil;
    }
  return [self namesByTopicInList: FLLoginText(output)];
}

/* A whole number from 1 to 65535 written in digits only, else nil. */
+ (NSNumber *)portInText: (NSString *)text
{
  NSCharacterSet *other = [[NSCharacterSet characterSetWithCharactersInString: @"0123456789"] invertedSet];

  if ([text length] == 0 || [text length] > 5 || [text rangeOfCharacterFromSet: other].location != NSNotFound
      || [text intValue] < 1 || [text intValue] > 65535)
    {
      return nil;
    }
  return [NSNumber numberWithInt: [text intValue]];
}

+ (NSString *)hostInServerText: (NSString *)text port: (NSNumber **)port tls: (NSNumber **)tls
{
  NSString *rest = [text stringByTrimmingCharactersInSet: [NSCharacterSet whitespaceAndNewlineCharacterSet]];
  NSRange r = [rest rangeOfString: @"://"];
  NSString *host, *portText = nil;
  NSNumber *foundPort = nil, *foundTLS = nil;

  if (r.location != NSNotFound)
    {
      NSString *scheme = [[rest substringToIndex: r.location] lowercaseString];

      if ([scheme isEqualToString: @"mqtt"] || [scheme isEqualToString: @"tcp"])
        {
          foundTLS = [NSNumber numberWithBool: NO];
        }
      else if ([scheme isEqualToString: @"mqtts"] || [scheme isEqualToString: @"ssl"] || [scheme isEqualToString: @"tls"])
        {
          foundTLS = [NSNumber numberWithBool: YES];
        }
      else
        {
          return nil;
        }
      rest = [rest substringFromIndex: NSMaxRange(r)];
    }
  if ([rest hasSuffix: @"/"])
    {
      rest = [rest substringToIndex: [rest length] - 1];
    }
  if ([rest hasPrefix: @"["])
    {
      /* An IPv6 address has colons of its own; brackets tell them from the one before a port. */
      r = [rest rangeOfString: @"]"];
      if (r.location == NSNotFound)
        {
          return nil;
        }
      host = [rest substringWithRange: NSMakeRange(1, r.location - 1)];
      rest = [rest substringFromIndex: NSMaxRange(r)];
      if ([rest hasPrefix: @":"])
        {
          portText = [rest substringFromIndex: 1];
        }
      else if ([rest length] > 0)
        {
          return nil;
        }
    }
  else if ([[rest componentsSeparatedByString: @":"] count] == 2)
    {
      r = [rest rangeOfString: @":"];
      host = [rest substringToIndex: r.location];
      portText = [rest substringFromIndex: NSMaxRange(r)];
    }
  else
    {
      host = rest;
    }
  if (portText != nil)
    {
      foundPort = [self portInText: portText];
      if (foundPort == nil)
        {
          return nil;
        }
    }
  /* A login in the address would end up in a field that is shown in clear; a path means nothing to MQTT. */
  if ([host length] == 0
      || [host rangeOfCharacterFromSet: [NSCharacterSet characterSetWithCharactersInString: @"@/ \t\r\n"]].location != NSNotFound)
    {
      return nil;
    }
  if (port != NULL)
    {
      *port = foundPort;
    }
  if (tls != NULL)
    {
      *tls = foundTLS;
    }
  return host;
}

+ (NSDictionary *)loginWithServer: (NSString *)server
                             port: (NSNumber *)port
                              tls: (BOOL)tls
                             user: (NSString *)user
                         password: (NSString *)password
                       passphrase: (NSString *)passphrase
                          problem: (NSString **)problem
{
  NSCharacterSet *lineEnds = [NSCharacterSet characterSetWithCharactersInString: @"\r\n"];
  NSNumber *statedPort = nil, *statedTLS = nil;
  NSString *host = [self hostInServerText: server port: &statedPort tls: &statedTLS];

  if (host == nil)
    {
      FLSetLoginProblem(problem, _(@"Enter the server as a host name or address, for example broker.example.org."));
      return nil;
    }
  if (port == nil || [port intValue] < 1 || [port intValue] > 65535)
    {
      FLSetLoginProblem(problem, _(@"Enter the port as a number from 1 to 65535."));
      return nil;
    }
  /* Two answers to one question: which of them is meant is the user's to say, not ours to pick. */
  if (statedPort != nil && [statedPort intValue] != [port intValue])
    {
      FLSetLoginProblem(problem, _(@"The server names another port than the port field."));
      return nil;
    }
  if (statedTLS != nil && [statedTLS boolValue] != tls)
    {
      FLSetLoginProblem(problem, _(@"The server names another kind of connection than the TLS setting."));
      return nil;
    }
  if ([user rangeOfCharacterFromSet: lineEnds].location != NSNotFound
      || [password rangeOfCharacterFromSet: lineEnds].location != NSNotFound)
    {
      FLSetLoginProblem(problem, _(@"User name and password cannot contain a line break."));
      return nil;
    }
  return [NSDictionary dictionaryWithObjectsAndKeys:
    host, @"server",
    [NSNumber numberWithInt: [port intValue]], @"port",
    [NSNumber numberWithBool: tls], @"tls",
    user != nil ? user : (NSString *)@"", @"user",
    password != nil ? password : (NSString *)@"", @"password",
    passphrase != nil ? passphrase : (NSString *)@"", @"passphrase",
    nil];
}

- (id)initWithTool: (NSString *)tool name: (NSString *)name login: (NSDictionary *)login testOnly: (BOOL)testOnly
{
  self = [super init];
  if (self != nil)
    {
      NSEnumerator *e = [[FLLoginChange stepIdentifiers] objectEnumerator];
      NSString *identifier;

      _tool = [tool copy];
      _name = [name copy];
      _login = [login copy];
      _testOnly = testOnly;
      _steps = [NSMutableArray new];
      while ((identifier = [e nextObject]) != nil)
        {
          [_steps addObject: AUTORELEASE([[FLLoginStep alloc] initWithIdentifier: identifier])];
        }
      _pending = [NSMutableData new];
      _errorText = [NSMutableData new];
      _modes = [[NSArray alloc] initWithObjects: NSDefaultRunLoopMode, nil];
      _resultText = @"";
    }
  return self;
}

- (void)dealloc
{
  [[NSNotificationCenter defaultCenter] removeObserver: self];
  RELEASE(_tool);
  RELEASE(_name);
  RELEASE(_login);
  RELEASE(_steps);
  RELEASE(_task);
  RELEASE(_output);
  RELEASE(_errors);
  RELEASE(_pending);
  RELEASE(_errorText);
  RELEASE(_modes);
  RELEASE(_resultWord);
  RELEASE(_resultText);
  RELEASE(_notUnderstood);
  [super dealloc];
}

- (void)setDelegate: (id <FLLoginChangeDelegate>)delegate
{
  _delegate = delegate;
}

- (void)setRunLoopModes: (NSArray *)modes
{
  ASSIGNCOPY(_modes, modes);
}

- (BOOL)isTestOnly
{
  return _testOnly;
}

- (BOOL)isRunning
{
  return _task != nil && _outcome == FLLoginOutcomeNone;
}

- (NSArray *)steps
{
  return _steps;
}

- (FLLoginStep *)stepWithIdentifier: (NSString *)identifier
{
  NSUInteger i = [[FLLoginChange stepIdentifiers] indexOfObject: identifier];

  return i == NSNotFound ? (FLLoginStep *)nil : (FLLoginStep *)[_steps objectAtIndex: i];
}

- (FLLoginOutcome)outcome
{
  return _outcome;
}

- (NSString *)resultText
{
  return _resultText;
}

- (BOOL)commitBegan
{
  FLLoginStepState state = [[self stepWithIdentifier: @"commit"] state];

  /* A test reports the commit as skipped: the device was not asked. */
  return state != FLLoginStepPending && state != FLLoginStepSkipped;
}

- (BOOL)commitDone
{
  return [[self stepWithIdentifier: @"commit"] state] == FLLoginStepDone;
}

- (BOOL)startWithProblem: (NSString **)problem
{
  NSPipe *in = [NSPipe pipe], *out = [NSPipe pipe], *err = [NSPipe pipe];
  NSNotificationCenter *center = [NSNotificationCenter defaultCenter];
  NSData *request;

  if (_task != nil)
    {
      FLSetLoginProblem(problem, _(@"This change was started already."));
      return NO;
    }
  if (_tool == nil || ![[NSFileManager defaultManager] isExecutableFileAtPath: _tool])
    {
      FLSetLoginProblem(problem, _(@"This copy of Fleet has no minitunnel program."));
      return NO;
    }
  request = [NSJSONSerialization dataWithJSONObject: _login options: 0 error: NULL];
  if (request == nil)
    {
      FLSetLoginProblem(problem, _(@"The login cannot be handed to the minitunnel program."));
      return NO;
    }
  _task = [NSTask new];
  [_task setLaunchPath: _tool];
  /* The password is not among the arguments: every user of this computer can read those. */
  [_task setArguments: _testOnly ? [NSArray arrayWithObjects: _name, @"set-login", @"--test-only", nil]
                                 : [NSArray arrayWithObjects: _name, @"set-login", nil]];
  [_task setStandardInput: in];
  [_task setStandardOutput: out];
  [_task setStandardError: err];
  NS_DURING
    {
      [_task launch];
    }
  NS_HANDLER
    {
      DESTROY(_task);
      FLSetLoginProblem(problem, [localException reason]);
      return NO;
    }
  NS_ENDHANDLER
  ASSIGN(_output, [out fileHandleForReading]);
  ASSIGN(_errors, [err fileHandleForReading]);
  [center addObserver: self selector: @selector(outputArrived:) name: NSFileHandleReadCompletionNotification object: _output];
  [center addObserver: self selector: @selector(errorsArrived:) name: NSFileHandleReadCompletionNotification object: _errors];
  [_output readInBackgroundAndNotifyForModes: _modes];
  [_errors readInBackgroundAndNotifyForModes: _modes];
  NS_DURING
    {
      /* A few hundred bytes: they fit into the pipe whether or not the command reads them yet. */
      [[in fileHandleForWriting] writeData: request];
      [[in fileHandleForWriting] closeFile];
    }
  NS_HANDLER
    {
      /* The command ended before it read its input; why is on its standard error, which -finish reports. */
    }
  NS_ENDHANDLER
  /* Not kept longer than the command needs it. */
  DESTROY(_login);
  return YES;
}

#pragma mark - What the command reports

- (void)doNotUnderstand: (NSString *)line
{
  if (_notUnderstood == nil)
    {
      /* Shown to the user: no more of it than tells which line it was. */
      ASSIGN(_notUnderstood, [line length] > 120 ? [line substringToIndex: 120] : line);
    }
}

- (void)handleLine: (NSString *)line
{
  NSArray *fields = [line componentsSeparatedByString: @"\t"];
  NSString *kind = [fields objectAtIndex: 0];

  /* The result is the last line of the contract: anything after it puts the result itself in doubt. */
  if (_resultWord != nil)
    {
      [self doNotUnderstand: line];
      return;
    }
  if ([kind isEqualToString: @"step"] && [fields count] >= 3)
    {
      FLLoginStep *step = [self stepWithIdentifier: [fields objectAtIndex: 1]];
      NSUInteger state = [[NSArray arrayWithObjects: @"run", @"ok", @"fail", @"skip", nil]
                           indexOfObject: [fields objectAtIndex: 2]];
      NSString *detail = [fields count] > 3
        ? [[fields subarrayWithRange: NSMakeRange(3, [fields count] - 3)] componentsJoinedByString: @" "]
        : (NSString *)@"";

      if (step == nil || state == NSNotFound)
        {
          [self doNotUnderstand: line];
          return;
        }
      [step setState: (FLLoginStepState)(state + FLLoginStepRunning) detail: detail];
      [_delegate loginChangeDidProgress: self];
      return;
    }
  if ([kind isEqualToString: @"result"] && [fields count] >= 2
      && [[NSArray arrayWithObjects: @"ok", @"unchanged", @"changed-partly", @"unknown", nil]
           containsObject: [fields objectAtIndex: 1]])
    {
      ASSIGN(_resultWord, [fields objectAtIndex: 1]);
      ASSIGN(_resultText, [fields count] > 2
        ? [[fields subarrayWithRange: NSMakeRange(2, [fields count] - 2)] componentsJoinedByString: @" "]
        : (NSString *)@"");
      return;
    }
  [self doNotUnderstand: line];
}

- (void)finish
{
  int status;
  BOOL exited;

  [[NSNotificationCenter defaultCenter] removeObserver: self];
  [_task waitUntilExit];
  status = [_task terminationStatus];
  exited = [_task terminationReason] == NSTaskTerminationReasonExit;
  if ([_pending length] > 0)
    {
      /* A last line without its line end: the command was cut off while it wrote. */
      [self doNotUnderstand: FLLoginText(_pending)];
    }
  if (_notUnderstood != nil)
    {
      _outcome = FLLoginOutcomeUnknown;
      ASSIGN(_resultText, ([NSString stringWithFormat: _(@"The minitunnel program said something Fleet does not understand: %@"),
                                     _notUnderstood]));
    }
  else if (_resultWord != nil)
    {
      /* Said twice, by the last line and by the exit status: believed only when both agree. */
      if (exited && status == 0 && [_resultWord isEqualToString: @"ok"])
        {
          _outcome = FLLoginOutcomeDone;
        }
      else if (exited && status == 1 && [_resultWord isEqualToString: @"unchanged"])
        {
          _outcome = FLLoginOutcomeUnchanged;
        }
      else if (exited && status == 3 && [_resultWord isEqualToString: @"changed-partly"])
        {
          _outcome = FLLoginOutcomeChangedPartly;
        }
      else if (exited && status == 4 && [_resultWord isEqualToString: @"unknown"])
        {
          _outcome = FLLoginOutcomeDeviceSilent;
        }
      else
        {
          _outcome = FLLoginOutcomeUnknown;
          ASSIGN(_resultText, ([NSString stringWithFormat:
            _(@"The minitunnel program contradicted itself: its result was \"%@\", its exit status %d."), _resultWord, status]));
        }
    }
  else
    {
      ASSIGN(_resultText, FLLoginText(_errorText));
      if (exited && status == 2)
        {
          _outcome = FLLoginOutcomeRefused;
        }
      else if (_cancelled && ![self commitBegan])
        {
          _outcome = FLLoginOutcomeStopped;
        }
      else
        {
          _outcome = FLLoginOutcomeUnknown;
        }
    }
  [_delegate loginChangeDidFinish: self];
}

- (void)outputArrived: (NSNotification *)notification
{
  NSData *data = [[notification userInfo] objectForKey: NSFileHandleNotificationDataItem];
  const char *bytes;
  NSUInteger start = 0, i;

  if ([data length] == 0)
    {
      _outputEnded = YES;
      if (_errorsEnded)
        {
          [self finish];
        }
      return;
    }
  [_pending appendData: data];
  /* The delegate may let go of this object while it hears of a step. */
  RETAIN(self);
  bytes = [_pending bytes];
  for (i = 0; i < [_pending length]; i++)
    {
      if (bytes[i] == '\n')
        {
          NSString *line = AUTORELEASE([[NSString alloc] initWithBytes: bytes + start length: i - start
                                                              encoding: NSUTF8StringEncoding]);

          [self handleLine: line != nil ? line : (NSString *)@""];
          start = i + 1;
        }
    }
  [_pending replaceBytesInRange: NSMakeRange(0, start) withBytes: NULL length: 0];
  [_output readInBackgroundAndNotifyForModes: _modes];
  RELEASE(self);
}

- (void)errorsArrived: (NSNotification *)notification
{
  NSData *data = [[notification userInfo] objectForKey: NSFileHandleNotificationDataItem];

  if ([data length] == 0)
    {
      _errorsEnded = YES;
      if (_outputEnded)
        {
          [self finish];
        }
      return;
    }
  /* Only its beginning is ever shown; a command that writes without end must not fill the memory. */
  if ([_errorText length] < 2000)
    {
      [_errorText appendData: data];
    }
  [_errors readInBackgroundAndNotifyForModes: _modes];
}

#pragma mark - Stopping

- (FLLoginCancelEffect)cancelEffect
{
  NSArray *identifiers = [FLLoginChange stepIdentifiers];
  NSUInteger reached = NSNotFound, i;

  if (![self isRunning])
    {
      return FLLoginCancelNothingRunning;
    }
  if (_cancelled)
    {
      return FLLoginCancelStopping;
    }
  for (i = 0; i < [_steps count]; i++)
    {
      if ([(FLLoginStep *)[_steps objectAtIndex: i] state] != FLLoginStepPending)
        {
          reached = i;
        }
    }
  /* local and connect: the command has only looked, at the broker and for the device. */
  if (reached == NSNotFound || reached < [identifiers indexOfObject: @"store"])
    {
      return FLLoginCancelBeforeDevice;
    }
  /* A change goes from "live" straight on to the commit, and a line saying so may be on its way: from there
     on, stopping could hit the moment the device switches, and nobody would know which login it has (the
     command itself ignores the signal from the commit on). A test never commits. */
  if (_testOnly || reached < [identifiers indexOfObject: @"live"])
    {
      return FLLoginCancelDuringTrial;
    }
  return FLLoginCancelRefused;
}

- (BOOL)cancel
{
  FLLoginCancelEffect effect = [self cancelEffect];

  if (effect != FLLoginCancelBeforeDevice && effect != FLLoginCancelDuringTrial)
    {
      return NO;
    }
  _cancelled = YES;
  /* SIGTERM, so that the command can still take its leave of the device and say how it ended. */
  [_task terminate];
  return YES;
}

@end
