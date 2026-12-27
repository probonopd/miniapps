#!/bin/sh
# Host tests of the voice matching, the spoken station names, the number keys, the key assignment, the radio directory and the schedule actions. Usage: sh test.sh
set -eu
here=$(cd "$(dirname "$0")" && pwd)
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
javac -encoding UTF-8 -d "$out" "$here/java/org/minitv/ChannelMatcher.java" "$here/test/ChannelMatcherTest.java"
java -cp "$out" org.minitv.ChannelMatcherTest
javac -encoding UTF-8 -d "$out" "$here/java/org/minitv/SpokenName.java" "$here/test/SpokenNameTest.java"
java -cp "$out" org.minitv.SpokenNameTest
javac -encoding UTF-8 -d "$out" "$here/java/org/minitv/NumberEntry.java" "$here/test/NumberEntryTest.java"
java -cp "$out" org.minitv.NumberEntryTest
# Radio needs org.json, and it and KeyMap the Android classes they name: the Android jar of the build (sh build.sh fetches it).
android=$here/build/libs/android-all-11-robolectric-6757853.jar
javac -encoding UTF-8 -cp "$android" -d "$out" "$here/java/org/minitv/Radio.java" "$here/test/RadioTest.java"
java -cp "$out:$android" org.minitv.RadioTest
javac -encoding UTF-8 -cp "$android" -d "$out" "$here/java/org/minitv/KeyMap.java" "$here/test/KeyMapTest.java"
java -cp "$out:$android" org.minitv.KeyMapTest
javac -encoding UTF-8 -cp "$android" -d "$out" "$here/java/org/minitv/Schedule.java" "$here/java/org/minitv/RadioRun.java" "$here/test/ScheduleTest.java"
java -cp "$out:$android" org.minitv.ScheduleTest
