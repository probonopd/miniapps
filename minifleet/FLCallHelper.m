/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLCallHelper.h"
#import <GNUstepBase/GNUstep.h>

/* minicall's own figures (CallService.config): 30 frames, about 0.07 bit per pixel and frame. */
static const int FLCallFramesPerSecond = 30;

@implementation FLCallHelper

+ (NSString *)bundledExecutable
{
  return [[NSBundle mainBundle] pathForResource: @"minicall-helper" ofType: nil];
}

+ (NSString *)configurationWithMicrophone: (NSString *)microphone
                                  speaker: (NSString *)speaker
                                   camera: (NSString *)camera
                                  display: (NSString *)display
                                videoSize: (NSSize)size
                                   STUN: (NSString *)stun
{
  NSMutableString *c = [NSMutableString string];
  NSArray *modules = [NSArray arrayWithObjects: @"opus", @"g711", @"auconv", @"auresamp", @"sockaudio", @"sockvideo",
                              @"fakevideo", @"ice", @"stun", @"turn", @"srtp", @"dtls_srtp", @"webrtc_aec", nil];
  NSArray *applications = [NSArray arrayWithObjects: @"account", @"contact", @"menu", @"netroam", @"ctrl_stdio", nil];
  int bitrate = MAX(500000, (int)(size.width * size.height * FLCallFramesPerSecond * 7 / 100));
  NSUInteger i;

  /* SIP is not used here; the loopback interface and any free port keep it away from the network. */
  [c appendString: @"sip_listen 127.0.0.1:0\n"];
  [c appendFormat: @"audio_source sockaudio,%@\naudio_player sockaudio,%@\n", microphone, speaker];
  [c appendString: @"ausrc_srate 48000\nauplay_srate 48000\nausrc_channels 1\nauplay_channels 1\n"];
  [c appendFormat: @"video_source sockvideo,%@\nsockvideo_display %@\nvideo_display fakevideo,nil\n", camera, display];
  [c appendFormat: @"video_size %dx%d\nvideo_fps %d\nvideo_bitrate %d\n", (int)size.width, (int)size.height,
     FLCallFramesPerSecond, bitrate];
  [c appendFormat: @"webrtc_stun stun:%@\n", stun];
  for (i = 0; i < [modules count]; i++)
    {
      [c appendFormat: @"module %@.so\n", [modules objectAtIndex: i]];
    }
  [c appendString: @"webrtc_ns_level high\n"];
  for (i = 0; i < [applications count]; i++)
    {
      [c appendFormat: @"module_app %@.so\n", [applications objectAtIndex: i]];
    }
  return c;
}

- (id)initWithExecutable: (NSString *)executable directory: (NSString *)directory
{
  self = [super init];
  if (self != nil)
    {
      _executable = [executable copy];
      _directory = [directory copy];
      _pending = [NSMutableData new];
      _modes = [[NSArray alloc] initWithObjects: NSDefaultRunLoopMode, nil];
    }
  return self;
}

- (void)dealloc
{
  [self stop];
  RELEASE(_executable);
  RELEASE(_directory);
  RELEASE(_pending);
  RELEASE(_modes);
  [super dealloc];
}

- (void)setDelegate: (id <FLCallHelperDelegate>)delegate
{
  _delegate = delegate;
}

- (void)setRunLoopModes: (NSArray *)modes
{
  ASSIGNCOPY(_modes, modes);
}

