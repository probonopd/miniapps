/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLCallMedia.h"
#import <GNUstepBase/GNUstep.h>

#include <errno.h>
#include <poll.h>
#include <stdint.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>

#define SDL_MAIN_HANDLED
#include <SDL.h>
#include <libavcodec/avcodec.h>
#include <libavdevice/avdevice.h>
#include <libavformat/avformat.h>
#include <libavutil/imgutils.h>
#include <libavutil/opt.h>
#include <libswscale/swscale.h>

enum { FLMediaMicrophone = 0, FLMediaSpeaker, FLMediaCamera, FLMediaDisplay, FLMediaCount };

static NSString * const FLMediaNames[FLMediaCount] = { @"mic", @"spk", @"cam", @"disp" };

/* An access unit of conversation video is some ten kilobytes; this only bounds a broken length field. */
static const uint32_t FLMediaUnitLimit = 8 * 1024 * 1024;
/* What every camera delivers uncompressed at full frame rate; larger sizes often come at 10 frames or less. */
static const int FLCameraWidth = 640;
static const int FLCameraHeight = 480;

typedef struct
{
  int listening[FLMediaCount];
  int connection[FLMediaCount];
  volatile int stop;
  volatile int microphoneMuted;
  volatile int speakerMuted;
  volatile int shapeWidth;
  volatile int shapeHeight;
  volatile int picturePending;
  volatile int ownPicturePending;
  int watchOnly;
  char camera[256];
} FLMediaContext;

/* The far end's picture is drawn as large as the window, this computer's own only as an inset: twice the
   inset's width keeps it sharp on a dense screen without converting the whole camera picture. */
static const int FLOwnPictureWidth = 352;

@interface FLCallMedia (Threads)
- (void)serve: (NSNumber *)which;
- (void)report: (NSString *)problem;
@end

static void FLDeliver(FLCallMedia *media, SEL selector, id object)
{
  /* A sheet or a menu being tracked must not freeze the picture. */
  [media performSelectorOnMainThread: selector
                          withObject: object
                       waitUntilDone: NO
                               modes: [NSArray arrayWithObjects: NSDefaultRunLoopMode, NSModalPanelRunLoopMode,
                                               NSEventTrackingRunLoopMode, nil]];
}

static NSBitmapImageRep *FLPictureFromFrame(struct SwsContext **scaler, const AVFrame *frame, int width, int height)
{
  NSBitmapImageRep *picture = AUTORELEASE([[NSBitmapImageRep alloc]
    initWithBitmapDataPlanes: NULL
                  pixelsWide: width
                  pixelsHigh: height
               bitsPerSample: 8
             samplesPerPixel: 3
                    hasAlpha: NO
                    isPlanar: NO
              colorSpaceName: NSDeviceRGBColorSpace
                 bytesPerRow: width * 3
                bitsPerPixel: 24]);
  uint8_t *planes[4] = { [picture bitmapData], NULL, NULL, NULL };
  int strides[4] = { (int)[picture bytesPerRow], 0, 0, 0 };

  *scaler = sws_getCachedContext(*scaler, frame->width, frame->height, frame->format, width, height,
                                 AV_PIX_FMT_RGB24, SWS_FAST_BILINEAR, NULL, NULL, NULL);
  if (*scaler == NULL || planes[0] == NULL)
    {
      return nil;
    }
  sws_scale(*scaler, (const uint8_t * const *)frame->data, frame->linesize, 0, frame->height, planes, strides);
  return picture;
}

static BOOL
FLReadFull(int fd, void *buffer, size_t length)
{
  uint8_t *p = buffer;

  while (length > 0)
    {
      ssize_t n = read(fd, p, length);

      if (n <= 0)
        {
          if (n < 0 && errno == EINTR)
            {
              continue;
            }
          return NO;
        }
      p += n;
      length -= (size_t)n;
    }
  return YES;
}

static BOOL
FLWriteFull(int fd, const void *buffer, size_t length)
{
  const uint8_t *p = buffer;

  while (length > 0)
    {
      /* A helper that has gone must end the call, not this program (no SIGPIPE). */
      ssize_t n = send(fd, p, length, MSG_NOSIGNAL);

      if (n <= 0)
        {
          if (n < 0 && errno == EINTR)
            {
              continue;
            }
          return NO;
        }
      p += n;
      length -= (size_t)n;
    }
  return YES;
}

