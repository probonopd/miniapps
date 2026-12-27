/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import "FLDeviceCell.h"
#import "FLDevice.h"
#import "FLMetrics.h"

static const CGFloat FLDotSize = 9.0;

@implementation FLDeviceCell

- (void)drawWithFrame: (NSRect)frame inView: (NSView *)view
{
  FLDevice *device = [self objectValue];
  NSDate *now = [NSDate date];
  BOOL selected = NO;
  CGFloat x;
  NSRect dot;
  NSColor *color;
  NSBezierPath *path;
  NSDictionary *nameAttributes, *summaryAttributes;
  NSMutableParagraphStyle *style;
  CGFloat textX, textWidth;

  if (![device isKindOfClass: [FLDevice class]])
    {
      return;
    }
  if ([view isKindOfClass: [NSTableView class]])
    {
      /* The table does not highlight its cells, it only paints the row's background. */
      NSTableView *table = (NSTableView *)view;

      /* White text only on the strong highlight of the list that has the keyboard; the pale one of a list
         in the background needs dark text. */
      selected = [table isRowSelected: [table rowAtPoint: NSMakePoint(NSMidX(frame), NSMidY(frame))]]
        && [[table window] firstResponder] == table && [[table window] isKeyWindow];
    }
  x = NSMinX(frame) + FL_SPACE_12;
  /* The list is flipped: y grows downward. The dot sits on the name's line. */
  dot = NSMakeRect(x, NSMinY(frame) + 9, FLDotSize, FLDotSize);
  path = [NSBezierPath bezierPathWithOvalInRect: dot];
  switch ([device availabilityAtDate: now])
    {
      case FLAvailabilityOnline:
        color = [NSColor colorWithCalibratedRed: 0.20 green: 0.70 blue: 0.30 alpha: 1.0];
        break;
      case FLAvailabilityStale:
        color = [NSColor colorWithCalibratedRed: 0.95 green: 0.65 blue: 0.10 alpha: 1.0];
        break;
      default:
        color = nil;
        break;
    }
  if (color != nil)
    {
      [color set];
      [path fill];
    }
  else
    {
      /* Offline or unknown: a ring, so that the state does not depend on telling colors apart. */
      [(selected ? [NSColor whiteColor] : [NSColor grayColor]) set];
      [[NSBezierPath bezierPathWithOvalInRect: NSInsetRect(dot, 0.75, 0.75)] stroke];
    }

  style = [[[NSMutableParagraphStyle alloc] init] autorelease];
  [style setLineBreakMode: NSLineBreakByTruncatingTail];
  nameAttributes = [NSDictionary dictionaryWithObjectsAndKeys:
    [NSFont systemFontOfSize: 13], NSFontAttributeName,
    selected ? [NSColor whiteColor] : [NSColor controlTextColor], NSForegroundColorAttributeName,
    style, NSParagraphStyleAttributeName, nil];
  summaryAttributes = [NSDictionary dictionaryWithObjectsAndKeys:
    [NSFont systemFontOfSize: 11], NSFontAttributeName,
    selected ? [NSColor whiteColor] : [NSColor disabledControlTextColor], NSForegroundColorAttributeName,
    style, NSParagraphStyleAttributeName, nil];
  textX = NSMaxX(dot) + FL_SPACE_8;
  textWidth = NSMaxX(frame) - FL_SPACE_8 - textX;
  [[device displayName] drawInRect: NSMakeRect(textX, NSMinY(frame) + 4, textWidth, FL_LABEL_HEIGHT)
                    withAttributes: nameAttributes];
  [[device summaryAtDate: now] drawInRect: NSMakeRect(textX, NSMinY(frame) + 4 + FL_LABEL_HEIGHT, textWidth, FL_SMALL_LABEL_HEIGHT)
                           withAttributes: summaryAttributes];
}

@end
