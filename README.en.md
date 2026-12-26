# Fluorite

English | [日本語](README.md)

A terminal emulator for Linux that aims to feel the same as [Alacritty](https://github.com/alacritty/alacritty) 0.17.0 and reads your existing `alacritty.toml`. It is a single binary written in Scala 3 and Scala Native, so no JVM is needed.

The current version is v0.1.2. X11 and Wayland are supported.

## Features

- GPU rendering (OpenGL), transparent background, font fallback
- Wide and combining characters, input methods on Wayland
- Vi mode, search, hints for URLs and more, clipboard
- Alacritty's default key bindings, kitty keyboard protocol

Unsupported features are listed in [differences from Alacritty](docs/differences.md) (Japanese).

## Installation

You need Nix and a graphics setup with OpenGL 3.3.

```bash
git clone https://github.com/sh-sunfaded/Fluorite
cd Fluorite
nix develop path:. -c sbt nativeLink
install -Dm755 target/out/native*/scala-3.9.0/fluorite/fluorite-out ~/.local/bin/fluorite
```

The binary uses libraries in the Nix store. It may stop working after `nix-collect-garbage` or when copied to another machine.

## Configuration

Fluorite uses the first file it finds, in this order. You can also pass `--config-file`.

1. `~/.config/fluorite/fluorite.toml`
2. `~/.config/alacritty/alacritty.toml`
3. `~/.alacritty.toml`
4. `/etc/alacritty/alacritty.toml`

Unsupported settings are ignored with a warning at startup. Restart Fluorite to apply changes.

## FAQ

**Is it faster than Alacritty?**
No. In the project's own comparison, total processing time was 1.0 to 1.2 times Alacritty's.

**Why does text look slightly different?**
Hinting and anti-aliasing do not match Alacritty exactly.

**Are there tabs or splits?**
No. Like Alacritty, Fluorite leaves that to your window manager or a tool such as tmux.

## Documentation (Japanese)

- [Features](docs/features.md)
- [Configuration](docs/configuration.md)
- [Building and development](docs/development.md)

## License

[LGPL-3.0-only](LICENSE)