/* The line the helper sends first on a socket: up to three numbers and, for the camera, a fourth. */
static int
FLReadHeader(int fd, unsigned values[4])
{
  char line[64];
  size_t n = 0;

  while (n < sizeof(line) - 1)
    {
      if (!FLReadFull(fd, line + n, 1))
        {
          return 0;
        }
      if (line[n] == '\n')
        {
          break;
        }
      n++;
    }
  line[n] = 0;
  return sscanf(line, "%u %u %u %u", &values[0], &values[1], &values[2], &values[3]);
}

static int64_t
FLMicroseconds(void)
{
  struct timespec t;

  clock_gettime(CLOCK_MONOTONIC, &t);
  return (int64_t)t.tv_sec * 1000000 + t.tv_nsec / 1000;
}

static void
FLPutHeader(uint8_t header[13], uint32_t length, BOOL key, int64_t microseconds)
{
  int i;

  header[0] = (uint8_t)(length >> 24);
  header[1] = (uint8_t)(length >> 16);
  header[2] = (uint8_t)(length >> 8);
  header[3] = (uint8_t)length;
  header[4] = key ? 1 : 0;
  for (i = 0; i < 8; i++)
    {
      header[5 + i] = (uint8_t)((uint64_t)microseconds >> (56 - 8 * i));
    }
}

#pragma mark - Sound

static void
FLServeSpeaker(FLCallMedia *media, FLMediaContext *ctx, int fd)
{
  unsigned v[4];
  SDL_AudioSpec want, have;
  SDL_AudioDeviceID device;
  size_t frame;
  uint8_t *buffer;

  if (FLReadHeader(fd, v) != 3 || v[0] == 0 || v[1] == 0 || v[2] == 0)
    {
      return;
    }
  memset(&want, 0, sizeof(want));
  want.freq = (int)v[0];
  want.format = AUDIO_S16LSB;
  want.channels = (Uint8)v[1];
  want.samples = (Uint16)(v[0] * v[2] / 1000);
  device = SDL_OpenAudioDevice(NULL, 0, &want, &have, 0);
  if (device == 0)
    {
      [media report: [NSString stringWithFormat: _(@"The loudspeaker cannot be opened: %s"), SDL_GetError()]];
      return;
    }
  frame = (size_t)(v[0] * v[2] / 1000) * v[1] * 2;
  buffer = malloc(frame);
  SDL_PauseAudioDevice(device, 0);
  while (!ctx->stop)
    {
      /* Pulled, not pushed: only what is about to be played is asked for, so that nothing queues up here
         and becomes the call's delay. */
      if (SDL_GetQueuedAudioSize(device) > 2 * frame)
        {
          usleep(v[2] * 500);
          continue;
        }
      if (!FLWriteFull(fd, "r", 1) || !FLReadFull(fd, buffer, frame))
        {
          break;
        }
      if (ctx->speakerMuted)
        {
          memset(buffer, 0, frame);
        }
      SDL_QueueAudio(device, buffer, (Uint32)frame);
    }
  SDL_CloseAudioDevice(device);
  free(buffer);
}

static void
FLServeMicrophone(FLCallMedia *media, FLMediaContext *ctx, int fd)
{
  unsigned v[4];
  SDL_AudioSpec want, have;
  SDL_AudioDeviceID device = 0;
  size_t frame;
  uint8_t *buffer;
  int64_t next;

  if (FLReadHeader(fd, v) != 3 || v[0] == 0 || v[1] == 0 || v[2] == 0)
    {
      return;
    }
  frame = (size_t)(v[0] * v[2] / 1000) * v[1] * 2;
  buffer = calloc(1, frame);
  if (!ctx->watchOnly)
    {
      memset(&want, 0, sizeof(want));
      want.freq = (int)v[0];
      want.format = AUDIO_S16LSB;
      want.channels = (Uint8)v[1];
      want.samples = (Uint16)(v[0] * v[2] / 1000);
      device = SDL_OpenAudioDevice(NULL, 1, &want, &have, 0);
      if (device == 0)
        {
          [media report: [NSString stringWithFormat: _(@"The microphone cannot be opened: %s"), SDL_GetError()]];
          free(buffer);
          return;
        }
      SDL_PauseAudioDevice(device, 0);
    }
  next = FLMicroseconds();
  while (!ctx->stop)
    {
      if (device == 0)
        {
          /* Watching only: silence at the pace of a microphone, with no recording device open. */
          int64_t now = FLMicroseconds();

          if (now < next)
            {
              usleep((useconds_t)(next - now));
            }
          next += (int64_t)v[2] * 1000;
        }
      else
        {
          if (SDL_GetQueuedAudioSize(device) < frame)
            {
              usleep(2000);
              continue;
            }
          SDL_DequeueAudio(device, buffer, (Uint32)frame);
          if (ctx->microphoneMuted)
            {
              memset(buffer, 0, frame);
            }
        }
      if (!FLWriteFull(fd, buffer, frame))
        {
          break;
        }
    }
  if (device != 0)
    {
      SDL_CloseAudioDevice(device);
    }
  free(buffer);
}

