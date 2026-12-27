# Contract between Fleet and `minitunnel NAME set-login`

Command: `minitunnel NAME set-login [--test-only]`
`NAME` is a minitunnel device name already known on this computer.

stdin: one JSON object, then EOF. The password is never an argument or environment variable.

    {"server": "host", "port": 8883, "tls": true, "user": "u", "password": "p",
     "passphrase": "owner key passphrase, empty if none"}

stdout: one line per event, flushed, tab separated:

    step <TAB> ID <TAB> run|ok|fail|skip <TAB> detail

IDs in order: local, connect, store, probe, trial, confirm, live, commit, record, callapp
`detail` is English, never contains a password. Last line: `result <TAB> ok|unchanged|changed-partly <TAB> text`.

exit: 0 done (with --test-only: all checks passed, nothing changed); 1 failed and the device uses the old login;
2 usage or bad input; 3 device uses the new login but a later step (record, callapp) failed.

## Added by the implementation (2026-12-27), to be agreed with Fleet

- stdin may also hold `"callapp": false`: leave the call app on the device alone (step `callapp` is then `skip`).
  Left out, the call app is changed when the device has one. Any other unknown key, or one of the six keys above
  left out, is bad input (exit 2): a mistyped `tls` must not mean "no TLS".
- exit 4 with `result <TAB> unknown <TAB> text`: the commit was sent and the device then answered on neither login
  (for 6 minutes), or an earlier change of this device is unfinished and the device cannot be asked. The device has
  its old or its new login, and neither exit 1 nor exit 3 would be true. Nothing is lost: the next `minitunnel NAME ...`
  command (set-login too) asks the device and puts this computer's file right. Until then neither login should be
  deleted at the broker.
- The result words match the exit codes one to one: `ok` 0, `unchanged` 1, `changed-partly` 3, `unknown` 4. With
  `--test-only` a pass is `ok`. Exit 2 has no result line and no step lines: one line `minitunnel: reason` on
  stderr, as Fleet's reader expects it.
- After a `fail` no further step lines follow, only the result. With `--test-only`, `commit`, `record` and `callapp`
  are `skip`. `live` is `skip` when no app on the device reports its state. `run` may come more than once for a step.
- SIGTERM or SIGINT before `commit` ends the change (the device goes back at once); from `commit run` on they are
  ignored until the result line, so that a commit is never left half done on purpose.

## Changed on 2026-12-27 (review and Fleet integration)

- A device that has no call app gives `step callapp skip` ("no call app on the device") and exit 0, without adb.
  The device says so itself; only a device that cannot tell (the app-hosted service) is asked over adb.
- With the call app asked for (no `"callapp": false`), a user name or password with a space at its ends or before
  a `#` fails at step `local` (exit 1, nothing sent): the call app's settings cannot hold it.
- After SIGTERM or SIGINT before `commit` the device is back on its old login when the command ends (at most 10 s
  later), and the next set-login is taken at once. The same when the command is killed or its tunnel breaks before
  step `confirm` is `ok`.
- `callapp fail` now also reads "the call app does not answer (too old for this)": the login goes sealed in a
  broadcast to the app's own receiver, no longer to a file on the card. The app need not be running.
