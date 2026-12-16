# Fluorite main(ea9836c)の実機検収: 下線カーソル・window identity・回帰

状態: 検収は完了。OK でない項目は 1 件(OSC 0 で窓のタイトルが変わらない。今回の変更より前からの仕様と見られる)。検索の通常マッチの画素数は前回と絶対値が違い、要確認。

- 対象: `main` の先頭 `ea9836c`(PR #15 のマージ)。detached で checkout し、`nix develop path:. -c sbt nativeLink` でビルド。error 0 件、warning 0 件(ログ: `/tmp/claude-1000/s/591573494897/scratchpad/build-ea9836c.log`)。
- 制約: コードの変更、commit、push、merge はしていない。zwp_input_method_v2 と fcitx5 / meltype の設定には触れていない。ユーザーの `~/.config` は読ませていない。
- 試験バイナリ: ビルドした `target/out/native0.5/scala-3.9.0/fluorite/fluorite-out` のコピー(`/tmp/m21b/fluorite-ea9836c`)。
- 環境: niri、出力 1920×1200(scale 1.0)。試験窓は空いていたワークスペース 2 に置き、試験後に 1 へ戻した。ユーザーの窓(niri の id 2、3、7)には操作していない。
- 設定: alacritty と Fluorite の両方に `--config-file` で同じ設定 `/tmp/m21b/alacritty-compare.toml`(DejaVu Sans Mono 12pt、padding 0、100×30、cursor Block・blinking Off)。太さの試験は `/tmp/m21b/th05.toml`(`[cursor] thickness = 0.5` を追加)。タイトルの試験は `/tmp/m21b/title.toml`(`[window] title = "Title Check"`)。
- 測定: grim で全画面を 1:1 で撮影し、PIL でカーソル色の連結成分を数えた。空の画面でカーソルをグリッドの原点(左上)に置いて測った。塗りは「画素数 = 幅 × 高さ」。中空の枠(幅 2px)は 10×19 のセルで 100 画素。

## 結果の要約

| 区分 | 結果 |
|---|---|
| 1. 下線カーソル | OK。下線は両方とも 10×2。前回の Fluorite の 10×3 は解消 |
| 2. window identity | OK(app_id、既定タイトル、X11 の WM_CLASS、タイトル上書き)。OSC 0 は NG |
| 3. 回帰 | 描画 OK、選択 OK、検索の色 OK。通常マッチの画素数は要確認 |

## 1. 下線カーソル (d1083c1)

| 状態(設定) | alacritty | Fluorite | 判定 |
|---|---|---|---|
| 下線 ESC[4 q、フォーカスあり | 10×2(20 px) | 10×2(20 px) | OK |
| 下線、フォーカスなし | 中空 10×19、枠 2px(100 px) | 中空 10×19、枠 2px(100 px) | OK |
| Beam ESC[6 q、フォーカスあり | 2×19(38 px) | 2×19(38 px) | OK(幅 2px のまま) |
| Beam、フォーカスなし | 中空 10×19、枠 2px(100 px) | 中空 10×19、枠 2px(100 px) | OK |
| Block(既定)、フォーカスあり | 10×19(190 px) | 10×19(190 px) | OK |
| Block、フォーカスなし | 中空 10×19、枠 2px(100 px) | 中空 10×19、枠 2px(100 px) | OK |
| thickness = 0.5、下線、フォーカスあり | 10×5(50 px) | 10×5(50 px) | OK |
| thickness = 0.5、Beam、フォーカスあり | 5×19(95 px) | 5×19(95 px) | OK |
| thickness = 0.5、フォーカスなし | 10×19 の塗り(190 px) | 10×19 の塗り(190 px) | 両方同じ(観察) |

補足:
- thickness = 0.5 では、中空枠の太さも 5px(セル幅 10 の半分)になる。枠が内側を埋めるので、フォーカスのない窓も塗りに見える。alacritty も同じ挙動。
- 前回の検収(dd2fe9f)で記録した Beam のフォーカスなし枠の 3px のずれは、今回の測定では出なかった(両方とも上端は同じ位置)。前回の観察の再現は確認していない。

## 2. window identity (ea9836c)

| 項目 | 結果 | 判定 |
|---|---|---|
| Wayland の app_id(`niri msg -j windows`) | `Fluorite` | OK |
| 既定の窓タイトル | `Fluorite` | OK |
| X11 の WM_CLASS | 下記 | OK(xdotool で確認。xprop は未導入のため、文字列そのものは未取得) |
| `[window] title = "Title Check"` のとき(Wayland) | title は `Title Check`、app_id は `Fluorite` のまま | OK |
| 同上(X11) | name は `Title Check`、class は `Fluorite` | OK |
| OSC 0 で窓のタイトルを変える | alacritty は変わる(`osc-marker-check`)。Fluorite は変わらず `Fluorite` のまま | NG |

X11 の確認:
- 起動: `env -u WAYLAND_DISPLAY DISPLAY=:0` で Fluorite を起動(Wayland が使えないので GLFW が X11 を選ぶ)。
- `xdotool search --class '^Fluorite$'` と `xdotool search --classname '^Fluorite$'` が、同じ窓(id 12582923)を返した。`'^Alacritty$'` は 0 件。

OSC 0 の詳細:
- 送った列: `ESC ] 0 ; osc-marker-check BEL`。同じ列を alacritty(上書きなし)に送るとタイトルが変わった。Fluorite(上書きなし、上書きあり)では変わらなかった。
- コードでの位置: `src/main/scala/fluorite/core/Grid.scala:1115` で OSC 0 / 2 の文字列を `Grid.title` に保存する。`Grid.title` を読むのは `src/main/scala/fluorite/core/Dump.scala:38`(ダンプ出力)だけ。GLFW の窓タイトルを変える呼び出し(`glfwSetWindowTitle`)は、コードにも git 履歴にも無い。
- 判定: 今回の変更(ea9836c)より前からの仕様(未実装)。今回は修正していない(検収のみの指示のため)。

## 3. 回帰

| 項目 | 結果 | 判定 |
|---|---|---|
| 描画(通常、太字、斜体、太字斜体、下線 5 種、取り消し線、日本語) | 両方とも崩れず描けた(目視。`/tmp/m21b/u-demo-both.png`) | OK |
| 検索: 通常マッチ背景 #ac4242 | 色は両方に出ている。画素数は alacritty 2466、Fluorite 2508(比 1.017) | 要確認(下記) |
| 検索: フォーカス中のマッチ #f4bf75 | alacritty 411、Fluorite 418 | OK(前回と同じ値) |
| 選択: Fluorite で「bar」をダブルクリック → `wl-paste --primary` | `bar` | OK |

検索の補足:
- フォーカス中のマッチの画素数(411 / 418)は、前回の検収と同じ。
- 通常マッチの画素数は、前回の検収(alacritty 1644、Fluorite 1672)と絶対値が違う。両方の比(1.017)は前回と同じ。
- alacritty の検索カウンタは `[0/54]` と出た。画面に見える 'foo' は 7 個だけ。履歴に他の 'foo' が残っている可能性があるが、履歴を消せなかったので原因は未確認。

選択の補足:
- ポインタは相対移動だけで動かした(画面の角は使っていない)。最初は別の 'foo' が選ばれたので、位置を合わせ直した。

## 観察(判定には入れていないもの)

1. Fluorite の窓の右端に、黒い帯が出る(画面の x = 1845〜1903、約 59 px、色は (0,0,0))。alacritty には出ない。前回ビルドとの比較はしていないため、既存かどうかは未確認。
2. thickness = 0.5 のときの見え方(上記の補足)。両方とも同じ。

## 試験後の状態

- 試験窓(alacritty、Fluorite、X11 の Fluorite)はすべて閉じた。試験用に起動したプロセス(ドライバのシェル、ydotoold)は停止した。
- ワークスペースは 1 に戻した。ユーザーの窓(id 2、3、7)は残っている。
- リポジトリ: `main`(`ea9836c`)。作業ツリーに変更なし。commit、push、merge はしていない。
- 設定ファイル: 変更なし。試験用の設定は `/tmp/m21b/` にだけある。

## 使った手段(要約)

- 撮影と解析: grim(全画面、1:1)、PIL(連結成分)。ポインタの位置は、カーソルを含む撮影と含まない撮影の差分で求めた。カーソル色は (216,216,216)、Fluorite の中空枠は 208〜213。
- 窓: niri(`focus-window`、`close-window`、`move-window-to-workspace --window-id`。試験窓だけを対象にした)。
- 入力: ydotool(キーとクリック、相対移動)。ソケットは `/run/user/1000/.ydotool_socket`。
- X11: xdotool(xprop と xwininfo は未導入)。
