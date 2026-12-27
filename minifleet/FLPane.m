/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLPane.h"
#import <GNUstepBase/GNUstep.h>

@implementation FLPaneView

- (void)setOwner: (id)owner
{
  _owner = owner;
}

- (BOOL)isFlipped
{
  return YES;
}

- (void)resizeSubviewsWithOldSize: (NSSize)oldSize
{
  [_owner layoutInBounds: [self bounds]];
}

- (void)viewDidMoveToSuperview
{
  [super viewDidMoveToSuperview];
  [_owner layoutInBounds: [self bounds]];
}

@end

@implementation FLPane

+ (BOOL)appliesToDevice: (FLDevice *)device
{
  return YES;
}

+ (NSString *)title
{
  return @"";
}

- (id)initWithHost: (id <FLPaneHost>)host
{
  self = [super init];
  if (self != nil)
    {
      _host = host;
    }
  return self;
}

- (void)dealloc
{
  [_view setOwner: nil];
  RELEASE(_view);
  RELEASE(_device);
  [super dealloc];
}

- (NSView *)view
{
  if (_view == nil)
    {
      _view = [[FLPaneView alloc] initWithFrame: NSMakeRect(0, 0, 600, 400)];
      [_view setAutoresizingMask: NSViewWidthSizable | NSViewHeightSizable];
      [self buildView];
      [_view setOwner: self];
      [self layoutInBounds: [_view bounds]];
      [self reload];
    }
  return _view;
}

- (FLDevice *)device
{
  return _device;
}

- (void)setDevice: (FLDevice *)device
{
  ASSIGN(_device, device);
  if (_view != nil)
    {
      [self reload];
    }
}

- (void)buildView
{
}

- (void)layoutInBounds: (NSRect)bounds
{
}

- (void)reload
{
}

- (BOOL)deviceIsReachable
{
  return _device != nil && [_host isConnected]
    && [_device availabilityAtDate: [NSDate date]] != FLAvailabilityOffline;
}

- (BOOL)send: (FLCommand *)command problem: (NSString *)problem
{
  return [_host sendCommand: command toDevice: _device problem: problem];
}

+ (NSTextField *)staticText: (NSString *)text small: (BOOL)small inView: (NSView *)view
{
  NSTextField *label = AUTORELEASE([[NSTextField alloc] initWithFrame: NSZeroRect]);

  [label setStringValue: text];
  [label setBezeled: NO];
  [label setDrawsBackground: NO];
  [label setEditable: NO];
  [label setSelectable: NO];
  [label setFont: [NSFont systemFontOfSize: small ? 11 : 13]];
  if (small)
    {
      [label setTextColor: [NSColor disabledControlTextColor]];
    }
  [view addSubview: label];
  return label;
}

+ (NSTextField *)fieldInView: (NSView *)view
{
  NSTextField *field = AUTORELEASE([[NSTextField alloc] initWithFrame: NSZeroRect]);

  [field setFont: [NSFont systemFontOfSize: 13]];
  [view addSubview: field];
  return field;
}

+ (NSPopUpButton *)popUpPullingDown: (BOOL)pullsDown inView: (NSView *)view
{
  NSPopUpButton *popUp = AUTORELEASE([[NSPopUpButton alloc] initWithFrame: NSZeroRect pullsDown: pullsDown]);

  [popUp setFont: [NSFont systemFontOfSize: 13]];
  [view addSubview: popUp];
  return popUp;
}

- (NSTextField *)addLabel: (NSString *)text
{
  NSTextField *label = [FLPane staticText: text small: NO inView: _view];

  [label setAlignment: NSRightTextAlignment];
  return label;
}

- (NSTextField *)addNote: (NSString *)text
{
  return [FLPane staticText: text small: YES inView: _view];
}

- (NSTextField *)addFieldWithAction: (SEL)action
{
  NSTextField *field = [FLPane fieldInView: _view];

  [field setTarget: self];
  [field setAction: action];
  return field;
}

- (NSButton *)addButton: (NSString *)title action: (SEL)action
{
  NSButton *button = AUTORELEASE([[NSButton alloc] initWithFrame: NSZeroRect]);

  [button setTitle: title];
  [button setBezelStyle: NSRoundedBezelStyle];
  [button setFont: [NSFont systemFontOfSize: 13]];
  [button setTarget: self];
  [button setAction: action];
  [_view addSubview: button];
  return button;
}

- (NSButton *)addCheckbox: (NSString *)title
{
  NSButton *box = AUTORELEASE([[NSButton alloc] initWithFrame: NSZeroRect]);

  [box setButtonType: NSSwitchButton];
  [box setTitle: title];
  [box setFont: [NSFont systemFontOfSize: 13]];
  [_view addSubview: box];
  return box;
}

