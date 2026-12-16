# Fluorite main(84a53af)の実機検収: OSC 0/2 によるタイトル変更(dynamic_title)

状態: 検収は完了。OSC 0/2 のタイトル変更は、alacritty と同じ結果になった。違いは「空の OSC」の扱いの 1 点。黒い帯は、今回の条件で再現した(起動直後の描画の残りと見られる。原因は未確認)。

- 対象: `main` の先頭 `84a53af`(`feat(window): OSC 0 / 2 で窓のタイトルを変える(dynamic_title)`)。detached で checkout し、`nix develop path:. -c sbt "nativeLink; selftest/nativeLink"` でビルド。error 0 件、warning 0 件(ログ: `/tmp/claude-1000/s/591573494897/scratchpad/build-84a53af.log`)。
- self-test(84a53af でビルドしたバイナリ): PASS 12 行、FAIL 0 行。
- 制約: コードの変更、commit、push、merge はしていない。zwp_input_method_v2 と fcitx5 / meltype の設定には触れていない。ユーザーの `~/.config` は読ませていない。
- 試験バイナリ: `/tmp/m21b/fluorite-84a53af`(ビルドしたもののコピー)。
- 設定: alacritty と Fluorite に、同じ `/tmp/m21b/alacritty-compare.toml`(DejaVu Sans Mono 12pt、padding 0、100×30、cursor Block・blinking Off)を `--config-file` で渡した。タイトルの試験は `/tmp/m21b/t-mine.toml`(`[window] title = "Mine"`)、`/tmp/m21b/t-nodyn.toml`(`[window] dynamic_title = false`)。
- 場所: 空いていたワークスペース(idx 2)に試験窓を置き、試験後に idx 1 へ戻した。ユーザーの窓(niri の id 2、3、7)には操作していない。
- タイトルの読み取り: `niri msg -j windows` の `title` と `app_id`。

## 1. 基本(OSC 0 / 2)

