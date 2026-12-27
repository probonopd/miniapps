// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package provision

import (
	"strings"
	"testing"
)

// The device's answer to "provision --app": only a device that took this proposal and has the login this PC notes
// for it may be noted.
func TestTheDevicesAnswerToAProposal(t *testing.T) {
	for _, c := range []struct {
		name, done, wantID string
		wantErr            string
	}{
		{"taken, the login is the proposal's", "n1 \n", "", ""},
		{"taken, the changed login this PC knows stays", "n1 aa\n", "aa", ""},
		{"the device keeps a login this PC does not have", "n1 bb\n", "", "which this computer does not have"},
		{"the device keeps another change's login", "n1 bb\n", "aa", "which this computer does not have"},
		{"an earlier proposal's answer", "n0 \n", "", "did not take"},
		{"no answer", "", "", "did not take"},
	} {
		err := checkTaken("tv", c.done, "n1", c.wantID)
		if (err == nil) != (c.wantErr == "") || (err != nil && !strings.Contains(err.Error(), c.wantErr)) {
			t.Errorf("%s: %v", c.name, err)
		}
	}
}
