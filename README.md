# Media Viewer for Android

A fast Android app for browsing local media folders and watching them as a slideshow. It is built for folders with tens of thousands of GIFs, videos and images, and it:

- shows as much content as possible: an edge-to-edge grid of thumbnails with almost no chrome;
- is driven mainly by touch, with full keyboard, mouse and TV-remote support;
- never blocks: folders stream in, thumbnails load only for what is on screen, and errors never interrupt.

One APK runs on phones, tablets, foldables, Chromebooks, Samsung DeX and Android TV (Android 8.0+, API 26).

<p align="center">
  <img src="docs/screenshots/folder.png" width="300" alt="A folder of photos: folder tiles with a collage of what is inside, photo thumbnails edge to edge">
  &nbsp;
  <img src="docs/screenshots/editor.png" width="300" alt="The text editor colouring one of the app's Kotlin files">
</p>

The screenshots come from `ScreenshotTest` (`./gradlew :app:testDebugUnitTest --tests '*ScreenshotTest*'`), which renders the app with Robolectric and Roborazzi.

The original task description is kept in [docs/SPEC.md](docs/SPEC.md).

## Contents

1. [Features](docs/FEATURES.md)
2. [Using the app](docs/USAGE.md)
3. [How it works](docs/ARCHITECTURE.md)
4. [Building and checking](docs/BUILDING.md)
5. [Performance and the reference folder](docs/PERFORMANCE.md)
6. [Limitations and open questions](docs/LIMITATIONS.md)

Each section is a file in `docs/`; a reference such as "README §3.11" means that section number in the matching file.
