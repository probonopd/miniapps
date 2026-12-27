# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: BSD-2-Clause

# sudo drops GNUSTEP_MAKEFILES and the PATH to the GNUstep tools.
ifeq ($(GNUSTEP_MAKEFILES),)
 export PATH := $(PATH):/System/Library/Tools
 GNUSTEP_MAKEFILES := $(shell gnustep-config --variable=GNUSTEP_MAKEFILES 2>/dev/null || /System/Library/Tools/gnustep-config --variable=GNUSTEP_MAKEFILES 2>/dev/null)
endif
ifeq ($(GNUSTEP_MAKEFILES),)
 GNUSTEP_MAKEFILES := /System/Library/Makefiles
endif
export GNUSTEP_MAKEFILES
# Before common.make, which derives the install paths from it.
GNUSTEP_INSTALLATION_DOMAIN = SYSTEM
include $(GNUSTEP_MAKEFILES)/common.make

APP_NAME = Fleet

Fleet_OBJC_FILES = \
	main.m \
	FLBrokerSettings.m \
	FLMessage.m \
	FLDevice.m \
	FLFleet.m \
	FLMessageOptions.m \
	FLSchedule.m \
	FLSchedulePane.m \
	FLSheet.m \
	FLScheduleEntryPanel.m \
	FLCommand.m \
	FLSavedMessages.m \
	FLMQTTClient.m \
	FLPane.m \
	FLNowPane.m \
	FLListPanes.m \
	FLTextPanes.m \
	FLDeviceCell.m \
	FLMainWindowController.m \
	FLPreferencesController.m \
	FLSavedMessagesController.m \
	FLMessageOptionsFields.m \
	FLAppDelegate.m

Fleet_APPLICATION_ICON = Fleet.png
Fleet_RESOURCE_FILES = Resources/Fleet.png

Fleet_LANGUAGES = English German
Fleet_LOCALIZED_RESOURCE_FILES = Localizable.strings

# libmosquitto 2.0 or newer, found through pkg-config on Linux and FreeBSD alike.
MOSQUITTO_CFLAGS := $(shell pkg-config --cflags libmosquitto)
MOSQUITTO_LIBS := $(shell pkg-config --libs libmosquitto)
ifeq ($(MOSQUITTO_LIBS),)
 $(error libmosquitto was not found (pkg-config libmosquitto); see README.md for the package to install)
endif

ADDITIONAL_OBJCFLAGS += -Wall $(MOSQUITTO_CFLAGS)
ADDITIONAL_GUI_LIBS += $(MOSQUITTO_LIBS) -lpthread

include $(GNUSTEP_MAKEFILES)/application.make
