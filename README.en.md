# Fluorite

English | [日本語](README.md)

GPU-accelerated terminal emulator written in Scala 3.9 LTS + Scala Native.

Fluorite is a terminal emulator for Linux (X11 and Wayland), built with the
goal of feature parity with
[alacritty](https://github.com/alacritty/alacritty) 0.17.0. It reads existing
`alacritty.toml` files as-is.

> Note: the detailed documentation under `docs/` is currently written in
> Japanese. This file is the English counterpart of [README.md](README.md).

## About

- **Implementation**: Scala 3.9 LTS + Scala Native 0.5.13. Ships as a single
  native binary; no JVM is required at run time
- **Platforms (v0.1)**: Linux (X11 + Wayland). macOS / Windows / BSD are
  planned for v0.2 or later
- **Status**: v0.1.2. Verified against alacritty 0.17.0, down to pixel
  comparisons on real hardware
- **License**: LGPL-3.0-only (see [LICENSE](LICENSE))

## Features

See [docs/features.md](docs/features.md) for the details (Japanese), and
[docs/differences.md](docs/differences.md) for the differences from alacritty
and the list of unsupported features.

- **Terminal**: vte-compatible VT parser, scrollback, alternate screen, wide
  and combining characters, OSC, mouse reporting, kitty keyboard protocol
- **Rendering**: GLFW + EGL/OpenGL 3.3, font fallback chains, transparent
  background (`[window] opacity`)
- **Configuration**: `alacritty.toml` compatible (also `--config-file`)
- **Input**: alacritty's default keybindings, vi mode, search, hints,
  selection, clipboard, Wayland IME

## Installation

Fluorite is a single native binary. Build it and put it wherever you like.
GLFW is vendored and linked statically. At run time it links against libc,
libGL/EGL, libfreetype, libfontconfig and libgc (Boehm), and loads the
Wayland / X11 libraries at startup.

A binary built with Nix refers to libraries in the Nix store. It may fail to
start after `nix-collect-garbage` or when copied to another machine.

```bash
nix develop path:. -c sbt nativeLink
install -m755 target/out/native*/scala-3.9.0/flu
orite/fluorite-out ~/.local/bin/fluorite
```

### Requirements

- An EGL implementation with OpenGL 3.3
- Linux (X11 or Wayland)

Build details (NixOS specifics, PGO, alternative procedures) are in
[docs/development.md](docs/development.md) (Japanese).

## Configuration

Fluorite reads alacritty.toml-compatible configuration files (its own TOML
parser) and looks for them in the following order:

1. `~/.config/fluorite/fluorite.toml` (`$XDG_CONFIG_HOME`)
2. `~/.config/alacritty/alacritty.toml`
3. `~/.alacritty.toml`
4. `/etc/alacritty/alacritty.toml`

An existing `alacritty.toml` works as-is, and `--config-file` can point to a
specific file. Unsupported sections and keys are skipped, with a
`fluorite: warning:` message on stderr. Live config reload is not supported;
restart Fluorite to apply changes.

See [docs/configuration.md](docs/configuration.md) (Japanese) for the
details, including the `[ime]` section.

## Documentation

- [docs/features.md](docs/features.md) - feature details (Japanese)
- [docs/configuration.md](docs/configuration.md) - configuration (Japanese)
- [docs/differences.md](docs/differences.md) - differences from alacritty (Japanese)
- [docs/development.md](docs/development.md) - build, testing, internals (Japanese)

## FAQ

**_Why does it look slightly different from alacritty?_**

Glyph rasterization (hinting / anti-aliasing) does not match alacritty
exactly. The comparison can be found in `tools/parity-report.md`. Everything
else about rendering (underline position and thickness, cursors, search
match colors) follows alacritty 0.17.0's formulas and defaults.

**_Are there tabs or splits?_**

No. As with alacritty, that is the job of a window manager or a terminal
multiplexer.

**_How fast is it?_**

Terminal benchmarks depend on your workload. In the end-to-end measurement
of `tools/parity.mjs --perf`, Fluorite lands within 1.0-1.2x of alacritty's
time, while the parser + grid microbenchmark (`--bench`) is slower than
alacritty. Testing with you
r own use cases is the only reliable answer.

## License

Fluorite is released under LGPL-3.0-only. See [LICENSE](LICENSE) for the
full text.
