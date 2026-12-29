#!/usr/bin/env bash
# Runs the tests that need nothing but this computer: planning, parsing, review, reports, memory
# search, encryption (core), and the Android layer on a simulated Android framework (app):
# database persistence, alarm scheduling, restart recovery, the assistant without a model.
source "$(dirname "$0")/common.sh"
need_jdk
./gradlew :core:test :engine:test :app:testDebugUnitTest "$@"
echo "Unit tests passed. Reports: core/build/reports/tests, app/build/reports/tests"
