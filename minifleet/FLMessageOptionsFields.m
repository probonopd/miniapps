/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLMessageOptionsFields.h"
#import "FLPane.h"
#import "FLMetrics.h"
#import <GNUstepBase/GNUstep.h>

static const CGFloat FLNumberWidth = 64.0;

@implementation FLMessageOptionsFields

+ (FLMessageOptions *)defaultsOfDevice: (FLDevice *)device
{
  return [FLMessageOptions defaultOptionsWithSettings: [device settings]];
}

- (NSTextField *)numberFieldInView: (NSView *)view
{
  NSTextField *field = [FLPane fieldInView: view];

  [field setAlignment: NSRightTextAlignment];
  [field setDelegate: (id)self];
  return field;
}

- (id)initInView: (NSView *)view
{
  NSArray *titles = [NSArray arrayWithObjects: _(@"Present:"), _(@"Stays on screen:"), _(@"Spoken:"), nil];
  NSArray *modes = [FLMessageOptions modes];
  NSMutableArray *labels = [NSMutableArray array];
  NSUInteger i;

  self = [super init];
  if (self == nil)
    {
      return nil;
    }
  for (i = 0; i < [titles count]; i++)
    {
      NSTextField *label = [FLPane staticText: [titles objectAtIndex: i] small: NO inView: view];

      [label setAlignment: NSRightTextAlignment];
      [labels addObject: label];
    }
  ASSIGN(_labels, labels);
  _mode = [FLPane popUpPullingDown: NO inView: view];
  for (i = 0; i < [modes count]; i++)
    {
      [_mode addItemWithTitle: [FLMessageOptions titleOfMode: [modes objectAtIndex: i]]];
    }
  /* The items a device without speech cannot carry out are switched off by hand. */
  [_mode setAutoenablesItems: NO];
  [_mode setTarget: self];
  [_mode setAction: @selector(controlChanged:)];
  _showSeconds = [self numberFieldInView: view];
  _showUnit = [FLPane staticText: _(@"seconds (0: until a key is pressed)") small: NO inView: view];
  _repeatCount = [self numberFieldInView: view];
  _repeatUnit = [FLPane staticText: _(@"times") small: NO inView: view];
  _pauseLabel = [FLPane staticText: _(@"Pause between:") small: NO inView: view];
  [_pauseLabel setAlignment: NSRightTextAlignment];
  _pause = [self numberFieldInView: view];
  _pauseUnit = [FLPane staticText: _(@"seconds") small: NO inView: view];
  _enabled = YES;
  return self;
}

- (void)dealloc
{
  [_showSeconds setDelegate: nil];
  [_repeatCount setDelegate: nil];
  [_pause setDelegate: nil];
  [_mode setTarget: nil];
  RELEASE(_labels);
  [super dealloc];
}

- (NSArray *)labels
{
  return _labels;
}

- (NSArray *)keyViews
{
  return [NSArray arrayWithObjects: _showSeconds, _repeatCount, _pause, nil];
}

- (CGFloat)widthOfControls
{
  CGFloat stays = FLNumberWidth + FL_SPACE_8 + [FLPane widthOfLabel: _showUnit];
  CGFloat spoken = FLNumberWidth + FL_SPACE_8 + [FLPane widthOfLabel: _repeatUnit] + FL_SPACE_16
    + [FLPane widthOfLabel: _pauseLabel] + FL_SPACE_8 + FLNumberWidth + FL_SPACE_8 + [FLPane widthOfLabel: _pauseUnit];

  return MAX(stays, spoken);
}

- (CGFloat)layoutAtY: (CGFloat)y
              labelX: (CGFloat)labelX
          labelWidth: (CGFloat)labelWidth
           modeRight: (CGFloat)modeRight
               right: (CGFloat)right
{
  CGFloat x = labelX + labelWidth + FL_SPACE_8;
  CGFloat px, width;
  NSUInteger i;

  for (i = 0; i < [_labels count]; i++)
    {
      [[_labels objectAtIndex: i] setFrame: NSMakeRect(labelX, y + i * FL_ROW_PITCH + 3, labelWidth, FL_LABEL_HEIGHT)];
    }
  [_mode setFrame: NSMakeRect(x, y, modeRight - x, FL_FIELD_HEIGHT)];
  y += FL_ROW_PITCH;

  [_showSeconds setFrame: NSMakeRect(x, y, FLNumberWidth, FL_FIELD_HEIGHT)];
  px = x + FLNumberWidth + FL_SPACE_8;
  [_showUnit setFrame: NSMakeRect(px, y + 3, right - px, FL_LABEL_HEIGHT)];
  y += FL_ROW_PITCH;

  /* How often and the pause between belong to one thought, the voice, and so to one row. */
  [_repeatCount setFrame: NSMakeRect(x, y, FLNumberWidth, FL_FIELD_HEIGHT)];
  px = x + FLNumberWidth + FL_SPACE_8;
  width = [FLPane widthOfLabel: _repeatUnit];
  [_repeatUnit setFrame: NSMakeRect(px, y + 3, width, FL_LABEL_HEIGHT)];
  px += width + FL_SPACE_16;
  width = [FLPane widthOfLabel: _pauseLabel];
  [_pauseLabel setFrame: NSMakeRect(px, y + 3, width, FL_LABEL_HEIGHT)];
  px += width + FL_SPACE_8;
  [_pause setFrame: NSMakeRect(px, y, FLNumberWidth, FL_FIELD_HEIGHT)];
  px += FLNumberWidth + FL_SPACE_8;
  [_pauseUnit setFrame: NSMakeRect(px, y + 3, MAX(right - px, 0), FL_LABEL_HEIGHT)];
  return y + FL_ROW_PITCH;
}

