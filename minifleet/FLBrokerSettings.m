/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLBrokerSettings.h"
#import <GNUstepBase/GNUstep.h>
#import <fcntl.h>
#import <unistd.h>
#import <errno.h>
#import <string.h>
#import <sys/stat.h>
#import <arpa/inet.h>

NSString * const FLBrokerSettingsErrorDomain = @"FLBrokerSettingsErrorDomain";

static NSError *
FLSettingsError(NSString *text)
{
  return [NSError errorWithDomain: FLBrokerSettingsErrorDomain
                             code: 1
                         userInfo: [NSDictionary dictionaryWithObject: text forKey: NSLocalizedDescriptionKey]];
}

static NSString *
FLTrim(NSString *s)
{
  return [s stringByTrimmingCharactersInSet: [NSCharacterSet whitespaceCharacterSet]];
}

@implementation FLBrokerSettings

+ (NSString *)defaultPath
{
  return [NSHomeDirectory() stringByAppendingPathComponent: @"Library/ApplicationSupport/Fleet/mqtt.conf"];
}

- (id)init
{
  self = [super init];
  if (self != nil)
    {
      _host = @"";
      _user = @"";
      _password = @"";
      _CAFile = @"";
      _port = 8883;
      _usesTLS = YES;
    }
  return self;
}

- (void)dealloc
{
  RELEASE(_host);
  RELEASE(_user);
  RELEASE(_password);
  RELEASE(_CAFile);
  [super dealloc];
}

- (id)copyWithZone: (NSZone *)zone
{
  FLBrokerSettings *copy = [[FLBrokerSettings allocWithZone: zone] init];

  [copy setHost: _host];
  [copy setPort: _port];
  [copy setUser: _user];
  [copy setPassword: _password];
  [copy setUsesTLS: _usesTLS];
  [copy setCAFile: _CAFile];
  return copy;
}

+ (FLBrokerSettings *)settingsWithString: (NSString *)text error: (NSError **)error
{
  FLBrokerSettings *settings = AUTORELEASE([FLBrokerSettings new]);
  NSArray *lines = [text componentsSeparatedByString: @"\n"];
  NSUInteger i;

  for (i = 0; i < [lines count]; i++)
    {
      NSString *line = FLTrim([[lines objectAtIndex: i] stringByTrimmingCharactersInSet:
                                [NSCharacterSet characterSetWithCharactersInString: @"\r"]]);
      NSRange eq = [line rangeOfString: @"="];
      NSString *key, *value;

      if ([line length] == 0 || [line hasPrefix: @"#"] || eq.location == NSNotFound)
        {
          continue;
        }
      key = FLTrim([line substringToIndex: eq.location]);
      value = FLTrim([line substringFromIndex: NSMaxRange(eq)]);
      if ([key isEqualToString: @"host"])
        {
          [settings setHost: value];
        }
      else if ([key isEqualToString: @"port"])
        {
          NSScanner *scanner = [NSScanner scannerWithString: value];
          int port = 0;

          if (![scanner scanInt: &port] || ![scanner isAtEnd] || port < 1 || port > 65535)
            {
              if (error != NULL)
                {
                  *error = FLSettingsError(_(@"The port in the settings file is not a number from 1 to 65535."));
                }
              return nil;
            }
          [settings setPort: port];
        }
      else if ([key isEqualToString: @"user"])
        {
          [settings setUser: value];
        }
      else if ([key isEqualToString: @"password"])
        {
          [settings setPassword: value];
        }
      else if ([key isEqualToString: @"tls"])
        {
          [settings setUsesTLS: ![value isEqualToString: @"off"]];
        }
      else if ([key isEqualToString: @"cafile"])
        {
          [settings setCAFile: value];
        }
    }
  return settings;
}

+ (FLBrokerSettings *)settingsWithContentsOfFile: (NSString *)path error: (NSError **)error
{
  NSData *data = [NSData dataWithContentsOfFile: path];
  NSString *text;

  if (data == nil)
    {
      if (error != NULL)
        {
          *error = FLSettingsError(_(@"There is no settings file yet."));
        }
      return nil;
    }
  text = AUTORELEASE([[NSString alloc] initWithData: data encoding: NSUTF8StringEncoding]);
  if (text == nil)
    {
      if (error != NULL)
        {
          *error = FLSettingsError(_(@"The settings file is not UTF-8 text."));
        }
      return nil;
    }
  return [self settingsWithString: text error: error];
}

+ (BOOL)isLocalHost: (NSString *)host
{
  struct in_addr address;
  uint32_t a;

  if ([host isEqualToString: @"localhost"] || [host isEqualToString: @"::1"])
    {
      return YES;
    }
  if (inet_pton(AF_INET, [host UTF8String], &address) != 1)
    {
      return NO;
    }
  a = ntohl(address.s_addr);
  return (a >> 24) == 127 || (a >> 24) == 10 || (a >> 20) == ((172 << 4) | 1) || (a >> 16) == ((192 << 8) | 168);
}

- (NSString *)host { return _host; }
- (void)setHost: (NSString *)host { ASSIGNCOPY(_host, host != nil ? host : (NSString *)@""); }
- (NSInteger)port { return _port; }
- (void)setPort: (NSInteger)port { _port = port; }
- (NSString *)user { return _user; }
- (void)setUser: (NSString *)user { ASSIGNCOPY(_user, user != nil ? user : (NSString *)@""); }
- (NSString *)password { return _password; }
- (void)setPassword: (NSString *)password { ASSIGNCOPY(_password, password != nil ? password : (NSString *)@""); }
- (BOOL)usesTLS { return _usesTLS; }
- (void)setUsesTLS: (BOOL)flag { _usesTLS = flag; }
- (NSString *)CAFile { return _CAFile; }
- (void)setCAFile: (NSString *)path { ASSIGNCOPY(_CAFile, path != nil ? path : (NSString *)@""); }

