#!/system/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Display off and on for minitv: while the flag file exists, the backlight is 0; afterwards it
# gets back the level it had. Panel, touch and Android keep running, so playback, voice control
# and calls go on.
#
# MediaTek AAL: with AAL initialized at boot, the kernel switches the backlight off for a 0 but
# leaves switching it back on to the aal service (ddp_aal.c, disp_aal_notify_backlight_changed).
# Without that service a dark display stays dark until a reboot, so nothing is darkened unless aal
# runs. Panel power (fb0 blank, SurfaceFlinger power mode) is not touched: the panel did not
# come back from either on this Echo.
FLAG=/data/media/0/minitv/screen-off
BL=/sys/class/leds/lcd-backlight/brightness
# While dark, the CPU runs at its lowest speed: Android only saves power for a "screen off" it never sees here (the
# panel stays on, only the backlight is 0). Tried with the display off: at 600 MHz instead of 1300 the load about
# doubles and MediaTek's hotplug (/proc/hps) brings a third core online by itself, which it also manages without
# us; nothing else changed. The governor before is restored when the display comes back.
GOVERNOR=/sys/devices/system/cpu/cpu0/cpufreq/scaling_governor

off=0
saved=
governor=
# Every start (boot, restart) forgets an old request: a dark Echo must never survive a power cycle,
# and Android must get its write access to the backlight back, and the CPU its normal governor.
rm -f "$FLAG"
chmod 0664 "$BL"
[ "$(cat "$GOVERNOR")" = powersave ] && echo interactive > "$GOVERNOR"
while true; do
    if [ -e "$FLAG" ]; then
        if [ "$off" = 0 ]; then
            start aal
            if [ "$(getprop init.svc.aal)" = running ]; then
                saved=$(cat "$BL")
                echo 0 > "$BL"
                # Android (automatic brightness, Amazon's day and night modes) keeps writing its level;
                # resetting it afterwards made the dark display flash. Read-only stops those writes (also
                # ours: root gets no write access to it either, hence after the 0).
                chmod 0444 "$BL"
                governor=$(cat "$GOVERNOR")
                echo powersave > "$GOVERNOR"
                off=1
                log -t echoscreen "display off (backlight was $saved), CPU $governor -> powersave"
            else
                log -t echoscreen "aal does not run: display left on, it could not be switched on again"
                rm -f "$FLAG"
            fi
        fi
    elif [ "$off" = 1 ]; then
        # Never 0, which would leave the display dark (a request that came before Android had set any level).
        [ "${saved:-0}" -gt 0 ] || saved=90
        chmod 0664 "$BL"
        echo "$saved" > "$BL"
        # Never left at powersave by a lost value: interactive is the Echo's own default.
        echo "${governor:-interactive}" > "$GOVERNOR"
        off=0
        log -t echoscreen "display on (backlight $saved), CPU ${governor:-interactive}"
    fi
    sleep 1
done
