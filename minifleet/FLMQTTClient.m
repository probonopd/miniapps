/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLMQTTClient.h"
#import <GNUstepBase/GNUstep.h>
#import <mosquitto.h>
#import <pthread.h>
#import <unistd.h>
#import <fcntl.h>
#import <stdlib.h>
#import <string.h>
#import <errno.h>
#import <signal.h>
#import <time.h>

enum {
  FLEventConnected = 1,
  FLEventRefused,          /* code: CONNACK return code */
  FLEventFailed,           /* code: libmosquitto error */
  FLEventSubscriptionRefused,
  FLEventMessage
};

typedef struct FLEvent {
  struct FLEvent *next;
  int type;
  int code;
  char *topic;
  void *payload;
  int length;
  int retained;
} FLEvent;

/*
 * Shared between the main thread and the network thread. The network thread frees it when it ends, which
 * it does only after the main thread set `stop` and thereby promised not to touch it again.
 */
typedef struct {
  struct mosquitto *mosq;
  pthread_mutex_t lock;
  FLEvent *head;
  FLEvent *tail;
  int wakeWrite;
  volatile int stop;
  char *host;
  int port;
  char **filters;
  int filterCount;
  int backoff;
  time_t connectedAt;
} FLContext;

static const int FLKeepAliveSeconds = 60;
static const int FLBackoffMaxSeconds = 60;
/* A broker that accepts and drops us at once (a full client limit, a second login) must not be asked every
   second: only a connection that held this long counts as having worked. */
static const int FLStableSeconds = 30;

static void
FLPush(FLContext *ctx, int type, int code, const struct mosquitto_message *message)
{
  FLEvent *event = calloc(1, sizeof(FLEvent));
  char byte = 1;

  if (event == NULL)
    {
      abort();
    }
  event->type = type;
  event->code = code;
  if (message != NULL)
    {
      event->topic = strdup(message->topic);
      event->length = message->payloadlen;
      event->payload = malloc(message->payloadlen > 0 ? message->payloadlen : 1);
      if (event->topic == NULL || event->payload == NULL)
        {
          abort();
        }
      memcpy(event->payload, message->payload, message->payloadlen);
      event->retained = message->retain ? 1 : 0;
    }
  pthread_mutex_lock(&ctx->lock);
  if (ctx->tail != NULL)
    {
      ctx->tail->next = event;
    }
  else
    {
      ctx->head = event;
    }
  ctx->tail = event;
  pthread_mutex_unlock(&ctx->lock);
  /* The pipe is not blocking: when it is full a wake-up is pending already, which is all that is needed. */
  /* EPIPE: the main thread stopped the client and closed its end; this thread ends at its next check. */
  if (write(ctx->wakeWrite, &byte, 1) < 0 && errno != EAGAIN && errno != EPIPE)
    {
      abort();
    }
}

static void
FLOnConnect(struct mosquitto *mosq, void *user, int code)
{
  FLContext *ctx = user;
  int i;

  if (code != 0)
    {
      FLPush(ctx, FLEventRefused, code, NULL);
      return;
    }
  ctx->connectedAt = time(NULL);
  FLPush(ctx, FLEventConnected, 0, NULL);
  /* On every connect: a clean session forgets its subscriptions. */
  for (i = 0; i < ctx->filterCount; i++)
    {
      if (mosquitto_subscribe(mosq, NULL, ctx->filters[i], 0) != MOSQ_ERR_SUCCESS)
        {
          FLPush(ctx, FLEventSubscriptionRefused, 0, NULL);
        }
    }
}

static void
FLOnSubscribe(struct mosquitto *mosq, void *user, int mid, int count, const int *granted)
{
  int i;

  for (i = 0; i < count; i++)
    {
      if (granted[i] == 128)
        {
          FLPush(user, FLEventSubscriptionRefused, 0, NULL);
        }
    }
}

static void
FLOnMessage(struct mosquitto *mosq, void *user, const struct mosquitto_message *message)
{
  FLPush(user, FLEventMessage, 0, message);
}

static void
FLPause(FLContext *ctx)
{
  int tenths;

  for (tenths = ctx->backoff * 10; tenths > 0 && !ctx->stop; tenths--)
    {
      usleep(100000);
    }
  ctx->backoff = ctx->backoff * 2 > FLBackoffMaxSeconds ? FLBackoffMaxSeconds : ctx->backoff * 2;
}

