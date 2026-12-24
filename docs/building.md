# Building

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](building.zh-TW.md)

## Before you start

- Install Git and JDK 21 or later. The JDK 25 used for compiling is downloaded automatically.
- The build applies patches with Git, so set a name and an email in Git first (`git config --global user.name` and `git config --global user.email`).
- On Windows, run `git config --global core.longpaths true` first.

## Compiling

```sh
./gradlew applyAllPatches
./gradlew createPaperclipJar
```

The server jar ends up in `lightcone-server/build/libs/`.

`Bukkit.getBukkitVersion()` returns the Paper version whose API LightCone provides, currently `26.3.build.276-stable`. It does not mean that LightCone itself is a stable release. The version of LightCone is shown at startup, by `/version` and in crash reports. Set its build number with the `BUILD_NUMBER` environment variable. It is `DEV` when not set.

Before you start the server for the first time, you need to read and accept the [Minecraft EULA](https://aka.ms/MinecraftEULA) yourself.

## Folders

| Path | Contents |
| --- | --- |
| `lightcone-server/` | Server code and patches |
| `lightcone-api/` | API and patches |
| `benchmark/` | Measuring tools and scenarios |
| `compat/` | Tests that compare the behaviour with Paper |
| `tools/` | Development tools |
| `docs/` | All documentation |
