/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLCallWindowController.h"
#import "FLCallSetup.h"
#import "FLMetrics.h"
#import "FLPane.h"
#import <GNUstepBase/GNUstep.h>

NSString * const FLCallWindowDidCloseNotification = @"FLCallWindowDidCloseNotification";

/* 16:9, the shape asked of the device's camera (FLCall's screen). */
static const CGFloat FLCallPictureWidth = 800.0;
/* The same place and size as in the minicall app, so that both ends look alike. */
static const CGFloat FLCallOwnPictureWidth = 176.0;
static const CGFloat FLCallOwnPictureMargin = 12.0;
/* Kept across calls: who finds the own picture distracting switches it off once. */
static NSString * const FLCallShowOwnPictureKey = @"FLCallShowOwnPicture";

static BOOL FLCallShowsOwnPicture(void)
{
  id stored = [[NSUserDefaults standardUserDefaults] objectForKey: FLCallShowOwnPictureKey];

  return stored == nil || [stored boolValue];
}
static const CGFloat FLCallPictureHeight = 450.0;
/* minicall's default STUN server (Settings.java). */
static NSString * const FLCallSTUN = @"stun.l.google.com:19302";

@implementation FLCallView

- (void)dealloc
{
  RELEASE(_picture);
  RELEASE(_ownPicture);
  [super dealloc];
}

- (BOOL)isOpaque
{
  return YES;
}

- (void)setPicture: (NSBitmapImageRep *)picture
{
  ASSIGN(_picture, picture);
  [self setNeedsDisplay: YES];
}

- (void)setOwnPicture: (NSBitmapImageRep *)picture
{
  ASSIGN(_ownPicture, picture);
  if (_showsOwnPicture)
    {
      [self setNeedsDisplay: YES];
    }
}

- (void)setShowsOwnPicture: (BOOL)shows
{
  _showsOwnPicture = shows;
  [self setNeedsDisplay: YES];
}

- (void)drawRect: (NSRect)rect
{
  NSRect bounds = [self bounds];

  [[NSColor blackColor] set];
  NSRectFill(rect);
  if (_picture != nil && [_picture pixelsWide] > 0 && [_picture pixelsHigh] > 0)
    {
      CGFloat scale = MIN(NSWidth(bounds) / [_picture pixelsWide], NSHeight(bounds) / [_picture pixelsHigh]);
      NSSize size = NSMakeSize(floor([_picture pixelsWide] * scale), floor([_picture pixelsHigh] * scale));

      [_picture drawInRect: NSMakeRect(floor((NSWidth(bounds) - size.width) / 2), floor((NSHeight(bounds) - size.height) / 2),
                                       size.width, size.height)];
    }
  if (_showsOwnPicture && _ownPicture != nil && [_ownPicture pixelsWide] > 0 && [_ownPicture pixelsHigh] > 0)
    {
      CGFloat height = floor(FLCallOwnPictureWidth * [_ownPicture pixelsHigh] / [_ownPicture pixelsWide]);
      NSRect inset = NSMakeRect(NSMaxX(bounds) - FLCallOwnPictureMargin - FLCallOwnPictureWidth,
                                NSMaxY(bounds) - FLCallOwnPictureMargin - height, FLCallOwnPictureWidth, height);
      NSAffineTransform *mirror = [NSAffineTransform transform];

      /* Shown as in a mirror, which is how people know their own face and which makes moving into the picture
         natural; the far end gets it the right way round. */
      [mirror translateXBy: NSMinX(inset) + NSMaxX(inset) yBy: 0];
      [mirror scaleXBy: -1 yBy: 1];
      [NSGraphicsContext saveGraphicsState];
      [mirror concat];
      [_ownPicture drawInRect: inset];
      [NSGraphicsContext restoreGraphicsState];
    }
}

@end

@implementation FLCallWindowController

