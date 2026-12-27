/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
#import <Foundation/Foundation.h>
#import "FLBrokerSettings.h"
#import "FLMessage.h"
#import "FLCommand.h"

typedef enum {
  FLClientStateStopped = 0,
  FLClientStateConnecting,   /* also between attempts after a failure */
  FLClientStateConnected
} FLClientState;

@class FLMQTTClient;

/* All of these are called on the main thread. */
@protocol FLMQTTClientDelegate <NSObject>
- (void)clientDidChangeState: (FLMQTTClient *)client;
/** Something went wrong; the client keeps trying. The text names neither server nor login. */
- (void)client: (FLMQTTClient *)client didFailWithProblem: (NSString *)problem;
- (void)client: (FLMQTTClient *)client didReceiveMessage: (FLMessage *)message;
@end

/**
 * The connection to the broker, on libmosquitto. The network runs on a thread of its own; this object and
 * its delegate live on the main thread. With TLS the server's certificate and name are always checked.
 */
@interface FLMQTTClient : NSObject
{
  FLBrokerSettings *_settings;
  NSArray *_filters;
  id <FLMQTTClientDelegate> _delegate;
  FLClientState _state;
  BOOL _refused;
  NSArray *_modes;
  void *_context;
  NSFileHandle *_wake;
}

- (id)initWithSettings: (FLBrokerSettings *)settings filters: (NSArray *)filters;
- (void)setDelegate: (id <FLMQTTClientDelegate>)delegate;
/** The run loop modes in which events are delivered; set before starting. Default: the default mode only.
    An app adds its modal and tracking modes so that the fleet goes on reporting under a sheet. */
- (void)setRunLoopModes: (NSArray *)modes;
- (FLClientState)state;
/** Starts connecting; NO with the reason if the settings do not allow a connection. */
- (BOOL)startWithProblem: (NSString **)problem;
- (void)stop;
- (BOOL)publish: (FLCommand *)command problem: (NSString **)problem;

@end
