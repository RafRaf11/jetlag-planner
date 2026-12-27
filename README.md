# Jetlag Planner

Android app that works out a day-by-day plan against jet lag for a trip: when to sleep,
when to get bright light and when to avoid it, coffee times, meals and naps, with reminders.

<p align="center">
  <img src="docs/screenshots/plan.png" width="240" alt="The plan for a day: bright light, coffee, meals and sleep, with the question whether you did it">
  <img src="docs/screenshots/trips.png" width="240" alt="Two trips with their flights">
</p>

<p align="center">
  <img src="docs/screenshots/tablet-plan.png" width="540" alt="Overview and day plan side by side on a tablet">
  <img src="docs/screenshots/tall-plan.png" width="220" alt="The same on a tablet held upright">
</p>

<p align="center"><sub>Phone and tablet, with a made-up trip.</sub></p>

- Add a trip under **Trips** and enter its flights with local times; the time difference and direction come from the airports.
- Your usual night (bedtime, wake-up) anchors the body clock model (low point 2 h before waking).
- Before departure the nights shift 1 h a day; after arrival the clock moves about 1.5 h a day
  going west and 1 h a day going east, if the light advice is followed.
- On long flights that cross your body's night, it tells you when to sleep on the plane.
- After each step it asks how it went, and adjusts the plan.
- Reminders are exact alarms, rescheduled after reboots and time-zone changes.
- English and German, light and dark, and a two-pane layout for tablets.
- No account and no internet access: trips and answers stay on the device.

About 40 airports are built in. For any other, type its time zone, such as `Europe/Lisbon`.

**Rule-of-thumb model, not medical advice.**

## Install

Needs Android 9 or newer. Get the APK from Releases; Android may ask you to allow installing apps from your browser.

## Build

    ./gradlew testDebugUnitTest assembleRelease

Needs JDK 17 and the Android SDK. The planner (`Planner.kt`) is plain Kotlin with unit tests (`PlannerTest.kt`).

## License

[GPL-3.0](LICENSE)