- (void)buildWindowWithTitle: (NSString *)title
{
  CGFloat bar = FL_SPACE_12 + FL_BUTTON_HEIGHT + FL_SPACE_12;
  NSRect content = NSMakeRect(0, 0, FLCallPictureWidth, FLCallPictureHeight + bar);
  NSView *root;
  CGFloat x, width;

  _window = [[NSWindow alloc] initWithContentRect: content
                                        styleMask: (NSTitledWindowMask | NSClosableWindowMask
                                                    | NSMiniaturizableWindowMask | NSResizableWindowMask)
                                          backing: NSBackingStoreBuffered
                                            defer: NO];
  [_window setTitle: title];
  [_window setReleasedWhenClosed: NO];
  [_window setContentMinSize: NSMakeSize(480, 270 + bar)];
  [_window setDelegate: (id)self];
  [_window center];
  root = [_window contentView];

  _view = AUTORELEASE([[FLCallView alloc] initWithFrame: NSMakeRect(0, bar, FLCallPictureWidth, FLCallPictureHeight)]);
  [_view setAutoresizingMask: NSViewWidthSizable | NSViewHeightSizable];
  [root addSubview: _view];

  _end = AUTORELEASE([[NSButton alloc] initWithFrame: NSZeroRect]);
  [_end setTitle: [_call isBabyphone] ? _(@"Stop") : _(@"Hang Up")];
  [_end setBezelStyle: NSRoundedBezelStyle];
  [_end setFont: [NSFont systemFontOfSize: 13]];
  [_end setTarget: self];
  [_end setAction: @selector(end:)];
  [_end setKeyEquivalent: @"\r"];
  width = MAX([FLPane widthOfButton: _end], FL_BUTTON_MIN_WIDTH);
  x = FLCallPictureWidth - FL_CONTENT_SIDE_MARGIN - width;
  [_end setFrame: NSMakeRect(x, FL_SPACE_12, width, FL_BUTTON_HEIGHT)];
  [_end setAutoresizingMask: NSViewMinXMargin];
  [root addSubview: _end];

  /* What a call sends from here can be silenced; a babyphone sends nothing, so what it plays can. */
  _mute = AUTORELEASE([[NSButton alloc] initWithFrame: NSZeroRect]);
  [_mute setButtonType: NSSwitchButton];
  [_mute setTitle: [_call isBabyphone] ? _(@"Mute Sound") : _(@"Mute Microphone")];
  [_mute setFont: [NSFont systemFontOfSize: 13]];
  [_mute setTarget: self];
  [_mute setAction: @selector(mute:)];
  [_mute sizeToFit];
  width = NSWidth([_mute frame]);
  x -= FL_BUTTON_INTERSPACE + width;
  [_mute setFrame: NSMakeRect(x, FL_SPACE_12 + 1, width, FL_CHECKBOX_HEIGHT)];
  [_mute setAutoresizingMask: NSViewMinXMargin];
  [root addSubview: _mute];

  /* A babyphone sends no picture, so there is nothing to switch. */
  if (![_call isBabyphone])
    {
      _ownPicture = AUTORELEASE([[NSButton alloc] initWithFrame: NSZeroRect]);
      [_ownPicture setButtonType: NSSwitchButton];
      [_ownPicture setTitle: _(@"Show My Picture")];
      [_ownPicture setFont: [NSFont systemFontOfSize: 13]];
      [_ownPicture setTarget: self];
      [_ownPicture setAction: @selector(showOwnPicture:)];
      [_ownPicture setState: FLCallShowsOwnPicture() ? NSOnState : NSOffState];
      [_ownPicture sizeToFit];
      width = NSWidth([_ownPicture frame]);
      x -= FL_BUTTON_INTERSPACE + width;
      [_ownPicture setFrame: NSMakeRect(x, FL_SPACE_12 + 1, width, FL_CHECKBOX_HEIGHT)];
      [_ownPicture setAutoresizingMask: NSViewMinXMargin];
      [root addSubview: _ownPicture];
      [_view setShowsOwnPicture: FLCallShowsOwnPicture()];
    }

  _spinner = AUTORELEASE([[NSProgressIndicator alloc] initWithFrame:
    NSMakeRect(FL_CONTENT_SIDE_MARGIN, FL_SPACE_12 + 2, FL_LABEL_HEIGHT, FL_LABEL_HEIGHT)]);
  [_spinner setStyle: NSProgressIndicatorSpinningStyle];
  [_spinner setIndeterminate: YES];
  [_spinner setDisplayedWhenStopped: NO];
  [root addSubview: _spinner];

  _status = [FLPane staticText: @"" small: NO inView: root];
  [_status setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, FL_SPACE_12 + 2, x - FL_SPACE_12 - FL_CONTENT_SIDE_MARGIN, FL_LABEL_HEIGHT)];
  [_status setAutoresizingMask: NSViewWidthSizable];
  [[_status cell] setLineBreakMode: NSLineBreakByTruncatingTail];
}

