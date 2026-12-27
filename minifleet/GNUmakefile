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
	FLCall.m \
	FLCallSetup.m \
	FLCallHelper.m \
	FLCallMedia.m \
	FLCallWindowController.m \
	FLLoginChange.m \
	FLLoginSheet.m \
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

# Calls from this computer (FLCall*): sound through SDL2, picture through FFmpeg's libraries, on every system alike.
CALL_PACKAGES := sdl2 libavcodec libavdevice libavformat libavutil libswscale
CALL_CFLAGS := $(shell pkg-config --cflags $(CALL_PACKAGES))
CALL_LIBS := $(shell pkg-config --libs $(CALL_PACKAGES))
ifeq ($(CALL_LIBS),)
 $(error SDL2 or FFmpeg's libraries were not found (pkg-config $(CALL_PACKAGES)); see README.md for the packages to install)
endif

ADDITIONAL_OBJCFLAGS += -Wall $(MOSQUITTO_CFLAGS)
FLCallMedia.m_FILE_FLAGS += $(CALL_CFLAGS)
ADDITIONAL_GUI_LIBS += $(MOSQUITTO_LIBS) $(CALL_LIBS) -lpthread

# The two programs a call needs, taken into the application: minicall's call engine (built by
# ../minicall/helper/build.sh host, a static Linux program) and minitunnel, which signs babyphone requests.
CALL_ENGINE ?= ../minicall/helper/out/host/baresip
CALL_SIGNER ?= ../minitunnel/build/minitunnel

include $(GNUSTEP_MAKEFILES)/application.make

# Asked every time: only minitunnel's own makefile knows whether its sources changed.
.PHONY: call-signer
call-signer:
	$(MAKE) -C ../minitunnel build/minitunnel

after-Fleet-all:: call-signer
	$(ECHO_NOTHING)cp -f $(CALL_SIGNER) $(APP_NAME).app/Resources/minitunnel$(END_ECHO)
	$(ECHO_NOTHING)if [ -f $(CALL_ENGINE) ]; then \
	  install -m 755 $(CALL_ENGINE) $(APP_NAME).app/Resources/minicall-helper; \
	else \
	  echo "No call engine at $(CALL_ENGINE): this Fleet will not call or watch devices (see README.md)."; \
	  rm -f $(APP_NAME).app/Resources/minicall-helper; \
	fi$(END_ECHO)
