/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <AppKit/AppKit.h>
#import "FLDevice.h"
#import "FLMessageOptions.h"

/**
 * The controls with which the presentation of a message is chosen, as rows of whatever view they are put
 * into: on screen, spoken or both, how long it stays, how often it is spoken and the pause between. Every
 * control always holds a value; what a message leaves unsaid is shown as the device does it.
 */
@interface FLMessageOptionsFields : NSObject
{
  NSPopUpButton *_mode;
  NSTextField *_showSeconds;
  NSTextField *_repeatCount;
  NSTextField *_pause;
  NSArray *_labels;
  NSTextField *_showUnit;
  NSTextField *_repeatUnit;
  NSTextField *_pauseLabel;
  NSTextField *_pauseUnit;
  BOOL _enabled;
  id _target;
  SEL _action;
}

/** What a device does with a message that does not say; `device` may be nil. */
+ (FLMessageOptions *)defaultsOfDevice: (FLDevice *)device;

/** The view has its origin at the top left. */
- (id)initInView: (NSView *)view;

/** The right-aligned titles of the three rows, for a label column shared with the rows around them. */
- (NSArray *)labels;
/** The width the widest row needs to the right of the label column. */
- (CGFloat)widthOfControls;
/**
 * Places the three rows from `y` down, with the labels at `labelX` and the controls after them up to `right`;
 * the pop-up of the first row ends at `modeRight`, so that its row can be shared. Returns the y of the row
 * that follows.
 */
- (CGFloat)layoutAtY: (CGFloat)y
              labelX: (CGFloat)labelX
          labelWidth: (CGFloat)labelWidth
           modeRight: (CGFloat)modeRight
               right: (CGFloat)right;

/** Shows the options, each value they leave unset as `device` (may be nil) has it. */
- (void)showOptions: (FLMessageOptions *)options device: (FLDevice *)device;
/** What the controls say, every value set; nil with the reason when a field holds no number the device takes. */
- (FLMessageOptions *)optionsWithProblem: (NSString **)problem;

/** Sent with these fields whenever the user changes a control. */
- (void)setTarget: (id)target action: (SEL)action;
- (void)setEnabled: (BOOL)enabled;
/** Takes the rows away, or brings them back, where the view shows something else in their place. */
- (void)setHidden: (BOOL)hidden;
/** The number fields in the order Tab walks them. */
- (NSArray *)keyViews;

@end