static void *
FLNetworkThread(void *argument)
{
  FLContext *ctx = argument;
  FLEvent *event;
  int i;

  while (!ctx->stop)
    {
      int rc = mosquitto_connect(ctx->mosq, ctx->host, ctx->port, FLKeepAliveSeconds);

      while (rc == MOSQ_ERR_SUCCESS && !ctx->stop)
        {
          /* Read below; a value left over from an earlier call must not be taken for this one's. */
          errno = 0;
          rc = mosquitto_loop(ctx->mosq, 200, 1);
        }
      if (ctx->stop)
        {
          break;
        }
      /* The TLS handshake is finished inside mosquitto_loop(), which reports its failure (a certificate that
         is not trusted or is for another name) only as a protocol error in errno. */
      if (rc == MOSQ_ERR_ERRNO && errno == EPROTO)
        {
          rc = MOSQ_ERR_TLS;
        }
      if (ctx->connectedAt != 0 && time(NULL) - ctx->connectedAt >= FLStableSeconds)
        {
          ctx->backoff = 1;
        }
      ctx->connectedAt = 0;
      FLPush(ctx, FLEventFailed, rc, NULL);
      FLPause(ctx);
    }
  mosquitto_disconnect(ctx->mosq);
  mosquitto_destroy(ctx->mosq);
  close(ctx->wakeWrite);
  while ((event = ctx->head) != NULL)
    {
      ctx->head = event->next;
      free(event->topic);
      free(event->payload);
      free(event);
    }
  for (i = 0; i < ctx->filterCount; i++)
    {
      free(ctx->filters[i]);
    }
  free(ctx->filters);
  free(ctx->host);
  pthread_mutex_destroy(&ctx->lock);
  free(ctx);
  return NULL;
}

@implementation FLMQTTClient

+ (void)initialize
{
  if (self == [FLMQTTClient class])
    {
      mosquitto_lib_init();
      /* A write to a broker or a pipe that went away must come back as an error, not end the app. */
      signal(SIGPIPE, SIG_IGN);
    }
}

- (id)initWithSettings: (FLBrokerSettings *)settings filters: (NSArray *)filters
{
  self = [super init];
  if (self != nil)
    {
      _settings = [settings copy];
      _filters = [filters copy];
    }
  return self;
}

- (void)dealloc
{
  /* Whoever releases us last may be going away itself. */
  _delegate = nil;
  [self stop];
  RELEASE(_settings);
  RELEASE(_filters);
  RELEASE(_modes);
  [super dealloc];
}

- (void)setDelegate: (id <FLMQTTClientDelegate>)delegate
{
  _delegate = delegate;
}

- (void)setRunLoopModes: (NSArray *)modes
{
  ASSIGNCOPY(_modes, modes);
}

- (FLClientState)state
{
  return _state;
}

- (void)setState: (FLClientState)state
{
  if (_state != state)
    {
      _state = state;
      [_delegate clientDidChangeState: self];
    }
}

- (void)waitForEvents
{
  if (_modes != nil)
    {
      [_wake readInBackgroundAndNotifyForModes: _modes];
    }
  else
    {
      [_wake readInBackgroundAndNotify];
    }
}

- (NSString *)configureMosquitto: (struct mosquitto *)mosq
{
  int rc;

  mosquitto_int_option(mosq, MOSQ_OPT_PROTOCOL_VERSION, MQTT_PROTOCOL_V311);
  /* Publishes come from the main thread while the network thread sits in mosquitto_loop(). */
  mosquitto_threaded_set(mosq, true);
  if ([[_settings user] length] > 0)
    {
      rc = mosquitto_username_pw_set(mosq, [[_settings user] UTF8String], [[_settings password] UTF8String]);
      if (rc != MOSQ_ERR_SUCCESS)
        {
          return [NSString stringWithUTF8String: mosquitto_strerror(rc)];
        }
    }
  if ([_settings usesTLS])
    {
      if ([[_settings CAFile] length] > 0)
        {
          rc = mosquitto_tls_set(mosq, [[_settings CAFile] fileSystemRepresentation], NULL, NULL, NULL, NULL);
        }
      else
        {
          /* The system's certificate store, wherever this operating system keeps it. */
          rc = mosquitto_int_option(mosq, MOSQ_OPT_TLS_USE_OS_CERTS, 1);
        }
      if (rc == MOSQ_ERR_SUCCESS)
        {
          /* 1 is SSL_VERIFY_PEER. The host name check stays on: mosquitto_tls_insecure_set() is never called. */
          rc = mosquitto_tls_opts_set(mosq, 1, NULL, NULL);
        }
      if (rc != MOSQ_ERR_SUCCESS)
        {
          return _(@"TLS could not be set up. Check the certificate authority file.");
        }
    }
  return nil;
}