#pragma mark - Picture

static void
FLServeDisplay(FLCallMedia *media, FLMediaContext *ctx, int fd)
{
  const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_H264);
  AVCodecContext *decoder = codec != NULL ? avcodec_alloc_context3(codec) : NULL;
  AVPacket *packet = av_packet_alloc();
  AVFrame *frame = av_frame_alloc();
  struct SwsContext *scaler = NULL;
  uint8_t *unit = NULL;
  size_t capacity = 0;

  if (decoder != NULL)
    {
      /* A picture is shown as soon as it is decoded; frame threads would hold several back. */
      decoder->flags |= AV_CODEC_FLAG_LOW_DELAY;
      decoder->thread_type = FF_THREAD_SLICE;
    }
  if (decoder == NULL || avcodec_open2(decoder, codec, NULL) < 0)
    {
      [media report: _(@"This computer's libavcodec has no H.264 decoder.")];
    }
  else
    {
      while (!ctx->stop)
        {
          uint8_t header[13];
          uint32_t length;

          if (!FLReadFull(fd, header, sizeof(header)))
            {
              break;
            }
          length = ((uint32_t)header[0] << 24) | ((uint32_t)header[1] << 16) | ((uint32_t)header[2] << 8) | header[3];
          if (length == 0 || length > FLMediaUnitLimit)
            {
              break;
            }
          if (length + AV_INPUT_BUFFER_PADDING_SIZE > capacity)
            {
              capacity = length + AV_INPUT_BUFFER_PADDING_SIZE;
              unit = realloc(unit, capacity);
            }
          if (!FLReadFull(fd, unit, length))
            {
              break;
            }
          memset(unit + length, 0, AV_INPUT_BUFFER_PADDING_SIZE);
          packet->data = unit;
          packet->size = (int)length;
          if (avcodec_send_packet(decoder, packet) < 0)
            {
              /* The decoder lost track: the far end is asked for a keyframe. */
              FLWriteFull(fd, "k", 1);
              continue;
            }
          while (avcodec_receive_frame(decoder, frame) == 0)
            {
              /* The screen takes one picture at a time; while it still draws one, newer ones are skipped
                 rather than queued (a queue would put the picture behind the sound). */
              if (!ctx->picturePending && frame->width > 0 && frame->height > 0)
                {
                  NSAutoreleasePool *pool = [NSAutoreleasePool new];
                  NSBitmapImageRep *picture = FLPictureFromFrame(&scaler, frame, frame->width, frame->height);

                  if (picture != nil)
                    {
                      ctx->picturePending = 1;
                      FLDeliver(media, @selector(deliverPicture:), picture);
                    }
                  RELEASE(pool);
                }
              av_frame_unref(frame);
            }
        }
    }
  sws_freeContext(scaler);
  av_frame_free(&frame);
  av_packet_free(&packet);
  avcodec_free_context(&decoder);
  free(unit);
}

static int
FLCameraInterrupted(void *opaque)
{
  return ((FLMediaContext *)opaque)->stop;
}

/* The largest part of a width x height picture that has the shape shapeWidth : shapeHeight, in even numbers. */
static void
FLCropToShape(int width, int height, int shapeWidth, int shapeHeight, int *cropWidth, int *cropHeight)
{
  int w = width, h = height;

  if (shapeWidth > 0 && shapeHeight > 0)
    {
      h = (int)((int64_t)width * shapeHeight / shapeWidth);
      if (h > height)
        {
          h = height;
          w = (int)((int64_t)height * shapeWidth / shapeHeight);
        }
    }
  *cropWidth = w & ~1;
  *cropHeight = h & ~1;
}

