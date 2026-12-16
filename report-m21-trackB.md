# M21 Track B(要件3: embolden と視覚一致)実装報告

対象: `claude/m21b`(Phase B1〜B4 + 検収の文書)。基準は alacritty v0.17.0(`alacritty/src/display/cursor.rs`、`renderer/rects.rs`、`config/color.rs`、`config/cursor.rs`、`display/content.rs`)と crossfont v0.8.1(`src/ft/mod.rs`)のソース。devhost での実測(スクリーンショット)は未実施で、下の「実機検収で見てほしい点」に残してある。

## B0: alacritty 0.17.0 の基準(ソースから確定した値)

| 項目 | alacritty 0.17.0 | Fluorite の変更前 | M21 |
|---|---|---|---|
| 非フォーカスの中空カーソル | `unfocused_hollow` 既定 `true`。非フォーカスなら形に関わらず HollowBlock。4 つの矩形(上・下・左・右)。太さ = `round(thickness * cell_width)` を 1 以上(`cursor.thickness` 既定 0.15)。色 = カーソル色(既定は文字色)。幅は全角なら 2 セル | 無し | B2 で同じ形・太さ。設定 `cursor.unfocused_hollow` を読む |
| 下線の位置 | crossfont の `underline_position` / `underline_thickness` を小数のまま持ち、`y = round(baseline - 位置 - 太さ/2)`、太さは 1 以上、`y <= セル下端 - 太さ`(この上限は丸めない)。矩形は小数のまま GL で描く。フォントに情報が無い(位置 0)なら太さ = `round(|descent|/5)`、位置 = `descent/2` | 位置と太さを先に整数へ丸め、`ascent - 位置 - 太さ/2`(整数除算) | B3 で式を合わせた。矩形は GL の中心判定(行の中心 k+0.5 が [y, y+太さ) に入る行)で行数に換算 |
| 検索マッチ | `colors.search.matches`: fg #181818 / bg #ac4242。`focused_match`: fg #181818 / bg #f4bf75。枠は無い | 通常マッチが fg #181818 / bg #f4bf75、フォーカス中が fg #ffffff / bg #ac4242(**通常とフォーカスが逆**で、フォーカス中の fg も違う) | B4 で alacritty の既定へ。設定 `colors.search` は読まない(従来どおり無視、ご指定どおり既定値だけ) |
| 太字 | 実 face が無い時の合成はしない | 通常 face のまま | B1 で Fluorite 独自に合成(右へ 1px 膨張) |

alacritty は検索中(正規表現が有効な間)と preedit 表示中にカーソルを隠す。Fluorite は検索中も隠さない(今回は対象外。観察のみ)。

## 実装(commit は Phase ごと)

- **B1 embolden**: `Font.rasterize` で、スタイルに太字ビット(1 / 3)があり、専用の太字 face(`variants` の太字・太字斜体)を使わなかった場合、`out[x] = max(in[x], in[x-1])` で右へ 1px 膨張させる。決定的で、セルの右端を越える分は捨てる。豆腐(枠線)は膨張させない。`GlyphAtlas` のキー (cp, span, style) に乗るので、キャッシュは従来どおり。
- **B2 中空カーソル**: `Renderer.focused`(Gui が毎フレーム `session.input.focused` を渡す)。非フォーカス・`unfocusedHollow` ならカーソルの形に関わらず 4 辺の枠。文字はそのまま。フォーカスが変わった時はカーソル行だけを描き直す(`Damage.markRow`)。`cursor.unfocused_hollow`(既定 true)を Config で読む。
- **B3 下線**: `Font.underlineTop` / 新設の `underlineRows`(上の式)。下線系(単線・二重・点線・破線・波線)がこの二つを使う。打ち消し線は従来のまま(`lineThickness` / `strikeTop`。alacritty は OS/2 の値を使うが、今回は対象外)。
- **B4 検索マッチ**: 上の表のとおり。ヒントの候補は検索マッチと同じ経路(`matchKind` = 1)を使っていたので、`Overlay.HintMatch`(= 3)に分けて、従来の色(fg #181818 / bg #f4bf75)のまま残した。

## 検証(各 Phase の後と最終)

- selftest: 全 PASS(12 グループ。M4 render 97 件、M5 config 116 件、M7 search 148 件、M9 parity 68 件)。
- check.mjs: ALL OK / parity: 16 行すべて PASS / `-Werror` 警告 0(release・selftest の両ビルド。B1〜B3 の各 commit も単体でビルドと selftest を確認)。
- dumps: 8 件とも `/tmp/m19-base` と byte-identical。ただし dumps は画面の**テキスト**のダンプで、色・太さ・下線の位置などの描画の変更は映らない。そのため「描画の差が意図した箇所だけか」は、下の readPixels のテストと実機のスクリーンショットで見る。
- bench: 平均 212.9〜218.8 MiB/s(従来の測定帯。描画側だけの変更で、パーサ・グリッドの経路は触っていない)。
- 追加・更新したテスト(RenderSelfTest / ParitySelfTest / SearchSelfTest / ConfigSelfTest):
  - 中空カーソル: 4 辺の太さと色、内側が背景のまま、文字が反転しない、フォーカスの変化で 1 行だけ描き直し、`unfocused_hollow = false` で塗りつぶしのまま、ビーム形でも中空。
  - 下線: 式を独立に計算し直した値と `underlineTop` / `underlineRows` の一致。
  - embolden: 太字 face が無い時の太字が通常グリフの右膨張と一致、斜体は通常のまま、太字斜体も膨張、描画結果(readPixels)がその濃度と一致。
  - 検索マッチの色(通常・フォーカス中)と、ヒント候補が従来色のまま。

## 変えた振る舞い(要注意)

1. **検索マッチの色が入れ替わる**: 通常マッチが赤系(#ac4242)、フォーカス中が黄系(#f4bf75)になる。従来は逆だった。alacritty 0.17.0 のソースの既定に合わせたもので、alacritty と並べて確かめてほしい。
2. **太字が太くなる**: 太字の face が無い環境(または太字の face にグリフが無い文字)で、太字属性の文字が右へ 1px 太くなる。alacritty は合成しない(Fluorite 独自の仕様)。
3. 下線系が 1px 動く場合がある(丸めの差)。

## 実機検収で見てほしい点

- alacritty と並べたスクリーンショットで、下線つきの文字の下線の y 位置が 1px 以内か、非フォーカス時の中空カーソルの枠の太さ・形、検索マッチ(通常・フォーカス中)の色、太字(face が無い場合と有る場合)。
- フォーカスの出入りでカーソルが塗りつぶし ↔ 中空に切り替わること。
