#!/bin/zsh
# Xcode Cloud runs this before every xcodebuild action (see RELEASING.md).
# Before an archive it stops the release when
#  - the tag does not match the app version (MARKETING_VERSION), e.g. tag v2026.12.0 for version 2026.12.0, or
#  - the vehicle files, reports or charge analysis no longer match their expected results.
# Xcode Cloud sets the build number itself (App Store Connect > Xcode Cloud > Settings > Build Number).
set -e
[ "$CI_XCODEBUILD_ACTION" = "archive" ] || exit 0
cd "$CI_PRIMARY_REPOSITORY_PATH"

version=$(sed -nE 's/^[[:space:]]*MARKETING_VERSION = ([^;]+);/\1/p' iOS/EVBatteryInspector.xcodeproj/project.pbxproj | sort -u)
if [ "$(echo "$version" | wc -l | tr -d ' ')" != "1" ]; then
  echo "error: the targets have different MARKETING_VERSION values: $version"
  exit 1
fi
if [ -n "$CI_TAG" ] && [ "$CI_TAG" != "v$version" ]; then
  echo "error: tag $CI_TAG does not match MARKETING_VERSION $version (expected v$version)"
  exit 1
fi

Tools/replay/run.sh
