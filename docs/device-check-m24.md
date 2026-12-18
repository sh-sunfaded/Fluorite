# 実機試験手順書 (devhost、M24 後) - 2026-12-18

- 対象機: devhost (HP OmniBook 5 16-ag1xxx / Ryzen AI 7 350 = AVX2+FMA 対応、NixOS、niri/Wayland + fcitx5 + meltypeSKK)
- 目的:
  - (a) AVX2 必須化の正側の実機確認 (未決9の残り)
  - (b) PRIMARY selection の未確認2点 (未決5)
  - (c) M24 の実機効果測定 (--bench と v3 マトリクス再計測)
  - (d) ヒント表示の目視記録 (未決6の記録)
- 成果物: 結果を `report-device-m24-2026-12-18.md` にまとめ、専用ブランチを切って PR (main への直接 push 禁止)

## §1 AVX2 必須化の正側 (未決9)

1. M24 ブランチのリリースバイナリを devhost で起動し、cpuid 検査が通って通常起動することを確認
2. `fluorite --version` の出力に `(requires AVX2+FMA)` が含まれることを確認
3. 負側 (非 AVX2 CPU での exit 2) は非対応機が手元に無いため机上確認のみ。今回は「未実施」と記録する

## §2 回帰確認 (M24 後)

1. niri セッションで通常起動し、描画・スクロール・リサイズを目視
2. fcitx5 + meltypeSKK でローマ字 → preedit → 変換 → 確定 (要件1の回帰)
3. selftest バイナリが実機で動くなら実行する (M1 は nix 外連携のため個別に注意)

## §3 PRIMARY selection の未確認2点 (未決5)

1. GTK アプリ (gtk-enable-primary-paste = TRUE 前提) で、Fluorite の選択テキストを中ボタンクリックで貼り付けできるか
2. Wayland アプリから X11 アプリ (XWayland) への PRIMARY 貼り付けの向き

## §4 実機計測 (M24 の効果)

1. `--bench` を main tip と M24 ブランチで交互に各5回計測し、中央値を比較 (±5% 以内なら回帰なし、改善なら記録)
2. v3 マトリクス (test_research repo hikaku_terminal ブランチの scripts-v3) を devhost で再計測し、kuraokami とのペイロード差 (M23 時点で最大約9ms) が縮んだか確認
3. 起動時間のケースも同じマトリクスで計測 (未決8の参考値)

## §5 ヒント表示の目視 (未決6)

ヒントを開いた画面のスクリーンショットを撮り、alacritty 0.17.0 と並べて記録する (差は v0.1 では記録上の差異として残す方針)

## §6 報告

- 上記 §1〜§5 の結果を `report-device-m24-2026-12-18.md` にまとめる
- 確認できなかった項目は「未確認」と明記する (決め打ちしない)
