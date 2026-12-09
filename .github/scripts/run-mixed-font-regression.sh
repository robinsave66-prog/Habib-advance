#!/usr/bin/env bash
set -Eeuo pipefail

echo "Waiting for Android API 30 emulator..."
timeout 120s adb wait-for-device
api_level=""
boot_completed=""
for attempt in $(seq 1 24); do
  api_level="$(timeout 15s adb shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r' || true)"
  boot_completed="$(timeout 15s adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)"
  if [[ "$api_level" == "30" && "$boot_completed" == "1" ]]; then
    echo "Emulator is responsive (API $api_level)."
    break
  fi
  echo "Emulator not ready (attempt $attempt/24; API=$api_level; boot=$boot_completed)."
  sleep 5
done
test "$api_level" = "30"
test "$boot_completed" = "1"

adb logcat -c
echo "Running embedded Type0 font ToUnicode Unicode-Latin regression test..."
gradle --no-configuration-cache connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.example.engine.pdfbox.PdfCraftNativeTextEditEngineInstrumentedTest#editsUnicodeLatinTextThroughEmbeddedType0ToUnicodeMap

echo "Running custom Type 3 Encoding/Differences + ToUnicode regression test..."
gradle --no-configuration-cache connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.example.engine.pdfbox.PdfCraftNativeTextEditEngineInstrumentedTest#deletesAppGeneratedType3TextUsingItsToUnicodeMapping

echo "Running safe rejection test for missing glyphs in subset-embedded fonts..."
gradle --no-configuration-cache connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.example.engine.pdfbox.PdfCraftNativeTextEditEngineInstrumentedTest#rejectsVietnameseReplacementWhenSubsetFontLacksNewGlyphs

echo "Running Vietnamese Latin Extended Additional Type0 regression test with a full embedded font..."
gradle --no-configuration-cache connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.example.engine.pdfbox.PdfCraftNativeTextEditEngineInstrumentedTest#editsVietnameseLatinExtendedAdditionalTextWithFullEmbeddedType0Font

echo "=== PdfCraft style diagnostics ==="
adb logcat -d -v threadtime -s PdfCraftStyleRange:I