- (id)initWithCallTopic: (NSString *)callTopic
               peerName: (NSString *)peerName
              babyphone: (BOOL)babyphone
              publisher: (id <FLCallPublisher>)publisher
{
  self = [super init];
  if (self != nil)
    {
      FLCallSetup *setup = [FLCallSetup sharedSetup];

      _call = [[FLCall alloc] initWithCallTopic: callTopic
                                       peerName: peerName
                                        ownName: [setup name]
                                       ownTopic: [setup topic]
                                      babyphone: babyphone];
      [_call setSigner: setup];
      [_call setPublisher: publisher];
      [_call setDelegate: self];
      [self buildWindowWithTitle: [NSString stringWithFormat: babyphone ? _(@"Babyphone - %@") : _(@"Call - %@"), peerName]];
    }
  return self;
}

- (void)dealloc
{
  [NSObject cancelPreviousPerformRequestsWithTarget: self];
  [_call setDelegate: nil];
  [_call setEngine: nil];
  [_helper setDelegate: nil];
  [_helper stop];
  [_media setDelegate: nil];
  [_media stop];
  [_window setDelegate: nil];
  RELEASE(_window);
  RELEASE(_call);
  RELEASE(_helper);
  RELEASE(_media);
  RELEASE(_mediaProblem);
  [super dealloc];
}

- (BOOL)startWithProblem: (NSString **)problem
{
  NSString *directory = [[FLCallSetup sharedSetup] directoryWithProblem: problem];
  NSArray *modes = [NSArray arrayWithObjects: NSDefaultRunLoopMode, NSModalPanelRunLoopMode, NSEventTrackingRunLoopMode, nil];

  if (directory == nil)
    {
      return NO;
    }
  _media = [[FLCallMedia alloc] initWithDirectory: directory watchOnly: [_call isBabyphone]];
  [_media setDelegate: self];
  if (![_media startWithProblem: problem])
    {
      return NO;
    }
  _helper = [[FLCallHelper alloc] initWithExecutable: [FLCallHelper bundledExecutable] directory: directory];
  [_helper setDelegate: self];
  [_helper setRunLoopModes: modes];
  if (![_helper startWithConfiguration: [FLCallHelper configurationWithMicrophone: [_media microphonePath]
                                                                          speaker: [_media speakerPath]
                                                                           camera: [_media cameraPath]
                                                                          display: [_media displayPath]
                                                                        videoSize: NSMakeSize(1280, 720)
                                                                             STUN: FLCallSTUN]
                               problem: problem])
    {
      [_media stop];
      return NO;
    }
  [_call setEngine: _helper];
  [self showWindow];
  [_call start];
  return YES;
}

- (BOOL)isActive
{
  return [_call state] != FLCallStateIdle && [_call state] != FLCallStateEnded;
}

- (void)showWindow
{
  [_window makeKeyAndOrderFront: self];
}

- (BOOL)handleMessage: (FLMessage *)message
{
  return [_call handleMessage: message];
}

- (void)releaseDevices
{
  [_call setEngine: nil];
  [_helper setDelegate: nil];
  [_helper stop];
  [_media setDelegate: nil];
  [_media stop];
}

- (void)close
{
  [_call hangUp];
  [self releaseDevices];
  if ([_window attachedSheet] != nil)
    {
      NSWindow *sheet = [_window attachedSheet];

      [NSApp endSheet: sheet];
      [sheet orderOut: self];
    }
  [_window close];
}

- (NSString *)statusText
{
  NSString *peer = [_call peerName];

  switch ([_call state])
    {
      case FLCallStateIdle:
      case FLCallStatePreparing:
        return _(@"Preparing...");
      case FLCallStateCalling:
        return [NSString stringWithFormat: _(@"Calling %@..."), peer];
      case FLCallStateConnecting:
        return _(@"Connecting...");
      case FLCallStateConnected:
        if (_mediaProblem != nil)
          {
            return _mediaProblem;
          }
        return [NSString stringWithFormat: [_call isBabyphone]
          ? _(@"Watching and listening to %@. Nothing of this computer is sent.") : _(@"In a call with %@."), peer];
      default:
        return [_call problem] != nil ? [_call problem] : (_mediaProblem != nil ? _mediaProblem : _(@"Ended."));
    }
}