static void
FLServeCamera(FLCallMedia *media, FLMediaContext *ctx, int fd)
{
  unsigned v[4];
  AVFormatContext *input = avformat_alloc_context();
  AVDictionary *options = NULL;
  const AVInputFormat *format;
  const AVCodec *decoderCodec, *encoderCodec;
  AVCodecContext *decoder = NULL, *encoder = NULL;
  AVPacket *packet = av_packet_alloc(), *coded = av_packet_alloc();
  AVFrame *raw = av_frame_alloc(), *planar = av_frame_alloc(), *cut = av_frame_alloc();
  struct SwsContext *scaler = NULL;
  struct SwsContext *ownScaler = NULL;
  NSString *problem = nil;
  char text[64];
  int width, height, cropWidth, cropHeight, fps;
  int64_t count = 0, start;

  if (FLReadHeader(fd, v) != 4 || v[0] == 0 || v[1] == 0 || v[2] == 0 || v[3] == 0)
    {
      goto done;
    }
  fps = (int)v[2];
  avdevice_register_all();
  format = av_find_input_format("v4l2");
  if (format == NULL)
    {
      problem = _(@"This computer's libavdevice cannot read cameras (no v4l2 input).");
      goto done;
    }
  snprintf(text, sizeof(text), "%dx%d", FLCameraWidth, FLCameraHeight);
  av_dict_set(&options, "video_size", text, 0);
  snprintf(text, sizeof(text), "%d", fps);
  av_dict_set(&options, "framerate", text, 0);
  input->interrupt_callback.callback = FLCameraInterrupted;
  input->interrupt_callback.opaque = ctx;
  if (avformat_open_input(&input, ctx->camera, format, &options) < 0)
    {
      problem = [NSString stringWithFormat: _(@"The camera %s cannot be opened (in use by another program?)."), ctx->camera];
      goto done;
    }
  if (avformat_find_stream_info(input, NULL) < 0 || input->nb_streams < 1)
    {
      problem = [NSString stringWithFormat: _(@"The camera %s delivers no picture."), ctx->camera];
      goto done;
    }
  decoderCodec = avcodec_find_decoder(input->streams[0]->codecpar->codec_id);
  decoder = decoderCodec != NULL ? avcodec_alloc_context3(decoderCodec) : NULL;
  if (decoder == NULL || avcodec_parameters_to_context(decoder, input->streams[0]->codecpar) < 0
      || avcodec_open2(decoder, decoderCodec, NULL) < 0)
    {
      problem = [NSString stringWithFormat: _(@"The camera %s delivers a format that cannot be read."), ctx->camera];
      goto done;
    }
  width = decoder->width;
  height = decoder->height;
  /* Between devices the sender cuts its picture to the receiver's screen shape; without one, to the shape
     the helper was configured with. */
  FLCropToShape(width, height, ctx->shapeWidth > 0 ? ctx->shapeWidth : (int)v[0],
                ctx->shapeHeight > 0 ? ctx->shapeHeight : (int)v[1], &cropWidth, &cropHeight);
  if (cropWidth < 16 || cropHeight < 16)
    {
      problem = [NSString stringWithFormat: _(@"The camera %s delivers no picture."), ctx->camera];
      goto done;
    }

  encoderCodec = avcodec_find_encoder_by_name("libx264");
  encoder = encoderCodec != NULL ? avcodec_alloc_context3(encoderCodec) : NULL;
  if (encoder == NULL)
    {
      problem = _(@"This computer's libavcodec has no H.264 encoder (libx264).");
      goto done;
    }
  encoder->width = cropWidth;
  encoder->height = cropHeight;
  encoder->pix_fmt = AV_PIX_FMT_YUV420P;
  encoder->time_base = (AVRational){ 1, fps };
  encoder->framerate = (AVRational){ fps, 1 };
  encoder->gop_size = fps * 2;
  encoder->max_b_frames = 0;
  /* A constant bit rate, as on the devices: an encoder that sends more than agreed fills the sender's queue
     and puts the picture seconds behind the sound. */
  encoder->bit_rate = v[3];
  encoder->rc_max_rate = v[3];
  encoder->rc_buffer_size = (int)(v[3] / 2);
  av_opt_set(encoder->priv_data, "preset", "veryfast", 0);
  av_opt_set(encoder->priv_data, "tune", "zerolatency", 0);
  /* Constrained baseline is what the devices' hardware decoders and the helper's SDP agree on. */
  av_opt_set(encoder->priv_data, "profile", "baseline", 0);
  if (avcodec_open2(encoder, encoderCodec, NULL) < 0)
    {
      problem = _(@"The H.264 encoder (libx264) cannot be started.");
      goto done;
    }
  planar->format = AV_PIX_FMT_YUV420P;
  planar->width = width;
  planar->height = height;
  if (av_frame_get_buffer(planar, 0) < 0)
    {
      goto done;
    }

  start = FLMicroseconds();
  while (!ctx->stop)
    {
      char asked[16];
      BOOL key = NO;
      ssize_t n;

      if (av_read_frame(input, packet) < 0)
        {
          if (!ctx->stop)
            {
              problem = [NSString stringWithFormat: _(@"The camera %s stopped delivering pictures."), ctx->camera];
            }
          break;
        }
      if (avcodec_send_packet(decoder, packet) < 0)
        {
          av_packet_unref(packet);
          continue;
        }
      av_packet_unref(packet);
      /* The helper asks for a keyframe with a 'k' when the far end lost packets. */
      while ((n = recv(fd, asked, sizeof(asked), MSG_DONTWAIT)) > 0)
        {
          key = key || memchr(asked, 'k', (size_t)n) != NULL;
        }
      if (n == 0)
        {
          break;
        }
      while (avcodec_receive_frame(decoder, raw) == 0)
        {
          int x = ((width - cropWidth) / 2) & ~1, y = ((height - cropHeight) / 2) & ~1;

          scaler = sws_getCachedContext(scaler, raw->width, raw->height, raw->format, width, height,
                                        AV_PIX_FMT_YUV420P, SWS_FAST_BILINEAR, NULL, NULL, NULL);
          if (scaler == NULL || av_frame_make_writable(planar) < 0)
            {
              av_frame_unref(raw);
              continue;
            }
          sws_scale(scaler, (const uint8_t * const *)raw->data, raw->linesize, 0, raw->height,
                    planar->data, planar->linesize);
          av_frame_unref(raw);
          /* The middle of the picture, by pointing into it: nothing is copied for the cut. */
          cut->format = AV_PIX_FMT_YUV420P;
          cut->width = cropWidth;
          cut->height = cropHeight;
          cut->data[0] = planar->data[0] + y * planar->linesize[0] + x;
          cut->data[1] = planar->data[1] + (y / 2) * planar->linesize[1] + x / 2;
          cut->data[2] = planar->data[2] + (y / 2) * planar->linesize[2] + x / 2;
          cut->linesize[0] = planar->linesize[0];
          cut->linesize[1] = planar->linesize[1];
          cut->linesize[2] = planar->linesize[2];
          cut->pts = count++;
          /* What the far end gets is what is shown here: the same cut, taken before it is coded. */
          if (!ctx->ownPicturePending)
            {
              NSAutoreleasePool *pool = [NSAutoreleasePool new];
              int ownWidth = MIN(FLOwnPictureWidth, cropWidth);
              NSBitmapImageRep *picture = FLPictureFromFrame(&ownScaler, cut, ownWidth, ownWidth * cropHeight / cropWidth);

              if (picture != nil)
                {
                  ctx->ownPicturePending = 1;
                  FLDeliver(media, @selector(deliverOwnPicture:), picture);
                }
              RELEASE(pool);
            }
          cut->pict_type = key ? AV_PICTURE_TYPE_I : AV_PICTURE_TYPE_NONE;
          key = NO;
          if (avcodec_send_frame(encoder, cut) < 0)
            {
              continue;
            }
          while (avcodec_receive_packet(encoder, coded) == 0)
            {
              uint8_t header[13];
              BOOL sent;

              FLPutHeader(header, (uint32_t)coded->size, (coded->flags & AV_PKT_FLAG_KEY) != 0, FLMicroseconds() - start);
              sent = FLWriteFull(fd, header, sizeof(header)) && FLWriteFull(fd, coded->data, (size_t)coded->size);
              av_packet_unref(coded);
              if (!sent)
                {
                  goto done;
                }
            }
        }
    }

done:
  if (problem != nil)
    {
      [media report: problem];
    }
  av_dict_free(&options);
  sws_freeContext(scaler);
  sws_freeContext(ownScaler);
  av_frame_free(&raw);
  av_frame_free(&planar);
  av_frame_free(&cut);
  av_packet_free(&packet);
  av_packet_free(&coded);
  avcodec_free_context(&decoder);
  avcodec_free_context(&encoder);
  avformat_close_input(&input);
}

