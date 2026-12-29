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

## House Planner Core (v0.4.0)

`HousePlanner.kt` is a deterministic planning engine for a future autonomous builder. Given a `WorldSnapshot` (tiles marked EMPTY / SOLID / WALL / LIQUID / UNKNOWN, plus the hotbar), it:

- searches the scan for a clear, fully known, ground-supported site
- refuses to touch existing blocks or background walls, and never treats UNKNOWN as empty
- checks the hotbar has every material (using whichever slot actually holds it)
- picks a blueprint from `Blueprints.kt` and outputs ordered `SelectSlot` / `Place` operations in the same layer order as the overlay builder
- refuses with reasons when the snapshot is partial, malformed, or anything is uncertain

Since v0.5.0 the experimental World Scanner can feed it from a screenshot (see below). World scanning, character movement and autonomous building are later milestones. The overlay builder works exactly as before.

## World Scanner (v0.5.0, experimental, untested in-game)

`WorldScanner.kt` turns one screenshot into a tile grid for the planner.

How to try it:
1. In Terraria, open the builder panel and press **Calibrate** (the scanner reuses that calibration), then close the panel so it doesn't cover the tiles.
2. In Terrabot press **5) Scan Terraria screen**, allow capture, switch to Terraria. It captures after 6 seconds.
3. Open Terrabot → **6) Scanner preview**: the screenshot with the classified grid, scan boundary, masks, calibration, counts, and a **Run HousePlanner** button.

What it actually does:
- Maps screen pixels ↔ tiles from the calibration (tile (0,0) = the builder's bottom-left tile)
- Classifies each fully visible tile from pixel colour and texture, with a confidence per tile:
  - EMPTY only for smooth, bright, sky-blue tiles (daytime surface sky)
  - SOLID for textured, well-lit tiles
  - LIQUID for bright orange-red (lava); water is only a low-confidence guess
  - WALL is only a low-confidence guess
- Anything below the confidence threshold (0.6) is stored as **UNKNOWN**, and so are tiles that are dark, mixed (half-hidden, sloped, or grid misaligned), cut by the screen edge, under the game's UI, or in the area around the screen centre where the player usually stands
- Produces a `WorldSnapshot` with origin, size, tiles and completeness. The **player is null and every hotbar slot is Unknown**, because neither is detected yet, so HousePlanner will always refuse on materials for now. The preview also shows a terrain-only site check

Limitations (be aware):
- **Not tested on real Terraria 1.4.4.9.6 screenshots yet.** The colour thresholds and UI mask positions are first guesses
- It does not know tile IDs. It can't tell platforms, furniture, half-blocks or slopes from full blocks, and walls vs blocks in shadow are unreliable
- Underground, at night, or in caves, almost nothing will be EMPTY, so the planner will find no site. That is intentional, so unseen tiles are never treated as empty
- Coordinates only apply to that one screenshot; they are not Terraria world coordinates
- Pixels must line up with the overlay calibration: the scan uses the real screen size at capture time
- Nothing here taps the screen or builds anything

## AI Architect (v0.6.0, needs your own API key)

**7) 🤖 AI Architect** sends your request to a real language model and gets back an original house design. Nothing is built automatically.

How it works:
1. You pick a provider and type the base URL, the model name, and **your own API key**:
   - **OpenAI-compatible** `POST {base}/chat/completions` with a Bearer key. Works with OpenAI, OpenRouter, Groq, and other compatible services
   - **Google Gemini** `generateContent`, with the key sent in the `x-goog-api-key` header
   - **Free, no key:** the "Use free AI" button fills in Pollinations (`https://text.pollinations.ai/v1`, model `openai`). It is limited to about 1 reply every 45 seconds per network, and the app waits automatically. In a manual test on 2026-12-29 it answered correctly, but its designs were weak and broke the rules, so expect it to fail validation often. A stronger model, like a Gemini key, works better
2. You type in the materials you have (optional) and choose whether to use the last scan (optional, experimental).
3. The model receives a system prompt (legend + Terraria housing rules + size limits), your request, the materials, and the scan as an ASCII grid where `?` means unknown = blocked.
4. It replies with JSON: name, description, width, height, `rows` (tile grid), rooms, notes. The grid uses the Blueprints legend plus `P` (platforms / stairs, hotbar slot 9).
5. `DesignValidator` checks:
   - structure: size up to 20×14, legend, row lengths, rooms inside the grid
   - Terraria housing rules: door gap and frame, chair and table placement and support, a torch, an enclosed room with background walls everywhere and 60 to 750 tiles including its frame, an entrance
   - with a scan: the site, ground support and materials, by reusing HousePlanner (UNKNOWN is never empty)
6. If anything fails, the errors go back to the model for a revision (3 attempts max).
7. The screen shows the coloured design, its rooms, errors and warnings, each attempt, and a tile-by-tile plan in the builder's layer order.

Security:
- No API key is in the code or the APK
- Your key is encrypted with an AES-256-GCM key kept in the Android Keystore, and backups are off
- Requests go directly from the phone to your provider over HTTPS. **Delete saved API key** removes it

What needs what:
- **Works without a key:** everything else in the app, and the validator (used by the tests)
- **Needs internet (and a key, except for the free option):** generating designs. Usage is billed by your provider. Some providers may be unreachable from some countries
- Plain-HTTP local servers (like Ollama on your LAN) are blocked by Android's cleartext policy; only HTTPS endpoints work

Limitations:
- Design quality depends on the model. Small models often fail validation 3 times
- The validator covers the main housing rules, not every Terraria rule (for example biome, or valid-wall exceptions)
- Materials are what you type in; the hotbar is not read from the screen
- The scan side is still experimental and untested in-game
- Designs aren't sent to the builder yet, and there's no automatic building

## Project

- `app/src/main/java/com/terrabot/bridge/`
  - `MainActivity.kt`: setup screen
  - `TerrabotAccessibilityService.kt`: taps and the overlay host
  - `OverlayController.kt`: floating panel, ghost grid, calibration, builder
  - `Blueprints.kt`: house designs and build order
  - `HousePlanner.kt`: deterministic planning core (not wired to the UI yet)
  - `CaptureService.kt`: screenshot test and delayed Terraria scan capture
  - `WorldScanner.kt`: screenshot → tile grid → WorldSnapshot (pure Kotlin, unit-tested)
  - `ScanPreviewActivity.kt`: scanner preview + run planner
  - `LastScan.kt`: shared access to the last scan + builder calibration
  - `ArchitectDesign.kt`: AI design model, JSON parser, DesignValidator
  - `ArchitectAgent.kt`: prompts, revision loop, OpenAI-compatible and Gemini clients
  - `SecureKeyStore.kt`: Keystore-encrypted API key storage
  - `ArchitectActivity.kt`: AI Architect screen
- `.github/workflows/build-apk.yml`: builds the APK and publishes the `latest` release

Built with Kotlin, Android Gradle Plugin 8.6.1, min SDK 26.
