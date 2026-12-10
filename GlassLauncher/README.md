# Glass Launcher

Lightweight launcher (no dependencies, no AndroidX) with a frosted-glass look.

- Glass dock + search pill (translucent gradient and bright rim)
- Swipe up (or tap the search pill) for the app drawer. On Android 12+ the drawer
  uses real background blur; older phones or battery saver get a darker tint instead.
- Long-press an app: add/remove from dock, app info, uninstall
- Long-press empty home screen: wallpaper picker

## Build the APK with GitHub
1. Create a new GitHub repo and upload everything in this folder (keep `.github`).
2. Open the **Actions** tab, then **Build APK**, then **Run workflow**. It also runs on every push.
3. When it finishes, open the run and download **GlassLauncher-apk** under Artifacts.
4. Unzip it and install `app-release.apk`, then press Home and choose Glass Launcher.

## Tweaks (MainActivity.kt / res)
- Blur strength: `dp(36)` in `setProgress`
- Drawer darkness: `110` (blur) / `215` (no blur) in `setProgress`
- Glass look: `res/drawable/glass_panel.xml`, `glass_pill.xml`