- (NSString *)mode
{
  NSInteger index = [_mode indexOfSelectedItem];
  NSArray *modes = [FLMessageOptions modes];

  return (index >= 0 && index < (NSInteger)[modes count]) ? [modes objectAtIndex: (NSUInteger)index] : (NSString *)nil;
}

- (void)setEnabled: (BOOL)enabled ofField: (NSTextField *)field texts: (NSArray *)texts
{
  NSUInteger i;

  [field setEnabled: enabled];
  /* A switched-off field keeps its black text unless told. */
  [field setTextColor: enabled ? [NSColor controlTextColor] : [NSColor disabledControlTextColor]];
  for (i = 0; i < [texts count]; i++)
    {
      [[texts objectAtIndex: i] setTextColor: enabled ? [NSColor controlTextColor] : [NSColor disabledControlTextColor]];
    }
}

/* A value the chosen mode does not use cannot be changed: it would look as if it did something. */
- (void)updateEnabled
{
  FLMessageOptions *chosen = [FLMessageOptions options];
  BOOL screen, voice;

  [chosen setMode: [self mode]];
  screen = _enabled && [chosen usesScreen];
  voice = _enabled && [chosen usesVoice];
  [_mode setEnabled: _enabled];
  [[_labels objectAtIndex: 0] setTextColor: _enabled ? [NSColor controlTextColor] : [NSColor disabledControlTextColor]];
  [self setEnabled: screen ofField: _showSeconds texts: [NSArray arrayWithObjects: [_labels objectAtIndex: 1], _showUnit, nil]];
  [self setEnabled: voice ofField: _repeatCount texts: [NSArray arrayWithObjects: [_labels objectAtIndex: 2], _repeatUnit, nil]];
  [self setEnabled: voice ofField: _pause texts: [NSArray arrayWithObjects: _pauseLabel, _pauseUnit, nil]];
}

- (void)setEnabled: (BOOL)enabled
{
  _enabled = enabled;
  [self updateEnabled];
}

- (void)setHidden: (BOOL)hidden
{
  NSArray *views = [_labels arrayByAddingObjectsFromArray:
    [NSArray arrayWithObjects: _mode, _showSeconds, _repeatCount, _pause, _showUnit, _repeatUnit, _pauseLabel, _pauseUnit, nil]];
  NSUInteger i;

  for (i = 0; i < [views count]; i++)
    {
      [[views objectAtIndex: i] setHidden: hidden];
    }
}

- (void)showOptions: (FLMessageOptions *)options device: (FLDevice *)device
{
  FLMessageOptions *shown = [options != nil ? options : [FLMessageOptions options]
                              optionsFilledFrom: [FLMessageOptionsFields defaultsOfDevice: device]];
  NSUInteger index = [[FLMessageOptions modes] indexOfObject: [shown mode]];
  NSInteger i;

  /* A device without speech shows a spoken message instead; only a message that is spoken already keeps
     that choice. */
  for (i = 0; i < [_mode numberOfItems]; i++)
    {
      [[_mode itemAtIndex: i] setEnabled: i == 0 || i == (NSInteger)index || device == nil || [device supportsSpeech]];
    }
  [_mode selectItemAtIndex: (NSInteger)index];
  [_showSeconds setStringValue: [[shown showSeconds] stringValue]];
  [_repeatCount setStringValue: [[shown repeatCount] stringValue]];
  [_pause setStringValue: [[shown pause] stringValue]];
  [self updateEnabled];
}

- (FLMessageOptions *)optionsWithProblem: (NSString **)problem
{
  return [FLMessageOptions optionsWithMode: [self mode]
                           showSecondsText: [_showSeconds stringValue]
                                repeatText: [_repeatCount stringValue]
                                 pauseText: [_pause stringValue]
                                   problem: problem];
}

- (void)setTarget: (id)target action: (SEL)action
{
  _target = target;
  _action = action;
}

- (void)controlChanged: (id)sender
{
  [self updateEnabled];
  [_target performSelector: _action withObject: self];
}

- (void)controlTextDidChange: (NSNotification *)notification
{
  [self controlChanged: nil];
}

@end
