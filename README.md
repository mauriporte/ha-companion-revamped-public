# HA Companion for Wear OS

A Home Assistant client for Wear OS watches that mirrors one of your dashboards live, in a round-screen, HA-styled UI. Built and used daily on a Fossil Gen 6 (Wear OS 3); works over the watch's Wi‑Fi or the phone's Bluetooth.

## What it does

- **Home:** Favoritos / Chats / Menús / Áreas / Resúmenes (crown scrolls). Press and hold a section to reorder them with ▲ ▼; the order is saved on the watch.
- **Favoritos:** the entities under the `Favoritos` heading of your dashboard, 3 per page, swipe left/right. Everyday controls first, then cameras, then protected switches.
- **Menús:** every heading after an `Apps` heading becomes a menu (e.g. one per server, listing its container switches).
- **Áreas:** the area cards under an `Áreas` heading open their subviews; each subview's headed sections become sub-menus (single-item sections are pooled into "Más").
- **Resúmenes:** a home summary (alarm, lights on, weather, away mode) and arc gauges (CPU / RAM / disk, temperature in the middle) per server from `config.json`.
- **Cameras:** full-screen picture; tap to capture and re-fetch (made for snapshot cameras such as Verisure). Every camera on the dashboard is also one screen away (route `cams`).
- **Chats (optional):** recent chats from every network bridged by [Beeper](https://www.beeper.com) (WhatsApp, Telegram, Instagram…) with the last message, through the [ha-beeper](https://github.com/mauriporte/ha-beeper) integration (needs Beeper Desktop running and an admin HA token). Read messages, photos inline, videos with a preview, links that open on the paired phone; reply by keyboard, dictation or quick replies, or send a voice note, each confirmed with ✗ / ✓ first.
- **Looks like your dashboard:** card names, HA theme colors, MDI icons and app logos (PNG) from the cards.
- **Safety:** kill switches (`*kill_switch*`) and locks ask ✗ / ✓ first; the alarm arms only from its own ALARMA prompt.
- **Alarm:** arms total (`alarm_arm_away`); if the panel rejects it because zones are open and Verisure OWA's `verisure_owa.force_arm` is available, force-arms skipping those zones and shows which.
- **Tiles:** a round tile with a center button (opens the ALARMA prompt, or Favoritos when no alarm is configured; optional logo) and 8 buttons around it, one every 45°, showing live state, configured in `config.json` (`ring`); and an **Alarma** tile with just a big shield (red when armed) that opens the ALARMA prompt.
- **Assistants (optional):** up to four HA Assist agents, each with a Hablar (push-to-talk) and an Escribir (keyboard/dictation) tile, plus a complication for the first one. With two set up, the first one's tiles show both side by side, so the second one needs no tiles of its own. A third and fourth (say, external AIs such as Claude and Gemini) get their own pair of tiles, Asistentes 3 y 4, the same way. Set them in `config.json` under `assistants` (`name`, `agent`, `pipeline` and an optional language `select`); the answer is shown on the watch. A conversation continues for 10 minutes after the last reply.
- **PTT (push-to-talk, optional):** the first card on the home list opens a big button for the first assistant: tap to start and tap to send, or hold to talk and release to send; slide sideways while holding cancels; 30 s limit; a buzz on start and send. The pipeline runs on to TTS and the answer plays on the watch speaker, so give it a pipeline with TTS: `pttPipeline` in `config.json` (blank = the first assistant's `pipeline`). STEM_1, once mapped to «PTT» in Wear OS Settings → Customise buttons: one press starts, a double press sends.
- **Accent:** the assistant screen and tiles use orange, or `files/accent` (`#RRGGBB`) pushed onto one watch, or an `accent` from the JSON at `accentUrl` (read with the HA token, so several devices can share one colour).
- **Connectivity:** one WebSocket while the app is open, subscribed only to the entities shown; tries the home address, then the remote one, and remembers which worked.

## Setup

1. Copy `watch/config.example.json` to `watch/app/src/main/assets/config.json` and fill in your addresses, dashboard url_path, entities, servers and ring buttons.
2. Optional: put a square image at `watch/app/src/main/res/drawable-nodpi/m_logo.jpg` for the tile's center (★ without it).
3. Build: `cd watch && ./gradlew assembleDebug` (needs JDK 17+ and the Android SDK).
4. Install with ADB over Wi‑Fi: `adb connect <watch-ip>:5555` then `adb install -r app/build/outputs/apk/debug/app-debug.apk`.
5. Create a long-lived access token in HA (Profile → Security) and run `watch/set-token.ps1 -Watch <watch-ip>:5555`. The script uses `run-as`, so it needs the debug build; afterwards you can install the optimized `assembleRelease` build over it (`install -r` keeps the token).
6. Add the tiles: long-press a tile → + → HA Companion and/or Alarma.
7. Assistants (optional): fill in `assistants` with your conversation agent ids and assist pipeline ids (Settings → Voice assistants), then add the Asistente tiles.
8. Chats (optional): install [ha-beeper](https://github.com/mauriporte/ha-beeper) in HA; the watch asks for the microphone the first time you record a voice note.

## Dashboard conventions

The app reads the `sections` view with path `overview` in the configured dashboard and splits it by heading cards: `Favoritos`, `Áreas` (area cards with `navigation_path` to subviews), `Apps` (every following heading is a menu). Visibility conditions and tap actions are ignored when collecting entities.

## Notes

- UI text is in Spanish.
- A rejected token stops reconnect attempts, so it can't get the watch's IP banned by `http.ip_ban`.
- Tested on a Fossil Gen 6 (416×416, Android 11 / API 30).
