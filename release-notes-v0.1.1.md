## Fluorite v0.1.1

v0.1.0 のタグ(`c5ffc07`)の後に入った変更をまとめた版です。**v0.1.0 のタグには、M21 の描画の一致(太字の合成・中空カーソル・下線・検索マッチの色)が入っていません。** 修正を含めた版として、v0.1.1 を使ってください。

### 描画を alacritty 0.17.0 に合わせた(M21 Track B)

- **太字の合成**: 太字の face が無いフォント(やフォールバックのグリフ)では、通常のグリフを右へ 1px 膨張させて太字にする。alacritty は合成しないので、Fluorite 独自の挙動
- **非フォーカス時の中空カーソル**: フォーカスが無い間は、カーソルの形によらず中空の枠(太さはセル幅 × 0.15 を丸めた値、最小 1px)で描く。`[cursor] unfocused_hollow = false` で無効にできる(既定 true)
- **下線の位置**: alacritty(crossfont)の式に合わせた。二重線・波線は最大 1px の差が残る
- **下線・ビームのカーソルの太さ**: セル幅 × `cursor.thickness`。以前は下線だけセル高で計算していて、既定で 3px(alacritty は 2px)だった
- **検索マッチの色**: 通常のマッチは赤(#ac4242)、フォーカス中のマッチは黄(#f4bf75)。以前は逆だった。ヒントの候補の色は変えていない

### 窓のタイトルと識別子

- **OSC 0 / 2 で窓のタイトルが変わる**。制御文字は除く。空のタイトルを受け取ると、`-T` や `[window] title`(既定 `Fluorite`)に戻る(alacritty は空のまま)
- **`[window] dynamic_title = false`** で無効にできる(既定 true)
- **窓の識別子を `Fluorite` に統一**: Wayland の app_id、X11 の WM_CLASS、既定のタイトル。以前は `Alacritty` だった。niri のウィンドウルールなどで `Alacritty` の app_id を指定していた場合は、書き換えが必要

### 修正

- **起動直後に窓の右端が黒く欠ける問題**(Wayland)。サイズが変わった直後の 1 フレームが古い大きさのバッファに描かれ、静止した画面ではそのまま残っていた。サイズが変わったフレームの次にも、全面を描いて転送するようにした。実機(niri)で、起動 10 回中 10 回出ていた帯が 0 回になったことを確認

### 実機での検収

niri + fcitx5 + meltype の環境で、alacritty 0.17.0 と並べて確認した。報告は `report-m21-trackA.md`、`report-m21-trackB-verify.md`、`report-m21-trackB-underline-verify.md`、`report-m21-title-verify.md`、`report-m21-band-verify.md`。

### 既知の制限・未確認

- GTK アプリ(gnome-text-editor)への PRIMARY の中ボタン貼り付けは、動かなかった。GTK の `gtk-enable-primary-paste` による可能性があるが、未確認
- Wayland のアプリから X11 のアプリへの PRIMARY の受け渡しは、未確認
- meltype の変換が、平仮名でなくカタカナで出ることがある。IME 側の挙動と見ているが、未確認
- ヒントの出し方は alacritty と違う(alacritty は 1 文字のラベル、Fluorite は URL 全体の着色と候補バー)
- 窓の外へドラッグしても、自動スクロールしない
- OSC 52 の read 応答は、無効のまま
- IME(preedit)は Wayland のみ対応。X11 では未対応
- v0.1.0 のタグの注釈は、M21 の描画の一致が含まれると書いているが、実際には含まれていない

**Full Changelog**: https://github.com/sh-sunfaded/Fluorite/compare/v0.1.0...v0.1.1
