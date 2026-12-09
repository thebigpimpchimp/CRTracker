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
   - **Control bar**: clock and elixir speed, ▶/❚❚, **Snap** (teach screen reading), −1s/+1s to line the clock up with the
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

## Automatic tracking (screen reading)

When you spectate, the game shows a **Cards Played** row for each player: red at the top,
blue at the bottom. Each card appears there the first time it's played, and a card pops
up in its slot every time it's played again, while the counter goes up. Screen reading
watches those rows (about 6 times a second) and:

- logs every card each player plays, the moment they play it,
- reads each card's **elixir cost from the badge on the card** and takes it off straight
  away,
- shows each card's picture in the overlay's hand boxes,
- starts a fresh tracker for **each new match** on its own.

**Nothing to teach.** It was built and tested on a real 24-minute spectating video (8
matches). It caught about 99% of plays, matching the game's own counters, and read every
legible cost correctly.

To use it: in the app tap **3. Start screen reading**, allow screen capture, and spectate.
The line under the control bar says *Reading the Cards Played rows ✓* once it has found them.

Things to know:
- **Keep the overlay panels off the two Cards Played rows.** The default positions are
  clear of them; use **Reset overlay layout** if you moved things there.
- **Joining a match already in progress:** cards are tracked from then on, but elixir is
  a guess until the next match starts.
- **Costs 8 and 9** (Golem, Three Musketeers) weren't in the footage it learned from, so
  their badge may not be read. Those plays are logged without an elixir cost.
- **Champion abilities** aren't shown in the Cards Played rows, so they aren't seen
  automatically. Use the ⚡ buttons, or teach them with Snap (below).
- If your phone draws the game's buttons at a different size, the app tries other sizes
  for a few seconds until it finds the rows.

### Optional: teach extra pictures with Snap

Not needed for cards. Snap teaches the app to recognise other things on screen, e.g.
champion ability icons, or the 2x / overtime / 3x banners to keep the elixir clock in
sync:

1. Tap **Snap** on the control bar right after it happens. The last ~2.5 seconds open.
2. Find the clearest frame, tap the thing to box it, fit the box, **Save as…**, pick
   what it is.

**Elixir costs** for named cards and abilities can be changed in the app (**Elixir
costs**), e.g. `ability_hero_valkyrie=2`.

## Limitations

- The spectator reading was tuned on one phone's footage. If it can't find the rows on
  yours, send a screen recording and it can be re-tuned. The tracking logic, elixir rules, and the
  detector's matching are covered by tests (`app/src/test`); the Android screens and
  services have not been run on a device yet. Expect to tune the settings above.
- **Elixir timing rules** are constants at the top of `engine/Match.java`: double elixir in
  the last minute of regulation, overtime with triple elixir from 4:00 elapsed. If
  Supercell's current overtime rules differ, change `TRIPLE_AT` / `MATCH_END` there, or
  force the speed with the **auto/x1/x2/x3** button.
- **Mirror** is charged at (last card + 1). For tracking, Mirror is the card that cycles.
- Elixir refunded when a Hero dies mid-ability, Elixir Collector, and Elixir Golem's
  elixir aren't seen. Use the panel's −1 / +1.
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
  detect/SpectateReader.java  reads the Cards Played rows (plays, costs, new matches)
  detect/TemplateDetector.java  matcher for pictures taught with Snap
app/src/main/assets/          Cards Played landmark + cost-badge digits learned from footage
  OverlayService.java         floating panels
  CaptureService.java         screen capture -> detector -> match
  SnapActivity.java           teaching screen (Snap)
  MainActivity.java           setup screen
  Prefs.java                  detector settings
app/src/test/...              unit tests (./gradlew test)
```
