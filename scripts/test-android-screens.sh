#!/usr/bin/env bash
set -euo pipefail
mkdir -p screen-tests
collect() {
    adb pull /sdcard/Android/data/com.draborneagle.draborntranslate.v5/files/ screen-tests/screens/ || true
    adb logcat -d -s AndroidRuntime TestRunner ActivityManager flutter DraBornTranslate LiveAudio > screen-tests/android.log || true
}
trap collect EXIT
adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w com.draborneagle.draborntranslate.v5.test/androidx.test.runner.AndroidJUnitRunner \
    | tee screen-tests/tests.log
grep -Eq '^OK \([1-9][0-9]* tests?\)' screen-tests/tests.log

if [[ $# -gt 0 ]]; then
    adb install -r -t "$1"
    test_class=com.draborneagle.draborntranslate.ScreenNavigationTest
    methods="$test_class#releasedMissionSearchAndReader,$test_class#cameraTranslationOpensFromHomeAndOffersBothReadingModes,$test_class#cameraSceneTimingArchivePlaysVehicleLinesAfterTheCameraStopsSeeingText,$test_class#liveAudioOpensFromHomeAndRemembersTheGtaEngine,$test_class#capicheShowsBrowserActionsAndWaitsForTheConsoleBeforeSharing,com.draborneagle.draborntranslate.LiveSpeechPlaybackTest"
    adb shell am instrument -w -e releasedMissionParity true -e class "$methods" \
        com.draborneagle.draborntranslate.v5.test/androidx.test.runner.AndroidJUnitRunner | tee screen-tests/released-tests.log
    grep -Fx 'OK (10 tests)' screen-tests/released-tests.log
fi