#pragma mark -

@implementation FLCallMedia

- (id)initWithDirectory: (NSString *)directory watchOnly: (BOOL)watchOnly
{
  self = [super init];
  if (self != nil)
    {
      _directory = [directory copy];
      _watchOnly = watchOnly;
      _threads = [[NSConditionLock alloc] initWithCondition: 0];
    }
  return self;
}

- (void)dealloc
{
  [self stop];
  RELEASE(_directory);
  RELEASE(_threads);
  [super dealloc];
}

- (void)setDelegate: (id <FLCallMediaDelegate>)delegate
{
  _delegate = delegate;
}

- (NSString *)pathOf: (int)which
{
  return [_directory stringByAppendingPathComponent: FLMediaNames[which]];
}

- (NSString *)microphonePath
{
  return [self pathOf: FLMediaMicrophone];
}

- (NSString *)speakerPath
{
  return [self pathOf: FLMediaSpeaker];
}

- (NSString *)cameraPath
{
  return [self pathOf: FLMediaCamera];
}

- (NSString *)displayPath
{
  return [self pathOf: FLMediaDisplay];
}

- (void)closeSocketsOf: (FLMediaContext *)ctx
{
  int i;

  for (i = 0; i < FLMediaCount; i++)
    {
      if (ctx->listening[i] >= 0)
        {
          close(ctx->listening[i]);
          unlink([[self pathOf: i] fileSystemRepresentation]);
        }
    }
}

