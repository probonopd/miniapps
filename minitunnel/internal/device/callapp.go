// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package device

import (
	"context"
	"errors"
	"os"
	"os/exec"
	"strings"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/login"
)

const (
	callPackage    = "org.minicall"
	packageManager = "/system/bin/pm"
)

// CallApp tells the PC whether the call app is installed (login.CallAppYes, login.CallAppNo, or "" when that
// cannot be told from here), so that a device without one is not asked for it over adb, which such a device may
// not even have. A variable for the tests.
var CallApp = callApp

func callApp() string {
	if _, err := os.Stat(packageManager); os.IsNotExist(err) {
		// No Android: there are no apps.
		return login.CallAppNo
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	out, err := exec.CommandContext(ctx, packageManager, "path", callPackage).Output()
	var exit *exec.ExitError
	if err != nil && (!errors.As(err, &exit) || ctx.Err() != nil) {
		return ""
	}
	if strings.Contains(string(out), "package:") {
		return login.CallAppYes
	}
	// Android hides other apps from an ordinary app, so only root and the shell user can be sure of a "no".
	if uid := os.Getuid(); uid == 0 || uid == 2000 {
		return login.CallAppNo
	}
	return ""
}
