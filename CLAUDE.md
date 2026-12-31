# Notes for working on Jetlag Planner

- Package `de.rafael.jetlag`. Build: `JAVA_HOME=~/tools/jdk17 ANDROID_HOME=~/tools/android-sdk ./gradlew -q testDebugUnitTest assembleRelease`. Install the release build: Android never optimises debuggable apps. It is signed with the same debug key.
- `Planner.kt` holds all the rules; keep it free of Android classes so the tests run on the JVM.
  `PLAN_DUMP=<file> ./gradlew testDebugUnitTest --rerun-tasks` writes both sample plans as text, for checking by eye.
- The app starts without trips. No real flights in the code, tests, pictures or release notes: `Samples` in `PlannerTest.kt` are made up.
- Every version bump: GitHub release with the APK (`jetlag-planner-<version>.apk`).
- Install with `--user 0` on the S23 (not the Secure Folder). Follow the Nightline look: navy/teal/amber, system light/dark.
- Texts stand in both languages where they are used: `tr("English", "Deutsch")` (`Lang.kt`). Language and appearance follow the phone unless chosen in the settings. Colours, top bar and settings page are in `Nightline.kt`, which is the same file in all of the owner's Compose apps: change it everywhere or not at all.
- **Airport time** (0.12): `AirportTime.kt` reads the field "At the airport": hours before departure (`Trip.airportBefore`, moves with the flight) or a time (`Trip.airportBy`). The planner and the line under the field both use `airportInstant()` and `leaveInstant()`.