- (BOOL)startWithProblem: (NSString **)problem
{
  FLMediaContext *ctx;
  NSString *camera = [[NSUserDefaults standardUserDefaults] stringForKey: @"FLCallCamera"];
  NSString *failure = nil;
  int i;

  if (_context != NULL)
    {
      return YES;
    }
  ctx = calloc(1, sizeof(FLMediaContext));
  ctx->watchOnly = _watchOnly;
  snprintf(ctx->camera, sizeof(ctx->camera), "%s", [camera length] > 0 ? [camera fileSystemRepresentation] : "/dev/video0");
  for (i = 0; i < FLMediaCount; i++)
    {
      ctx->listening[i] = -1;
      ctx->connection[i] = -1;
    }
  for (i = 0; i < FLMediaCount && failure == nil; i++)
    {
      struct sockaddr_un address;
      const char *path = [[self pathOf: i] fileSystemRepresentation];

      memset(&address, 0, sizeof(address));
      address.sun_family = AF_UNIX;
      if (strlen(path) >= sizeof(address.sun_path))
        {
          failure = [NSString stringWithFormat: _(@"The folder %@ has too long a name for the call engine's sockets."), _directory];
          break;
        }
      strcpy(address.sun_path, path);
      /* Left behind by a Fleet that was killed during a call. */
      unlink(path);
      ctx->listening[i] = socket(AF_UNIX, SOCK_STREAM, 0);
      if (ctx->listening[i] < 0
          || bind(ctx->listening[i], (struct sockaddr *)&address, sizeof(address)) < 0
          || chmod(path, 0600) < 0
          || listen(ctx->listening[i], 2) < 0)
        {
          failure = [NSString stringWithFormat: _(@"Cannot make the call engine's sockets in %@: %s"), _directory, strerror(errno)];
        }
    }
  /* Sound only; SDL must not take over this program's signals. */
  SDL_SetHint(SDL_HINT_NO_SIGNAL_HANDLERS, "1");
  if (failure == nil && SDL_InitSubSystem(SDL_INIT_AUDIO) != 0)
    {
      failure = [NSString stringWithFormat: _(@"The sound system cannot be started: %s"), SDL_GetError()];
    }
  if (failure != nil)
    {
      [self closeSocketsOf: ctx];
      free(ctx);
      if (problem != NULL)
        {
          *problem = failure;
        }
      return NO;
    }
  _context = ctx;
  [_threads lock];
  [_threads unlockWithCondition: FLMediaCount];
  for (i = 0; i < FLMediaCount; i++)
    {
      [NSThread detachNewThreadSelector: @selector(serve:) toTarget: self withObject: [NSNumber numberWithInt: i]];
    }
  return YES;
}