- (BOOL)startWithProblem: (NSString **)problem
{
  NSString *trouble = [_settings validationProblem];
  FLContext *ctx;
  int fds[2];
  pthread_t thread;
  pthread_attr_t attributes;
  NSUInteger i;

  if (_context != NULL)
    {
      return YES;
    }
  if (trouble == nil)
    {
      ctx = calloc(1, sizeof(FLContext));
      if (ctx == NULL || pipe(fds) != 0)
        {
          abort();
        }
      fcntl(fds[1], F_SETFL, fcntl(fds[1], F_GETFL) | O_NONBLOCK);
      fcntl(fds[0], F_SETFD, FD_CLOEXEC);
      fcntl(fds[1], F_SETFD, FD_CLOEXEC);
      pthread_mutex_init(&ctx->lock, NULL);
      ctx->wakeWrite = fds[1];
      ctx->backoff = 1;
      ctx->host = strdup([[_settings host] UTF8String]);
      ctx->port = (int)[_settings port];
      ctx->filterCount = (int)[_filters count];
      ctx->filters = calloc([_filters count] + 1, sizeof(char *));
      for (i = 0; i < [_filters count]; i++)
        {
          ctx->filters[i] = strdup([[_filters objectAtIndex: i] UTF8String]);
        }
      /* No client id: the library makes a random one, so two Fleet windows do not throw each other out. */
      ctx->mosq = mosquitto_new(NULL, true, ctx);
      if (ctx->mosq == NULL)
        {
          abort();
        }
      trouble = [self configureMosquitto: ctx->mosq];
      if (trouble == nil)
        {
          mosquitto_connect_callback_set(ctx->mosq, FLOnConnect);
          mosquitto_subscribe_callback_set(ctx->mosq, FLOnSubscribe);
          mosquitto_message_callback_set(ctx->mosq, FLOnMessage);
          _wake = [[NSFileHandle alloc] initWithFileDescriptor: fds[0] closeOnDealloc: YES];
          [[NSNotificationCenter defaultCenter] addObserver: self
                                                   selector: @selector(wake:)
                                                       name: NSFileHandleReadCompletionNotification
                                                     object: _wake];
          [self waitForEvents];
          _context = ctx;
          pthread_attr_init(&attributes);
          /* Detached: a connection attempt can block for minutes, and closing the window must not wait for it. */
          pthread_attr_setdetachstate(&attributes, PTHREAD_CREATE_DETACHED);
          if (pthread_create(&thread, &attributes, FLNetworkThread, ctx) != 0)
            {
              abort();
            }
          pthread_attr_destroy(&attributes);
          [self setState: FLClientStateConnecting];
          return YES;
        }
      mosquitto_destroy(ctx->mosq);
      close(fds[0]);
      close(fds[1]);
      pthread_mutex_destroy(&ctx->lock);
      for (i = 0; i < [_filters count]; i++)
        {
          free(ctx->filters[i]);
        }
      free(ctx->filters);
      free(ctx->host);
      free(ctx);
    }
  if (problem != NULL)
    {
      *problem = trouble;
    }
  return NO;
}

- (void)stop
{
  if (_context != NULL)
    {
      ((FLContext *)_context)->stop = 1;
      _context = NULL;
      [[NSNotificationCenter defaultCenter] removeObserver: self
                                                      name: NSFileHandleReadCompletionNotification
                                                    object: _wake];
      DESTROY(_wake);
      [self setState: FLClientStateStopped];
    }
}