- (BOOL)startWithConfiguration: (NSString *)configuration problem: (NSString **)problem
{
  NSFileManager *manager = [NSFileManager defaultManager];
  NSString *log = [_directory stringByAppendingPathComponent: @"helper.log"];
  NSPipe *in = [NSPipe pipe], *out = [NSPipe pipe];
  NSString *failure = nil;

  if (_task != nil)
    {
      return YES;
    }
  if (_executable == nil || ![manager isExecutableFileAtPath: _executable])
    {
      failure = _(@"This copy of Fleet has no call engine (the minicall helper).");
    }
  else if (![configuration writeToFile: [_directory stringByAppendingPathComponent: @"config"] atomically: YES
                               encoding: NSUTF8StringEncoding error: NULL]
           || ![@"" writeToFile: [_directory stringByAppendingPathComponent: @"accounts"] atomically: YES
                       encoding: NSUTF8StringEncoding error: NULL]
           || ![@"" writeToFile: [_directory stringByAppendingPathComponent: @"contacts"] atomically: YES
                       encoding: NSUTF8StringEncoding error: NULL]
           || ![manager createFileAtPath: log contents: [NSData data] attributes: nil])
    {
      failure = [NSString stringWithFormat: _(@"Cannot write the call engine's files in %@."), _directory];
    }
  if (failure != nil)
    {
      if (problem != NULL)
        {
          *problem = failure;
        }
      return NO;
    }
  _task = [NSTask new];
  [_task setLaunchPath: _executable];
  [_task setArguments: [NSArray arrayWithObjects: @"-f", _directory, nil]];
  [_task setStandardInput: in];
  [_task setStandardOutput: out];
  /* The helper's own log of the last call, for when one does not come about. */
  [_task setStandardError: [NSFileHandle fileHandleForWritingAtPath: log]];
  NS_DURING
    {
      [_task launch];
    }
  NS_HANDLER
    {
      DESTROY(_task);
      if (problem != NULL)
        {
          *problem = [localException reason];
        }
      return NO;
    }
  NS_ENDHANDLER
  _stopping = NO;
  ASSIGN(_input, [in fileHandleForWriting]);
  ASSIGN(_output, [out fileHandleForReading]);
  [[NSNotificationCenter defaultCenter] addObserver: self
                                           selector: @selector(outputArrived:)
                                               name: NSFileHandleReadCompletionNotification
                                             object: _output];
  [_output readInBackgroundAndNotifyForModes: _modes];
  return YES;
}

- (void)forget
{
  [[NSNotificationCenter defaultCenter] removeObserver: self name: NSFileHandleReadCompletionNotification object: _output];
  DESTROY(_input);
  DESTROY(_output);
  DESTROY(_task);
  [_pending setLength: 0];
}

- (void)handleLine: (NSData *)line
{
  id object = [line length] > 0 ? [NSJSONSerialization JSONObjectWithData: line options: 0 error: NULL] : nil;

  /* Anything else on stdout is a log line of a module, and replies to commands carry nothing we wait for. */
  if ([object isKindOfClass: [NSDictionary class]] && [[object objectForKey: @"event"] boolValue])
    {
      [_delegate callHelper: self didReceiveEvent: object];
    }
}

- (void)outputArrived: (NSNotification *)notification
{
  NSData *data = [[notification userInfo] objectForKey: NSFileHandleNotificationDataItem];
  const char *bytes;
  NSUInteger start = 0, i;

  if ([data length] == 0)
    {
      BOOL wanted = _stopping;
      int status;

      [_task waitUntilExit];
      status = [_task terminationStatus];
      [self forget];
      if (!wanted)
        {
          [_delegate callHelper: self didExitWithProblem:
            [NSString stringWithFormat: _(@"The call engine stopped unexpectedly (exit %d); see %@."), status,
                      [_directory stringByAppendingPathComponent: @"helper.log"]]];
        }
      return;
    }
  [_pending appendData: data];
  /* A line can end a call and with it this helper: keep both alive until all lines are handled. */
  RETAIN(self);
  while (_output != nil)
    {
      bytes = [_pending bytes];
      for (i = start; i < [_pending length] && bytes[i] != '\n'; i++)
        {
        }
      if (i >= [_pending length])
        {
          break;
        }
      [self handleLine: [_pending subdataWithRange: NSMakeRange(start, i - start)]];
      start = i + 1;
    }
  if (_output != nil)
    {
      [_pending replaceBytesInRange: NSMakeRange(0, start) withBytes: NULL length: 0];
      [_output readInBackgroundAndNotifyForModes: _modes];
    }
  RELEASE(self);
}

- (void)sendCommand: (NSString *)name parameters: (NSDictionary *)parameters
{
  NSMutableDictionary *command = [NSMutableDictionary dictionaryWithObject: name forKey: @"command"];
  NSMutableData *line;

  if (_input == nil)
    {
      return;
    }
  if (parameters != nil)
    {
      [command setObject: parameters forKey: @"params"];
    }
  [command setObject: [NSString stringWithFormat: @"%d", ++_token] forKey: @"token"];
  line = [NSMutableData dataWithData: [NSJSONSerialization dataWithJSONObject: command options: 0 error: NULL]];
  [line appendBytes: "\n" length: 1];
  NS_DURING
    {
      [_input writeData: line];
    }
  NS_HANDLER
    {
      /* The helper is gone; its end is reported through the output pipe. */
    }
  NS_ENDHANDLER
}

- (void)stop
{
  NSTask *task = _task;

  if (task == nil)
    {
      return;
    }
  _stopping = YES;
  /* The end of its input makes the helper hang up and quit; the signal is for one that hangs. */
  [_input closeFile];
  RETAIN(task);
  [self forget];
  [task terminate];
  RELEASE(task);
}

@end