- (void)serve: (NSNumber *)which
{
  NSAutoreleasePool *pool = [NSAutoreleasePool new];
  FLMediaContext *ctx = _context;
  int index = [which intValue];

  while (!ctx->stop)
    {
      struct pollfd waiting = { ctx->listening[index], POLLIN, 0 };
      int fd;

      /* A short wait instead of a blocking accept: closing a listening socket does not wake accept
         everywhere. */
      if (poll(&waiting, 1, 200) <= 0)
        {
          continue;
        }
      fd = accept(ctx->listening[index], NULL, NULL);
      if (fd < 0)
        {
          continue;
        }
      ctx->connection[index] = fd;
      switch (index)
        {
          case FLMediaMicrophone:
            FLServeMicrophone(self, ctx, fd);
            break;
          case FLMediaSpeaker:
            FLServeSpeaker(self, ctx, fd);
            break;
          case FLMediaCamera:
            /* Watching only: the socket is taken, the camera stays closed and nothing is sent. */
            if (ctx->watchOnly)
              {
                char unused[64];

                while (!ctx->stop && read(fd, unused, sizeof(unused)) > 0)
                  {
                  }
              }
            else
              {
                FLServeCamera(self, ctx, fd);
              }
            break;
          default:
            FLServeDisplay(self, ctx, fd);
            break;
        }
      ctx->connection[index] = -1;
      close(fd);
    }
  RELEASE(pool);
  [_threads lock];
  [_threads unlockWithCondition: [_threads condition] - 1];
}

- (void)report: (NSString *)problem
{
  [self performSelectorOnMainThread: @selector(deliverProblem:) withObject: problem waitUntilDone: NO];
}

- (void)deliverProblem: (NSString *)problem
{
  if (_context != NULL)
    {
      [_delegate callMedia: self didFailWithProblem: problem];
    }
}

- (void)deliverPicture: (NSBitmapImageRep *)picture
{
  FLMediaContext *ctx = _context;

  if (ctx != NULL)
    {
      [_delegate callMedia: self didDecodePicture: picture];
      ctx->picturePending = 0;
    }
}

- (void)deliverOwnPicture: (NSBitmapImageRep *)picture
{
  FLMediaContext *ctx = _context;

  if (ctx != NULL)
    {
      [_delegate callMedia: self didCapturePicture: picture];
      ctx->ownPicturePending = 0;
    }
}

- (void)stop
{
  FLMediaContext *ctx = _context;
  int i;

  if (ctx == NULL)
    {
      return;
    }
  ctx->stop = 1;
  for (i = 0; i < FLMediaCount; i++)
    {
      int fd = ctx->connection[i];

      /* Wakes a thread that waits for the helper on this connection. */
      if (fd >= 0)
        {
          shutdown(fd, SHUT_RDWR);
        }
    }
  [_threads lockWhenCondition: 0];
  [_threads unlock];
  _context = NULL;
  [self closeSocketsOf: ctx];
  SDL_QuitSubSystem(SDL_INIT_AUDIO);
  free(ctx);
}

- (void)setMicrophoneMuted: (BOOL)muted
{
  if (_context != NULL)
    {
      ((FLMediaContext *)_context)->microphoneMuted = muted;
    }
}

- (void)setSpeakerMuted: (BOOL)muted
{
  if (_context != NULL)
    {
      ((FLMediaContext *)_context)->speakerMuted = muted;
    }
}

- (void)setPictureShape: (NSSize)shape
{
  if (_context != NULL)
    {
      ((FLMediaContext *)_context)->shapeWidth = (int)shape.width;
      ((FLMediaContext *)_context)->shapeHeight = (int)shape.height;
    }
}

@end
