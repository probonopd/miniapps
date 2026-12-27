/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <AppKit/AppKit.h>
#import "FLDevice.h"
#import "FLCommand.h"
#import "FLMetrics.h"

/** What a pane needs from the window it sits in. */
@protocol FLPaneHost <NSObject>
/** Sends the command (nil: shows the problem instead) and notes it in the device's activity. */
- (BOOL)sendCommand: (FLCommand *)command toDevice: (FLDevice *)device problem: (NSString *)problem;
- (void)showProblem: (NSString *)problem;
/** A call or babyphone from this computer to the device, in a window of its own. */
- (void)startCallToDevice: (FLDevice *)device babyphone: (BOOL)babyphone;
- (BOOL)isConnected;
- (NSWindow *)window;
@end

/** A view that asks its pane to lay it out whenever its size changes; top-left origin, so layouts read top-down. */
@interface FLPaneView : NSView
{
  id _owner;
}
- (void)setOwner: (id)owner;
@end

/**
 * One tab of the device view. A subclass says which devices it applies to, builds its controls once and
 * shows the device it is given; the device is never configured, only read.
 */
@interface FLPane : NSObject
{
  id <FLPaneHost> _host;
  FLDevice *_device;
  FLPaneView *_view;
}

+ (BOOL)appliesToDevice: (FLDevice *)device;
+ (NSString *)title;

- (id)initWithHost: (id <FLPaneHost>)host;
- (NSView *)view;
- (FLDevice *)device;
- (void)setDevice: (FLDevice *)device;

/* For subclasses. */
- (void)buildView;
- (void)layoutInBounds: (NSRect)bounds;
- (void)reload;
/** Connected, and the device does not say it is offline. */
- (BOOL)deviceIsReachable;
- (BOOL)send: (FLCommand *)command problem: (NSString *)problem;

- (NSTextField *)addLabel: (NSString *)text;
- (NSTextField *)addNote: (NSString *)text;
- (NSTextField *)addFieldWithAction: (SEL)action;
- (NSButton *)addButton: (NSString *)title action: (SEL)action;
- (NSButton *)addCheckbox: (NSString *)title;
- (NSScrollView *)addScrollViewWithDocument: (NSView *)document;
- (NSTableView *)addTableWithColumns: (NSArray *)identifiers titles: (NSArray *)titles scrollView: (NSScrollView **)scroll;
- (NSTextView *)addTextViewEditable: (BOOL)editable scrollView: (NSScrollView **)scroll;

/** Static text in the 13 pt system font, or small and gray in 11 pt, added to the view. */
+ (NSTextField *)staticText: (NSString *)text small: (BOOL)small inView: (NSView *)view;
/** An editable field in the system font, added to the view. */
+ (NSTextField *)fieldInView: (NSView *)view;
+ (NSPopUpButton *)popUpPullingDown: (BOOL)pullsDown inView: (NSView *)view;
/** The width a static text needs. */
+ (CGFloat)widthOfLabel: (NSTextField *)label;

/** Where a pane's list goes: all of the pane inside the margins, less `bottomReserve` for what is below it. */
+ (NSRect)listRectInBounds: (NSRect)bounds bottomReserve: (CGFloat)bottomReserve;
/** The width a button needs for its title. */
+ (CGFloat)widthOfButton: (NSButton *)button;
/** Places the buttons right-aligned ending at maxX; returns the x where they start. */
+ (CGFloat)placeButtons: (NSArray *)buttons endingAt: (CGFloat)maxX y: (CGFloat)y;
/** The widest of the labels. */
+ (CGFloat)widthOfLabels: (NSArray *)labels;

@end