| 項目 | 送った列 | alacritty | Fluorite | 判定 |
|---|---|---|---|---|
| 起動直後 | (なし) | `Alacritty` | `Fluorite` | OK(既定の値) |
| OSC 0(BEL 終端) | `ESC ] 0 ; t-osc0 BEL` | `t-osc0` | `t-osc0` | OK |
| OSC 2(ST 終端) | `ESC ] 2 ; t-osc2 ESC \` | `t-osc2` | `t-osc2` | OK |
| 日本語(BEL 終端) | `ESC ] 0 ; 日本語タイトル ✓ BEL` | `日本語タイトル ✓` | `日本語タイトル ✓` | OK |

- 補足: 試験の送信は `printf` の書式を通すため、ST の終端は `\033\134`(`\134` は `\`)で送った。バイト列は `ESC \` と同じ。
- 補足: 日本語タイトルは、両方の窓のタイトルバーに文字化けなく表示された(画面の切り抜きで確認)。

## 2. 既定への復帰

| 項目 | alacritty | Fluorite | 判定 |
|---|---|---|---|
| 空の OSC 0(`ESC ] 0 ; BEL`) | `''`(空) | `Fluorite`(既定に戻る) | Fluorite OK。違いを記録(NG にはしない) |
| 同上、`title = "Mine"` の窓 | `''`(空) | `Mine`(既定に戻る) | 同上 |
| シェルの `cd /`(ベース名が空)で空のタイトル | `''`(空) | `Fluorite`(既定に戻る) | 同上 |

- 違いの内容: alacritty は空文字をそのまま窓のタイトルにする。Fluorite は空(制御文字だけを含む値を含む)のとき、既定のタイトル(設定の `title`、既定は `Fluorite`)に戻す。コードでは `Apply.windowTitle` の `filter(_.nonEmpty).getOrElse(base)`。

## 3. 制御文字

| 項目 | 送った列 | alacritty | Fluorite | 判定 |
|---|---|---|---|---|
| OSC の途中に ESC と SGR | `ESC ] 0 ; a ESC [ 3 1 m b BEL` | title `a`、画面の `b` は赤 | title `a`、画面の `b` は赤 | OK |

- 画面: 続けて出した ` c`(白)も崩れなかった。切り抜きで確認。
- 補足: ESC で OSC が終わり、`[31m` は CSI として扱われ、`b` は通常の文字になる。そのため title は `a` だけになる。制御文字(C0、DEL、C1)を除く処理は、self-test の「title: OSC 0/2 title decides…」(PASS)でも確かめられている。

## 4. push / pop(CSI 22 t / CSI 23 t)

| 手順 | alacritty | Fluorite | 判定 |
|---|---|---|---|
| `OSC 0 one` | `one` | `one` | OK |
| `CSI 22 t`(push)→ `OSC 0 two` | `two` | `two` | OK |
| `CSI 23 t`(pop) | `one` | `one` | OK |

## 5. 設定

| 項目 | 手順 | 結果 | 判定 |
|---|---|---|---|
| `[window] title = "Mine"`(Fluorite) | 起動直後 | `Mine` | OK |
| 同上 | OSC 0 `osc-m` | `osc-m` | OK |
| 同上 | 空の OSC 0 | `Mine` に戻る | OK |
| 同上 | app_id | `Fluorite` のまま | OK |
| `[window] dynamic_title = false`(Fluorite) | 起動直後 | `Fluorite` | OK |
| 同上 | OSC 0 `osc-n` | `Fluorite` のまま(変わらない) | OK |
| 同上 | OSC 2 `osc-n2`(ST) | `Fluorite` のまま | OK |
| 同上 | app_id | `Fluorite` | OK |
| 参考: alacritty の `title = "Mine"` | 起動 → OSC 0 → 空の OSC | `Mine` → `osc-m` → `''` | 参考(空の扱いは上記 2 の違い) |
| 参考: alacritty の `dynamic_title = false` | 起動 → OSC 0 | `Alacritty` のまま | 参考(Fluorite と同じ) |

## 6. 回帰(ざっと)

| 項目 | 結果 | 判定 |
|---|---|---|
| 描画(通常、太字、斜体、太字斜体、下線 5 種、取り消し線、日本語) | 両方とも崩れず描けた。切り抜きで目視比較(`/tmp/m21b/t-demo-A.png`、`t-demo-F.png`) | OK |
| 下線カーソル(ESC[4 q)、フォーカスあり | alacritty 10×2(20 px)、Fluorite 10×2(20 px) | OK |
| 下線カーソル、フォーカスなし | 両方とも中空 10×19、枠 2px(100 px) | OK |
| 選択: Fluorite で `bar` をダブルクリック → `wl-paste --primary` | `bar`(事前に PRIMARY を別の文字列にしておき、変わったことを確認) | OK |
| シェルのプロンプトが OSC 0 でタイトルを設定(bash の `PROMPT_COMMAND` に `printf "\033]0;%s\007" "${PWD##*/}"`) | 起動直後 `m21b`(両方)。`cd /usr` → `usr`(両方)。`cd /tmp` → `tmp`(両方)。`cd /` → alacritty `''`、Fluorite `Fluorite`(上記 2 の違い) | OK(追従する) |

- 補足(選択): ポインタは相対移動で動かした。位置は、カーソルを含む撮影と含まない撮影の差分で求めた。

## 7. 余力: 窓の右端の黒い帯(前回の観察)

| 項目 | 結果 | 判定 |
|---|---|---|
| 今回も出るか | 出た(起動直後の一部の試行)。x = 1845〜1903、約 59 px、色 (0,0,0)。84a53af と ea9836c の両方で出た | NG(既存の表示の問題。84a53af で新しく入ったものではない) |
| 出る条件(観察) | 起動直後に画面の更新(出力、フォーカス変更、リサイズ)がないと出た。デモの出力を起動時に出した場合、フォーカスを変えた場合は出なかった | 観察 |
| 窓幅を変えると変わるか | 幅 1000 px、1200 px にすると消えた。936 px に戻しても戻らなかった。帯の無い窓では 50%、75%、100% でも帯は出なかった | 観察 |

- 推定(未確認): 窓は要求の幅(100 列 = 約 1000 px)で作られ、niri が 936 px に決めた。その後、最初の描画が更新されない領域が黒のまま残る、という推定。原因は未確認。
- 起動の条件ごとの結果(測定した分だけ):
  - 84a53af、出力なしで起動してそのまま撮影(2 回): 2 回とも出た。
  - 84a53af、出力なしで起動し、直後に別の窓へフォーカスを移してから撮影(1 回): 出なかった。
  - 84a53af、デモを起動時に出力して撮影(2 回): 2 回とも出なかった。
  - ea9836c、出力なしで起動してそのまま撮影(3 回): 3 回とも出た。
- 幅を変えた試験(84a53af。出ていた窓で開始し、幅を変えた):開始 59 px → `set-column-width 1000`(1000 px)で 0 px → `set-column-width 936`(開始と同じ幅)で 0 px → `set-column-width 1200` で 0 px。同じ幅に戻しても帯は戻らなかった。
- 別の窓(帯の無い状態で開始)で幅を 50%、75%、100% に変えた段階でも、帯は出なかった。

## 観察(判定には入れていないもの)

1. `src/main/scala/fluorite/app/Apply.scala` の doc コメント: `pixelSize` の説明(`/** 設定の size(pt)をピクセルにする… */`)が、`windowTitle` の上に残り、`pixelSize` の説明が無くなっている。動作には影響しない。
2. 画面右上に、ユーザー側の別アプリの通知が出ることがあった。試験には関係しないが、その範囲は測っていない。
3. 手元の `main` は `36052c7`。`origin/main` は `84a53af`(手元より 1 コミット先)。pull はしていない。検収後は `main`(36052c7)に戻した。

## 試験後の状態

- 試験窓(alacritty、Fluorite の各種設定、bash の窓)はすべて閉じた。試験用に起動したプロセス(ドライバのシェル、ydotoold)は停止した。
- ワークスペースは idx 1 に戻した。ユーザーの窓(id 2、3、7)は残っている。
- リポジトリ: `main`(`36052c7`)。作業ツリーに変更なし。commit、push、merge はしていない。
- 設定ファイル: 変更なし。試験用の設定は `/tmp/m21b/` にだけある。

## 使った手段(要約)

- 撮影と解析: grim(全画面 1:1)、PIL(カーソルの連結成分、黒い帯の位置)。
- タイトル: `niri msg -j windows` の `title` / `app_id`。
- 窓: `niri msg action focus-workspace / focus-window / close-window / set-column-width`(試験窓だけを対象にした)。
- 入力: 試験窓の FIFO ドライバ(`eval` で 1 行ずつ実行)。キーとクリックは ydotool。