/* The status line makes room for the spinner only while there is one. */
- (void)showStatus
{
  NSRect frame = [_status frame];
  CGFloat left = FL_CONTENT_SIDE_MARGIN + ([_call isPending] ? FL_LABEL_HEIGHT + FL_BUTTON_INTERSPACE : 0);

  frame.size.width = NSMaxX(frame) - left;
  frame.origin.x = left;
  [_status setFrame: frame];
  [_status setStringValue: [self statusText]];
  [_status setToolTip: [self statusText]];
  if ([_call isPending])
    {
      [_spinner startAnimation: self];
    }
  else
    {
      [_spinner stopAnimation: self];
    }
  [[_window contentView] setNeedsDisplay: YES];
}

- (void)callDidChange: (FLCall *)call
{
  NSArray *shape = [[call remoteScreen] componentsSeparatedByString: @"x"];

  if ([call state] == FLCallStateConnecting && [shape count] == 2)
    {
      [_media setPictureShape: NSMakeSize([[shape objectAtIndex: 0] intValue], [[shape objectAtIndex: 1] intValue])];
    }
  [self showStatus];
  if ([call state] == FLCallStateEnded)
    {
      [_mute setEnabled: NO];
      [_end setTitle: _(@"Close")];
      /* Not from inside a callback of the helper or the devices that this lets go. */
      [self performSelector: @selector(callEnded) withObject: nil afterDelay: 0
                    inModes: [NSArray arrayWithObjects: NSDefaultRunLoopMode, NSModalPanelRunLoopMode, nil]];
    }
}

- (void)callEnded
{
  [self releaseDevices];
  /* A call that ended as wanted needs no window; one that failed says why. */
  if ([_call problem] == nil && _mediaProblem == nil)
    {
      [_window close];
    }
  else if ([_call problem] != nil && [_window isVisible])
    {
      [self reportFailure];
    }
}

- (void)reportFailure
{
  NSAlert *alert = AUTORELEASE([[NSAlert alloc] init]);

  if ([_call wasConnected])
    {
      [alert setMessageText: [_call isBabyphone] ? _(@"The babyphone stopped.") : _(@"The call ended.")];
    }
  else
    {
      [alert setMessageText: [_call isBabyphone] ? _(@"The babyphone cannot be started.") : _(@"The call cannot be made.")];
    }
  [alert setInformativeText: [_call problem]];
  [alert addButtonWithTitle: _(@"OK")];
  [alert beginSheetModalForWindow: _window
                    modalDelegate: self
                   didEndSelector: @selector(failureSheetDidEnd:returnCode:contextInfo:)
                      contextInfo: NULL];
}

- (void)failureSheetDidEnd: (NSAlert *)alert returnCode: (NSInteger)code contextInfo: (void *)context
{
  [[alert window] orderOut: self];
  [_window performSelector: @selector(close) withObject: nil afterDelay: 0];
}

- (void)end: (id)sender
{
  if ([self isActive])
    {
      [_call hangUp];
    }
  else
    {
      [_window close];
    }
}

- (void)mute: (id)sender
{
  if ([_call isBabyphone])
    {
      [_media setSpeakerMuted: [_mute state] == NSOnState];
    }
  else
    {
      [_media setMicrophoneMuted: [_mute state] == NSOnState];
    }
}

- (void)windowWillClose: (NSNotification *)notification
{
  [_call hangUp];
  [self releaseDevices];
  [[NSNotificationCenter defaultCenter] postNotificationName: FLCallWindowDidCloseNotification object: self];
}

#pragma mark - Engine and devices

- (void)callHelper: (FLCallHelper *)helper didReceiveEvent: (NSDictionary *)event
{
  [_call handleEngineEvent: event];
}

- (void)callHelper: (FLCallHelper *)helper didExitWithProblem: (NSString *)problem
{
  [_call engineDidExitWithProblem: problem];
}

