# DS Den

A cozy, ad-free Nintendo DS emulator for Android, built on the open-source
[melonDS](https://github.com/melonDS-emu/melonDS) core.

- Game library with each game's own icon and title, play time, tabs, search and sorting
- Game folders: pick a folder once and new games show up automatically; games are played in place
- ROM hacks: apply .xdelta, .bps, .ups or .ips patches; each hack becomes its own game with its own saves
- Import and export saves (.sav, DeSmuME .dsv)
- Stacked, side-by-side, big-and-small and one-screen layouts, with one-tap screen swap
- Stylus on the bottom screen, multitouch buttons, themes, and a drag-and-resize button editor
- Bluetooth/USB controllers and keyboards
- Rewind (tap to jump back, hold to rewind), fast-forward and slow motion, 20 save-state slots with screenshots,
  undo last load, and resume where you left off
- Record video, or save an instant replay of the last 10-60 seconds; recordings library with playback and sharing
- Action Replay DS cheats

DS Den does **not** include any games or BIOS files. Play only games you legally own.

## Building

1. Open this folder in Android Studio and let Gradle sync.
2. The melonDS source must be in `third_party/melonDS` (so `third_party/melonDS/src/NDS.cpp` exists).
3. Run the `app` configuration.

## License

DS Den is free software, licensed under the **GNU General Public License v3.0**.
See [LICENSE](LICENSE). melonDS is © the melonDS team, also GPLv3.

## Name and logo

The GPL covers the code, not the DS Den name or logo. If you publish a fork,
please use a different name and icon so users don't confuse it with the original.

DS Den is not affiliated with or endorsed by Nintendo. "Nintendo DS" is a trademark of Nintendo.
