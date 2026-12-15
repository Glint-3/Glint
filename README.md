# Glint

A calm, fast media player for Android TV. Your playlist, beautifully organised. From 3.1.0 it also runs on Android tablets, by touch, with downloads.

> **Glint Is A Player.** It comes with no channels and no content. You add your own playlist from your provider.

## Status

Glint is released, and the newest version is always under [Releases](https://github.com/Glint-3/Glint/releases/latest).

| Check | State |
|---|---|
| Quick check after every change | ![1 Check](https://github.com/Glint-3/Glint/actions/workflows/1-check.yml/badge.svg?branch=Test) |
| Test build | ![2 Test Build](https://github.com/Glint-3/Glint/actions/workflows/2-test-build.yml/badge.svg?branch=Test) |
| Night tests on pretend TVs | ![3 Night Tests](https://github.com/Glint-3/Glint/actions/workflows/3-night-tests.yml/badge.svg) |

The night tests show their state here after their first night.

## What Glint Does

- One Home for films, series and live TV, with Continue Watching.
- Every version of a film as one title, with scores and posters.
- A TV guide for your channels.
- A family library shared with one code.
- A PIN lock for settings, playlists and adult categories.
- Made for the remote: nothing needs a mouse or a keyboard.

## Pictures

![Home: a large picture of the highlighted title, with its scores and story, above rows of posters](Docs/pictures/home.jpg)

| | |
|---|---|
| ![A title's page: story, Play, Trailer, My list](Docs/pictures/title-page.jpg) | ![Movies: rows to browse, with a best-rated ten](Docs/pictures/movies.jpg) |
| **A page for every title** | **Movies and Series in rows** |
| ![Live TV: channels on the left, a preview and what is on now and next](Docs/pictures/live-tv.jpg) | ![The player on a channel: what is on now, next and later](Docs/pictures/player.jpg) |
| **Live TV with a preview and a guide** | **The player** |
| ![Search: one box for movies, series, channels and people](Docs/pictures/search.jpg) | ![Settings: one list, plain words](Docs/pictures/settings.jpg) |
| **Search from one place** | **Settings in plain words** |

The pictures use films that are free to share: open films made by the Blender Foundation (Big Buck Bunny, Sintel, Cosmos Laundromat and others, CC BY) and classics whose rights have ended (Metropolis, The Kid, The General, Nosferatu and others). The channels and programmes are invented, and the video in them is the Sintel trailer (© Blender Foundation, CC BY). No provider's playlist appears in them.

## Install On Your TV

1. Get the app file: [Glint.apk](https://github.com/Glint-3/Glint/releases/latest/download/Glint.apk), always the newest version.
2. Bring it to the TV. The quick way: in the **Downloader** app on the TV, type the code **3157129** and press Go; it downloads the newest Glint. Or copy the file to a USB stick and open it with the TV's file manager. The TV asks once to allow installing from that app; say yes.
3. Open Glint and add your playlist, with the remote or from your phone. If your family has a library code, type it when Glint asks.

Glint needs Android 6 or newer. After this, Glint tells you on the TV when a newer version is out.

## What's New

Every version's notes are in [CHANGELOG.md](CHANGELOG.md).

## How This Project Is Organised

Two branches only: **Main** holds the clean released app, **Test** holds the work being tested. The three workflows and where to look for what are explained in [GUIDE.md](GUIDE.md).

## Privacy And Credits

- Your playlist details stay on your TV.
- Film and series information comes from TMDB. This product uses the TMDB API but is not endorsed or certified by TMDB.
- Scores come from MDBList when you add your own key.
- Avatar drawings are from [game-icons.net](https://game-icons.net) (CC BY 3.0).
- Other notices are in [licenses/](licenses/README.md).