- (void)callMedia: (FLCallMedia *)media didDecodePicture: (NSBitmapImageRep *)picture
{
  [_view setPicture: picture];
}

- (void)showOwnPicture: (id)sender
{
  BOOL shows = [_ownPicture state] == NSOnState;

  [[NSUserDefaults standardUserDefaults] setBool: shows forKey: FLCallShowOwnPictureKey];
  [_view setShowsOwnPicture: shows];
}

- (void)callMedia: (FLCallMedia *)media didCapturePicture: (NSBitmapImageRep *)picture
{
  [_view setOwnPicture: picture];
}

- (void)callMedia: (FLCallMedia *)media didFailWithProblem: (NSString *)problem
{
  /* The call goes on with what works (sound without a camera, say); the line says what does not. */
  ASSIGNCOPY(_mediaProblem, problem);
  [_status setStringValue: [self statusText]];
  [_status setToolTip: [self statusText]];
}

@end

@implementation FLCallSetupSheet

- (id)init
{
  CGFloat width = 560, y = FL_CONTENT_TOP_MARGIN, inner = width - 2 * FL_CONTENT_SIDE_MARGIN;

  self = [super initWithTitle: _(@"Set Up Calls") size: NSMakeSize(width, 250)];
  if (self != nil)
    {
      NSString *problem = nil;
      NSString *lines = [[FLCallSetup sharedSetup] linesForDeviceWithProblem: &problem];
      NSTextField *text;
      NSScrollView *scroll;
      NSButton *copy, *done;
      CGFloat buttonWidth;

      text = [self text: _(@"A device takes calls and babyphone requests only from contacts it knows. So that it knows this computer, these two lines go into the device's minicall settings (minicall.conf, or /sdcard/minicall-add.conf to add them). The key is this computer's own; its secret half never leaves it.")
                  small: NO];
      [[text cell] setWraps: YES];
      [text setFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y, inner, 5 * FL_LABEL_HEIGHT)];
      y += 5 * FL_LABEL_HEIGHT + FL_SPACE_12;

      scroll = AUTORELEASE([[NSScrollView alloc] initWithFrame: NSMakeRect(FL_CONTENT_SIDE_MARGIN, y, inner, 64)]);
      [scroll setBorderType: NSBezelBorder];
      [scroll setHasVerticalScroller: NO];
      _lines = AUTORELEASE([[NSTextView alloc] initWithFrame: NSMakeRect(0, 0, inner, 64)]);
      [_lines setEditable: NO];
      [_lines setSelectable: YES];
      [_lines setFont: [NSFont userFixedPitchFontOfSize: 11]];
      [_lines setString: lines != nil ? lines : (problem != nil ? problem : (NSString *)@"")];
      [scroll setDocumentView: _lines];
      [[[self panel] contentView] addSubview: scroll];
      y += 64 + FL_SPACE_16;

      done = [self button: _(@"Done") action: @selector(done:)];
      [done setKeyEquivalent: @"\r"];
      copy = [self button: _(@"Copy") action: @selector(copyLines:)];
      [copy setEnabled: lines != nil];
      buttonWidth = MAX(MAX([FLPane widthOfButton: done], [FLPane widthOfButton: copy]), FL_BUTTON_MIN_WIDTH);
      [done setFrame: NSMakeRect(width - FL_CONTENT_SIDE_MARGIN - buttonWidth, y, buttonWidth, FL_BUTTON_HEIGHT)];
      [copy setFrame: NSMakeRect(NSMinX([done frame]) - FL_BUTTON_INTERSPACE - buttonWidth, y, buttonWidth, FL_BUTTON_HEIGHT)];
      y += FL_BUTTON_HEIGHT + FL_CONTENT_BOTTOM_MARGIN;
      [[self panel] setContentSize: NSMakeSize(width, y)];
    }
  return self;
}

- (void)copyLines: (id)sender
{
  NSPasteboard *board = [NSPasteboard generalPasteboard];

  [board declareTypes: [NSArray arrayWithObject: NSStringPboardType] owner: nil];
  [board setString: [_lines string] forType: NSStringPboardType];
}

- (void)done: (id)sender
{
  [self endSheet];
}

@end