- (NSString *)validationProblem
{
  if ([_host length] == 0)
    {
      return _(@"No broker is set. Enter the server in Preferences.");
    }
  if ([_host rangeOfCharacterFromSet: [NSCharacterSet whitespaceAndNewlineCharacterSet]].location != NSNotFound)
    {
      return _(@"The server name must not contain blanks.");
    }
  if (_port < 1 || _port > 65535)
    {
      return _(@"The port must be a number from 1 to 65535.");
    }
  if (!_usesTLS && ![FLBrokerSettings isLocalHost: _host])
    {
      /* The login would cross the internet readable by everyone on the way. */
      return _(@"A connection without TLS is accepted only to a broker in the local network.");
    }
  if ([_CAFile length] > 0 && ![[NSFileManager defaultManager] isReadableFileAtPath: _CAFile])
    {
      return _(@"The certificate authority file cannot be read.");
    }
  return nil;
}

- (NSString *)stringRepresentation
{
  NSMutableString *text = [NSMutableString string];

  [text appendString: @"# Fleet broker settings. Holds a password: keep the mode at 0600.\n"];
  [text appendFormat: @"host=%@\n", _host];
  [text appendFormat: @"port=%d\n", (int)_port];
  [text appendFormat: @"user=%@\n", _user];
  [text appendFormat: @"password=%@\n", _password];
  [text appendFormat: @"tls=%@\n", _usesTLS ? @"on" : @"off"];
  if ([_CAFile length] > 0)
    {
      [text appendFormat: @"cafile=%@\n", _CAFile];
    }
  return text;
}

- (BOOL)writeToFile: (NSString *)path error: (NSError **)error
{
  NSArray *values = [NSArray arrayWithObjects: _host, _user, _password, _CAFile, nil];
  NSString *directory = [path stringByDeletingLastPathComponent];
  NSString *temporary = [path stringByAppendingString: @".new"];
  NSData *data = [[self stringRepresentation] dataUsingEncoding: NSUTF8StringEncoding];
  NSUInteger i;
  int fd;
  const char *bytes = [data bytes];
  size_t left = [data length];
  BOOL ok = YES;

  for (i = 0; i < [values count]; i++)
    {
      NSString *value = [values objectAtIndex: i];

      if ([value rangeOfCharacterFromSet: [NSCharacterSet newlineCharacterSet]].location != NSNotFound)
        {
          if (error != NULL)
            {
              *error = FLSettingsError(_(@"A value with a line break cannot be stored."));
            }
          return NO;
        }
      /* The file is read line by line with the blanks around a value cut off: such a value would come back
         as another one. */
      if (![[value stringByTrimmingCharactersInSet: [NSCharacterSet whitespaceCharacterSet]] isEqualToString: value])
        {
          if (error != NULL)
            {
              *error = FLSettingsError(_(@"A value that begins or ends with a blank cannot be stored."));
            }
          return NO;
        }
    }
  if (![[NSFileManager defaultManager] fileExistsAtPath: directory])
    {
      NSDictionary *attributes = [NSDictionary dictionaryWithObject: [NSNumber numberWithInt: 0700]
                                                             forKey: NSFilePosixPermissions];
      if (![[NSFileManager defaultManager] createDirectoryAtPath: directory
                                     withIntermediateDirectories: YES
                                                      attributes: attributes
                                                           error: error])
        {
          return NO;
        }
    }
  /* Created with its final mode: the password must not be readable by others even for a moment. */
  unlink([temporary fileSystemRepresentation]);
  fd = open([temporary fileSystemRepresentation], O_WRONLY | O_CREAT | O_EXCL, 0600);
  if (fd < 0)
    {
      if (error != NULL)
        {
          *error = FLSettingsError([NSString stringWithFormat: _(@"The settings file cannot be written: %s"), strerror(errno)]);
        }
      return NO;
    }
  while (ok && left > 0)
    {
      ssize_t written = write(fd, bytes, left);

      if (written < 0 && errno == EINTR)
        {
          continue;
        }
      ok = written > 0;
      if (ok)
        {
          bytes += written;
          left -= (size_t)written;
        }
    }
  /* On the disk before it takes the old file's place: a crash must not leave an empty settings file. */
  ok = ok && fsync(fd) == 0;
  ok = (close(fd) == 0) && ok;
  if (!ok || rename([temporary fileSystemRepresentation], [path fileSystemRepresentation]) != 0)
    {
      if (error != NULL)
        {
          *error = FLSettingsError([NSString stringWithFormat: _(@"The settings file cannot be written: %s"), strerror(errno)]);
        }
      unlink([temporary fileSystemRepresentation]);
      return NO;
    }
  return YES;
}

- (NSString *)description
{
  /* Neither server nor login: descriptions end up in logs. */
  return [NSString stringWithFormat: @"<FLBrokerSettings %@, port %d, %@>",
                   [_host length] > 0 ? @"host set" : @"no host", (int)_port, _usesTLS ? @"TLS" : @"no TLS"];
}

@end