- (NSString *)problemForError: (int)code
{
  switch (code)
    {
      case MOSQ_ERR_EAI:
        return _(@"The broker's name could not be found. Check the server and the network.");
      case MOSQ_ERR_TLS:
        return _(@"No secure connection: the broker's certificate was not accepted.");
      case MOSQ_ERR_ERRNO:
        return _(@"The broker cannot be reached.");
      case MOSQ_ERR_CONN_LOST:
      case MOSQ_ERR_NO_CONN:
      case MOSQ_ERR_KEEPALIVE:
        return _(@"The connection to the broker was lost.");
      default:
        return [NSString stringWithFormat: _(@"Connection problem: %s"), mosquitto_strerror(code)];
    }
}

- (void)deliver: (FLEvent *)event
{
  switch (event->type)
    {
      case FLEventConnected:
        _refused = NO;
        [self setState: FLClientStateConnected];
        break;
      case FLEventRefused:
        _refused = YES;
        [self setState: FLClientStateConnecting];
        /* 4 and 5 are MQTT 3.1.1's "bad user name or password" and "not authorized". */
        [_delegate client: self didFailWithProblem: (event->code == 4 || event->code == 5)
                     ? _(@"The broker refused the login. Check user name and password.")
                     : [NSString stringWithFormat: _(@"The broker refused the connection: %s"),
                                 mosquitto_connack_string(event->code)]];
        break;
      case FLEventFailed:
        {
          /* After a refusal the connection ends, which the library reports as well (as refused or as lost,
             whoever closes first); "refused", with its reason, is the better message to keep. */
          BOOL wasRefused = _refused
            && (event->code == MOSQ_ERR_CONN_REFUSED || event->code == MOSQ_ERR_CONN_LOST);

          _refused = NO;
          [self setState: FLClientStateConnecting];
          if (!wasRefused)
            {
              [_delegate client: self didFailWithProblem: [self problemForError: event->code]];
            }
          break;
        }
      case FLEventSubscriptionRefused:
        [_delegate client: self didFailWithProblem:
                     _(@"The broker refused a subscription: some devices may be missing.")];
        break;
      case FLEventMessage:
        {
          NSString *topic = [NSString stringWithUTF8String: event->topic];

          if (topic != nil)
            {
              [_delegate client: self didReceiveMessage:
                [FLMessage messageWithTopic: topic
                                    payload: [NSData dataWithBytes: event->payload length: event->length]
                                   retained: event->retained != 0
                                       date: [NSDate date]]];
            }
          break;
        }
    }
}

- (void)wake: (NSNotification *)notification
{
  FLContext *ctx = _context;
  FLEvent *event;

  if (ctx == NULL)
    {
      return;
    }
  pthread_mutex_lock(&ctx->lock);
  event = ctx->head;
  ctx->head = NULL;
  ctx->tail = NULL;
  pthread_mutex_unlock(&ctx->lock);
  /* The delegate may stop the client from inside a call; what was taken from the queue is ours either way. */
  RETAIN(self);
  while (event != NULL)
    {
      FLEvent *next = event->next;

      if (_context != NULL)
        {
          [self deliver: event];
        }
      free(event->topic);
      free(event->payload);
      free(event);
      event = next;
    }
  if (_context != NULL)
    {
      [self waitForEvents];
    }
  RELEASE(self);
}

- (BOOL)publish: (FLCommand *)command problem: (NSString **)problem
{
  FLContext *ctx = _context;
  int rc;

  if (ctx == NULL || _state != FLClientStateConnected)
    {
      if (problem != NULL)
        {
          *problem = _(@"Not connected to the broker.");
        }
      return NO;
    }
  /* QoS 0: the library keeps an unconfirmed QoS 1 message and sends it again after a reconnect, and a
     "power off" that arrives minutes after the click is worse than one that is lost and reported. */
  rc = mosquitto_publish(ctx->mosq, NULL, [[command topic] UTF8String], (int)[[command payload] length],
                         [[command payload] bytes], 0, [command isRetained]);
  if (rc != MOSQ_ERR_SUCCESS)
    {
      if (problem != NULL)
        {
          *problem = [NSString stringWithFormat: _(@"The command could not be sent: %s"), mosquitto_strerror(rc)];
        }
      return NO;
    }
  return YES;
}

@end
