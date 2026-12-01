#!/system/bin/sh
# BLE advertisements for minible and the week-long log in /data/minible, see BleScan.java. The su domain, because
# apps may connect to its sockets (jdwpallow) and the adbd domain this service starts in has no such rule.
mkdir -p /data/minible
chmod 700 /data/minible
CLASSPATH=/system/framework/blescan.jar exec runcon u:r:su:s0 app_process /system/bin BleScan
