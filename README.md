# plooum-sky-android

Plooum Sky for Android: the sky above you, astronomical events and rocket launches (Kotlin, Jetpack Compose).

A native port of the "Ciel" page of the Plooum website. The app is standalone: no Plooum account, the astronomy is
computed on the phone ([Astronomy Engine](https://github.com/cosinekitty/astronomy), Kotlin port), the launches come
straight from [Launch Library 2](https://thespacedevs.com) (The Space Devs), the satellites' orbits from
[CelesTrak](https://celestrak.org), the cloud cover from [Open-Meteo](https://open-meteo.com) and the Kp index forecast
from [NOAA SWPC](https://www.swpc.noaa.gov). The interface is in French.

## Features

- **Dome**: the sky above you, zenith in the centre, north up and east on the left (a map held overhead): stars sized
  by magnitude, constellation lines and French names (toggle), Mercury to Saturn, the Moon with its phase lit toward
  the Sun, the Sun when it is up, a background that follows the Sun (day, civil, nautical and astronomical twilight,
  night). Drag sideways to move the time (the whole width is 6 h, ±12 h around the reference time); double tap or
  « Maintenant » goes back to now. Tap a planet, the Moon or the Sun for its altitude, direction, rise and set.
  « Ciel profond » (toggle) adds the Milky Way and 65 galaxies, clusters and nebulae, which fade in during the
  nautical twilight; tap one for its name, altitude, direction, kind and magnitude.
- **Vue 360°**: the sky around you in perspective, the ground below the horizon (stereographic projection around the
  direction looked at). « Boussole », on when the view opens, aims it with the phone's orientation sensors (rotation
  vector, true north from the magnetic declination): hold the phone up like a window on the sky. Turn it off to drag
  the view around. Pinch to zoom, tap a body for its name; a slider moves the time like the dome.
- **Passages**: the passes of the ISS and Tiangong in the next 7 days that can be seen (above 10°, the station lit by
  the Sun while the sky is dark enough, Sun under -6°), computed on the phone with SGP4 (ported from satellite.js).
  Tonight's are listed in « Ce soir » too. Two boxes add the passes in the Earth's shadow and in daylight, dimmed,
  saying why they cannot be seen. Tap a pass to show the dome at its highest point; the dome and the 360° view draw
  the satellites above the horizon and the dashed track of the pass under way.
- **Ce soir**: sunset, dark night (Sun under -18°), sunrise, the observing weather, the Moon (phase, illuminated
  part, rise and set), the planets visible tonight with their time range and best direction and the visible satellite
  passes.
- **Météo d'observation**: the cloud cover of each hour from sunset to sunrise as a band (clear under 25 %, cloudy
  over 60 %, hazy between) and a verdict (« Ciel dégagé de 22 h à 3 h », « Éclaircies … », « Couvert toute la
  nuit »…); a pictogram before the passes and events of the next 3 days.
- **Aurores**: « Aurores possibles : Kp 7,3 prévu vers 23 h » heads « Ce soir » when the highest Kp predicted for the
  next 24 hours (NOAA SWPC) reaches 7, or 5 from 55° of latitude, north or south.
- **Prochains événements** (400 days): solar and lunar eclipses visible from your place, close planet conjunctions,
  oppositions of Mars, Jupiter and Saturn, full Moons and supermoons, equinoxes and solstices, meteor shower peaks.
  Tap an event to show the dome at that moment.
- **Lancements**: the next launch (image, countdown, « Regarder » link when a webcast is announced), the ten after it
  and the last 24 hours, filter « Tous » / « Europe ».
- **Position**: the phone's, asked at each launch (coarse location permission, no Google Play services needed), or
  one chosen on a world map (Natural Earth countries, offline, pinch and zoom), kept until another is chosen. The
  chosen source is remembered: with the phone's selected and not found, the chosen position is shown, else Paris.
  Positions are rounded to 2 decimals (about 1 km) and stay on the phone.

Network use: Launch Library 2, two requests at most once an hour (WorkManager), within its free limit of
15 requests per hour; CelesTrak, one request per satellite at most every 12 hours (2 hours after a failure), while
the app is open; Open-Meteo, one request at most once an hour while the app is open, and at once when the position
changes (15 minutes after a failure); NOAA SWPC, one request at most every 3 hours while the app is open (30 minutes
after a failure). Launches, orbits and the forecasts are cached on the phone; a satellite whose fetch fails keeps its previous
elements, and passes are no longer computed from elements over 7 days old.

Planned: notifications (V3).

## Build

Requirements: JDK 17 and the Android SDK (platform `android-35`, build-tools `35.0.0`).

```bash
export JAVA_HOME=/path/to/jdk17 ANDROID_HOME=/path/to/android-sdk
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew testDebugUnitTest assembleDebug
```

The APK is `app/build/outputs/apk/debug/app-debug.apk`; install it with `adb install -r` on that path.
The GitHub Actions workflow « Build debug APK » (manual trigger) runs the same command and publishes the APK as an
artifact.

The Kotlin Astronomy Engine is published on JitPack (`com.github.cosinekitty:astronomy`), which the build fetches.

## Layout

| Path | What |
| --- | --- |
| `app/src/main/java/fr/plooum/sky/astro/` | Pure astronomy functions (`skyAt`, `eventsBetween`, `tonight`, `bodyInfo`), ported from `frontend/js/sky-astro.js`; SGP4 and the satellite passes (`satPasses`), from `frontend/js/sky-passes.js` |
| `app/src/main/java/fr/plooum/sky/data/` | Settings (DataStore), position, HTTP client, CelesTrak orbits, Open-Meteo forecast (night band, verdict), NOAA Kp forecast (aurora alert) and their caches |
| `app/src/main/java/fr/plooum/sky/launches/` | LL2 fetch, normalisation (from `backend/plooum/sky.py`), cache and WorkManager job |
| `app/src/main/java/fr/plooum/sky/ui/` | Compose screens: dome, 360° view, panels, launches, world map of the position picker |
| `app/src/main/assets/sky/sky-data.json` | Stars, constellations, meteor showers, deep-sky objects, generated by `scripts/convert-sky-data.mjs` |
| `app/src/main/assets/sky/milkyway.png` | Milky Way map (gray levels, RA × Dec, half a degree), copied by the same script |
| `app/src/main/assets/world/world-map.bin` | World map (countries, coasts, borders), generated by `scripts/convert-world-map.mjs` |
| `app/src/test/` | JVM unit tests (astronomy against published ephemerides, SGP4 and passes against satellite.js and the website, weather and aurora alerts against the website, launch normalisation and rate limiting) |

To regenerate the sky data from a checkout of the website repository:

```bash
node scripts/convert-sky-data.mjs ../SiteWeb
```

To regenerate the world map from the world-atlas package (npm, version 2.0.2):

```bash
npm pack world-atlas@2.0.2 && tar xzf world-atlas-2.0.2.tgz
node scripts/convert-world-map.mjs package
```

## Licences

MIT (see `LICENSE`). Third-party data and libraries: see `NOTICE` and `app/src/main/assets/LICENSES`
(d3-celestial BSD-3-Clause, IMO meteor showers, Astronomy Engine MIT, satellite.js MIT, world-atlas ISC from Natural
Earth, launch data by The Space Devs, orbits from CelesTrak, weather data by Open-Meteo, CC BY 4.0, Kp forecast by NOAA SWPC).