- (NSScrollView *)addScrollViewWithDocument: (NSView *)document
{
  NSScrollView *scroll = AUTORELEASE([[NSScrollView alloc] initWithFrame: NSMakeRect(0, 0, 300, 200)]);

  [scroll setHasVerticalScroller: YES];
  [scroll setAutohidesScrollers: YES];
  [scroll setBorderType: NSBezelBorder];
  [scroll setDocumentView: document];
  [_view addSubview: scroll];
  return scroll;
}

- (NSTableView *)addTableWithColumns: (NSArray *)identifiers titles: (NSArray *)titles scrollView: (NSScrollView **)scroll
{
  NSTableView *table = AUTORELEASE([[NSTableView alloc] initWithFrame: NSMakeRect(0, 0, 300, 200)]);
  NSUInteger i;

  for (i = 0; i < [identifiers count]; i++)
    {
      NSTableColumn *column = AUTORELEASE([[NSTableColumn alloc] initWithIdentifier: [identifiers objectAtIndex: i]]);

      [[column headerCell] setStringValue: [titles objectAtIndex: i]];
      [column setEditable: NO];
      [column setMinWidth: 60];
      [column setWidth: 160];
      [table addTableColumn: column];
    }
  [table setColumnAutoresizingStyle: NSTableViewLastColumnOnlyAutoresizingStyle];
  [table setUsesAlternatingRowBackgroundColors: YES];
  [table setAllowsEmptySelection: YES];
  [table setDataSource: (id)self];
  [table setDelegate: (id)self];
  *scroll = [self addScrollViewWithDocument: table];
  return table;
}

- (NSTextView *)addTextViewEditable: (BOOL)editable scrollView: (NSScrollView **)scroll
{
  NSTextView *text = AUTORELEASE([[NSTextView alloc] initWithFrame: NSMakeRect(0, 0, 300, 200)]);

  /* Unconfigured, a text view grows to its container's huge size and takes the clicks of what lies below. */
  [text setMinSize: NSMakeSize(0.0, 0.0)];
  [text setMaxSize: NSMakeSize(1.0e7, 1.0e7)];
  [text setVerticallyResizable: YES];
  [text setHorizontallyResizable: NO];
  [text setAutoresizingMask: NSViewWidthSizable];
  [[text textContainer] setWidthTracksTextView: YES];
  [text setEditable: editable];
  [text setSelectable: YES];
  [text setRichText: NO];
  [text setFont: [NSFont userFixedPitchFontOfSize: 12]];
  *scroll = [self addScrollViewWithDocument: text];
  return text;
}

+ (NSRect)listRectInBounds: (NSRect)bounds bottomReserve: (CGFloat)bottomReserve
{
  return NSMakeRect(FL_CONTENT_SIDE_MARGIN, FL_CONTENT_TOP_MARGIN,
                    NSWidth(bounds) - 2 * FL_CONTENT_SIDE_MARGIN,
                    NSHeight(bounds) - FL_CONTENT_TOP_MARGIN - FL_CONTENT_BOTTOM_MARGIN - bottomReserve);
}

+ (CGFloat)widthOfButton: (NSButton *)button
{
  NSDictionary *attributes = [NSDictionary dictionaryWithObject: [button font] forKey: NSFontAttributeName];
  CGFloat width = ceil([[button title] sizeWithAttributes: attributes].width) + 2 * FL_BUTTON_TITLE_MARGIN;

  return MAX(width, FL_BUTTON_MIN_WIDTH);
}

+ (CGFloat)placeButtons: (NSArray *)buttons endingAt: (CGFloat)maxX y: (CGFloat)y
{
  NSInteger i;
  CGFloat x = maxX;

  for (i = (NSInteger)[buttons count] - 1; i >= 0; i--)
    {
      NSButton *button = [buttons objectAtIndex: i];
      CGFloat width = [self widthOfButton: button];

      x -= width;
      [button setFrame: NSMakeRect(x, y, width, FL_BUTTON_HEIGHT)];
      x -= FL_BUTTON_INTERSPACE;
    }
  return x + FL_BUTTON_INTERSPACE;
}

+ (CGFloat)widthOfLabel: (NSTextField *)label
{
  NSDictionary *attributes = [NSDictionary dictionaryWithObject: [label font] forKey: NSFontAttributeName];

  return ceil([[label stringValue] sizeWithAttributes: attributes].width) + 6;
}

+ (CGFloat)widthOfLabels: (NSArray *)labels
{
  CGFloat width = 0;
  NSUInteger i;

  for (i = 0; i < [labels count]; i++)
    {
      width = MAX(width, [self widthOfLabel: [labels objectAtIndex: i]]);
    }
  return width;
}

@end
