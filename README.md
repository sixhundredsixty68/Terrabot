# Terrabot

An Android helper that builds houses in **Terraria (mobile)** for you.
It floats a control panel over the game, shows a ghost preview of the house, and places every block by tapping the screen through Android's Accessibility service.

No mods, no root, and nothing is sent to the internet.

## Download

Every push to `main` builds a fresh APK:

**[Download TerrabotBridge.apk](https://github.com/sixhundredsixty68/Terrabot/releases/download/latest/TerrabotBridge.apk)**

## Features

- 3 blueprints, each a valid NPC house (walls, light, door, chair, table, 60+ tiles):
  - **Gabled Cabin** (12×8): pitched roof and two windows
  - **Glass Villa** (12×8): big glass walls and a flat roof
  - **Castle Tower** (9×8): battlements on top
- Picks the right hotbar slot by itself for every layer
- Builds in a safe order: floor → back walls → windows → frame → roof → door → torch → chair → table
- Ghost grid preview you can move and resize
- Stop button at any time

## Setup

1. Install the APK (allow installs from unknown sources if Android asks).
2. Open **Terrabot Bridge** and press **2) Turn on touch access**.
   Find **Terrabot touch helper** under *Installed services* and turn it on.
   On Android 13+, if it is greyed out, press **Unlock**, tap ⋮ and choose *Allow restricted settings*.
3. Optional: **3) Test tap** turns the target green if touch access works.
4. Press **4) House builder panel**, then open Terraria.

## Hotbar layout

| Slot | Item |
|---|---|
| 1 | Main block (e.g. Wood) |
| 2 | Roof block (e.g. Red Brick, Stone) |
| 3 | Background wall (e.g. Wood Wall) |
| 4 | Glass Wall |
| 5 | Door |
| 6 | Torch |
| 7 | Chair |
| 8 | Table |

## Building a house

1. Stand on flat ground and press **Calibrate**, then tap in order:
   hotbar slot 1 → hotbar slot 2 → the ground tile for the house's bottom-left corner → the ground tile exactly 5 tiles to its right.
2. If the coloured grid is not exactly on the tiles, fix it with the arrows and **Tile −/+**.
3. Walk to the middle of the grid (away from where the chair and table go).
4. Press **▶ Build**. Press **■ Stop** at any time.

The whole house has to be within your character's reach, which is why the blueprints are at most 12 tiles wide and 8 tall.

## House Planner Core (v0.4.0, in progress)

`HousePlanner.kt` is a deterministic planning engine for a future autonomous builder. Given a `WorldSnapshot` (tiles marked EMPTY / SOLID / WALL / LIQUID / UNKNOWN, plus the hotbar), it:

- searches the scan for a clear, fully known, ground-supported site
- refuses to touch existing blocks or background walls, and never treats UNKNOWN as empty
- checks the hotbar has every material (using whichever slot actually holds it)
- picks a blueprint from `Blueprints.kt` and outputs ordered `SelectSlot` / `Place` operations in the same layer order as the overlay builder
- refuses with reasons when the snapshot is partial, malformed, or anything is uncertain

**Not yet implemented:** the app cannot read the Terraria world yet, so nothing feeds the planner in the app. World scanning, character movement and autonomous building are later milestones. The overlay builder works exactly as before.

## Project

- `app/src/main/java/com/terrabot/bridge/`
  - `MainActivity.kt`: setup screen
  - `TerrabotAccessibilityService.kt`: taps and the overlay host
  - `OverlayController.kt`: floating panel, ghost grid, calibration, builder
  - `Blueprints.kt`: house designs and build order
  - `HousePlanner.kt`: deterministic planning core (not wired to the UI yet)
  - `CaptureService.kt`: screenshot test
- `.github/workflows/build-apk.yml`: builds the APK and publishes the `latest` release

Built with Kotlin, Android Gradle Plugin 8.6.1, min SDK 26.
