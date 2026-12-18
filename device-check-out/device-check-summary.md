# device-check-m24 実機試験サマリ (自動記入分)

- 実施日: 2026-12-18T15:15:22+09:00
- ホスト: Linux 7.3.4 x86_64
- WAYLAND_DISPLAY=wayland-1 DISPLAY=:0
- git HEAD: ee0056bd01600ec3ecea3998bb52fd969895c1c3df60b257e24ccd34b2c33d92
- BIN: target/out/native0.5/scala-3.9.0/fluorite/fluorite-out (sha256 c1df8a19f25a7704c7d2c91fb0d21048a9db5dce9255778548bb2843acff1512, 7273928 B)

## §0 環境
-備考: 実機の定量比較は local-check.sh も併用可
## §1 AVX2 必須化の正側 (未決9)
- cpuinfo flags: avx2=あり fma=あり
- --version: OK (fluorite 0.1.2 (requires AVX2+FMA))
- 起動スモーク: OK (3秒生存、cpuid検査通過)
- 負側 (非AVX2 CPU): 未実施 (非対応機なし、机上確認のみ)

## §2 回帰確認
- selftest: 未実施 (--selftest 未指定)
- [手動・未確認] 描画/スクロール/リサイズの目視
- [手動・未確認] IME preedit→変換→確定 (fcitx5+meltypeSKK)

## §3 PRIMARY selection (未決5)
- X11 側自動テスト: 未実施 (Xvfb またはテストスクリプトなし)
- [手動・未確認] GTK アプリ (gtk-enable-primary-paste=TRUE 前提) へ中ボタンクリックで貼り付け
- [手動・未確認] Wayland アプリから X11 アプリ (XWayland) への PRIMARY の向き

## §4 実機計測
- --bench main 中央値: 444.0 MiB/s
- --bench base: 未実施 (--base-bin 未指定。M24 済み main の記録値 232.4 MiB/s と比較)
- v3 マトリクス: 資材なし (/home/user/hikaku_terminal/terminal-compare)
- grim: なし (スクリーンショットは別手段)
- [手動・未確認] ヒントのスクリーンショットを alacritty 0.17.0 と並べて記録

## §5 ヒント表示 (未決6)
- [手動・未確認] ヒント表示のスクリーンショットを alacritty 0.17.0 と並べて記録 (差は v0.1 では記録上の差異として残す方針)

## §6 報告
- このファイルが自動記入分。手動項目は「未確認」のまま残した
- まとめ先: report-device-m24-2026-12-18.md (専用ブランチ+PR、main 直 push 禁止)
