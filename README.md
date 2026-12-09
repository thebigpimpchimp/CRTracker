# CR Spectator Tracker

An Android overlay for spectating Clash Royale (TV Royale, clan/friendly battle spectating,
replays). It tracks, for both players:

- **Elixir**: starts at 5, refills at 1 per 2.8 s, goes to 2x and 3x on the match clock,
  caps at 10 (shows how much leaked), and subtracts the card's cost when a card is played.
- **Hand**: the 4 cards in hand, the next card coming in, and every card seen so far.

It works from the rules of the cycle: a played card goes to the back of a 4-card queue, so
the queue is always the last 4 plays, and the hand is every other known deck card. A hand
slot shows **?** until that card has been seen and has cycled back. After a player has
played all 8 cards once, their whole hand is known.

There are two ways to log plays:

1. **Tap mode (reliable):** tap the card on that player's panel when they play it. The
   first time a card shows up, tap **+** and pick it from the searchable list. After that it
   is one tap.
2. **Screen reading (experimental):** the app watches the screen and recognises the card
   icon the game shows when a card is deployed, using small images you provide (see below).
   You can mix both modes: fix a missed play with a tap, or a wrong one with **Undo**.

> **Use this for spectating only.** Supercell's rules ban elixir and card-cycle trackers in
> your own matches, and accounts can be banned for it.

---

## Build and install

You need Android Studio (free) on a computer.

1. Unzip this folder, then in Android Studio choose **File → Open** and pick the
   `CRTracker` folder. Let it sync; it downloads the Android build tools the first time.
2. On the phone, turn on **Developer options → USB debugging** and plug it in.
3. Press **Run ▶**. The app installs as **CR Spectator Tracker**.

To build from the command line instead: `./gradlew assembleDebug` (needs the Android SDK);
the APK is written to `app/build/outputs/apk/debug/`.

Requires Android 8.0 or newer. The app has no internet permission, so nothing leaves the
phone.

## Using it on stream

1. Open the app: tap **1. Allow drawing over other apps**, then **2. Start overlay**.
2. Switch to Clash Royale and open the match you're spectating.
3. Three floating pieces appear:
   - **Control bar**: clock and elixir speed, ▶/❚❚, −1s/+1s to line the clock up with the
     game's timer, **auto/x1/x2/x3** to force an elixir speed, **Undo**, **Reset** (do this
     between matches), **Blue** / **Red** to hide or show each player's panel, **Rows**
     (hides the tap rows once screen reading is doing the work), ✕ to close, and **«** to
     shrink the bar to just the clock (**»** brings it back).
   - **RED panel** and **BLUE panel**: elixir, hand, next card, and the tap row. **Hide**
     on a panel hides it; bring it back with **Blue** / **Red** on the control bar.
   - **Move** any piece by dragging its title (⠿). **Resize** it by dragging the **⤡**
     corner: right/down makes it bigger, left/up smaller (50%–220%).
   - Positions, sizes and hidden panels are remembered. If a panel gets lost off-screen,
     use **Reset overlay layout** in the app.
4. Press ▶ when the battle starts. Logging the first play also starts the clock.
5. Use **−1 / +1** on a panel for things the tracker can't see: champion abilities,
   Elixir Collector, the elixir from an Elixir Golem dying, or a drifting estimate. The
   elixir count also corrects itself, because it never goes below 0.

If you stream the phone's screen with a screen-recording app, the overlay is part of the
picture, so viewers see it too.

## Setting up screen reading

The detector needs one picture per card: the **icon the game pops up at the spot where a
card is deployed** while you spectate.

1. While spectating, take normal screenshots right when cards are deployed.
2. Crop tightly around just the card icon (no arena around it) in the Gallery editor.
3. Rename each crop after the card: `hog_rider.png`, `the_log.png`, `mini_pekka.png`,
   `x_bow.png`, or the same with spaces and capitals, like `Hog Rider.png`. For more than
   one crop of a card, add `_2`, `_3`. The full list of names is in
   `app/src/main/java/com/crtracker/engine/CardDb.java`.
4. In the app: **3. Import card templates** (you can select many at once), then
   **4. Start screen reading**, and allow screen capture.
5. Under the control bar a line shows each detection, e.g.
   `Auto: RED Hog Rider (0.87, 40ms)`.

Start with the cards you see most and add more over time. Cards without a picture can still
be logged by tapping.

**Tuning** (settings in the app; restart screen reading after saving):

| Problem | Fix |
|---|---|
| Plays missed | Lower **Match threshold** (e.g. 0.75), add a second crop of that card, check **Template scale** is 1.0 for crops from this phone |
| Wrong cards logged | Raise **Match threshold** (e.g. 0.85), crop tighter |
| Wrong player | Change **River position** (where the river is, as a fraction of screen height from the top) |
| Phone gets hot or lags | Lower **Frames per second** or **Capture width** |
| HUD things falsely matched | Narrow **Arena top / bottom** |

The owner of a play is worked out from the blue or red colour around the icon. If the
colour is unclear, the side of the river the card landed on decides.

## Limitations

- **I couldn't test screen reading against the real game.** It is built and unit-tested
  on synthetic images, but not on real footage. The tracking logic, elixir rules, and the
  detector's matching are covered by tests (`app/src/test`); the Android screens and
  services have not been run on a device yet. Expect to tune the settings above.
- **Elixir timing rules** are constants at the top of `engine/Match.java`: double elixir in
  the last minute of regulation, overtime with triple elixir from 4:00 elapsed. If
  Supercell's current overtime rules differ, change `TRIPLE_AT` / `MATCH_END` there, or
  force the speed with the **auto/x1/x2/x3** button.
- **Mirror** is charged at (last card + 1). For tracking, Mirror is the card that cycles.
- **Card costs** come from a built-in list in `engine/CardDb.java`. If a balance change
  made one wrong, or a new card is missing, edit that list.
- Standard 1v1 ladder/tournament rules only. Not for 2v2, draft, or modes with
  different elixir.
- Portrait orientation only.

## Project layout

```
app/src/main/java/com/crtracker/
  engine/CardDb.java          card names + costs
  engine/PlayerTracker.java   hand cycle + elixir for one player
  engine/Match.java           clock, elixir phases, both players, undo
  detect/TemplateDetector.java  screen-reading matcher (plain Java)
  OverlayService.java         floating panels
  CaptureService.java         screen capture -> detector -> match
  MainActivity.java           setup screen
  Prefs.java                  detector settings
app/src/test/...              unit tests (./gradlew test)
```
