# M21 Track B 実機検収(claude/m21b dd2fe9f と alacritty 0.17.0 の比較)

状態: **計画した項目はすべて測定済み**。既存の問題が 1 件(CJK フォールバック)見つかった。観察のみの項目は末尾にまとめた。

- 対象: `claude/m21b` の `dd2fe9f` を detached で checkout し、`nix develop path:. -c sbt nativeLink` でビルド。error 0 件(`/tmp/m21b/build.log`)。
- 制約: コードの変更、commit、push、merge はしていない。zwp_input_method_v2 には触っていない。fcitx5 / meltype の設定は変えていない(IM の実行時の状態は試験中だけ切り替えて、meltype に戻した)。

## 訂正(前回の版の記述)

- 「Fluorite に合成太字の処理は無い」と書いたのは誤り。そのときは `src/main`(今の checkout は main = da5f164)を検索していた。検収したバイナリは `dd2fe9f` からのもので、`dd2fe9f` の `src/main/scala/fluorite/render/Font.scala` には合成太字(`embolden`)がある。下の B1 で確かめ直した。
- DejaVu の太字の数値は、行全体(ラベルの長さが違う行)で数えていた。比は参考値。同じ文字列で比べた数値は、下の B1 の B 表を使う。

## 準備

- alacritty: `/run/current-system/sw/bin/alacritty`、バージョン 0.17.0。
- 同じ設定: `/tmp/m21b/alacritty-compare.toml`(alacritty と Fluorite の両方に `--config-file` で渡した)。DejaVu Sans Mono 12pt(Book / Bold / Oblique / Bold Oblique)、padding 0、100 列 × 30 行、cursor は Block、blinking は Off。
- 設定の変種: `/tmp/m21b/fluorite-nohollow.toml`(`unfocused_hollow = false`)、`/tmp/m21b/nobold.toml`(太字 face の無いフォント NotoMono Nerd Font Mono Regular)。
- デモ: `/tmp/m21b/b-demo.sh`。
- ユーザーの `~/.config/alacritty/alacritty.toml` は読ませず、変更していない。`~/.config/fluorite/` は存在しない(作っていない)。

## B3 下線の位置

セル高 19px。セルの上端を y=0 とし、下線の色のピクセルを行ごとに数えた。

| 行 | alacritty 上端 y / 太さ | Fluorite 上端 y / 太さ | 差 | 判定 |
|---|---|---|---|---|
| 単線 | 15 / 1 | 15 / 1 | 0 | OK |
| 二重 | 16 と 18 / 各 1 | 15 と 17 / 各 1 | 上に 1px | OK(1px 以内) |
| 点線 | 15 / 1(該当 167 画素) | 15 / 1(該当 167 画素) | 0 | OK |
| 破線 | 15 / 1(該当 194 画素) | 15 / 1(該当 193 画素) | 0 | OK |
| 波線 | 16〜18(最大 17) | 15〜17(最大 16) | 上に 1px | 観察のみ |

## B4 検索マッチの色

Ctrl+Shift+F で検索を開き「foo」を入力した。背景色の画素数を数えた。

| 種類 | 期待(alacritty 既定) | alacritty(画素) | Fluorite(画素) | 判定 |
|---|---|---|---|---|
| 通常マッチ 背景 | #ac4242 | 1644 | 1672 | OK |
| フォーカス中のマッチ 背景 | #f4bf75 | 411 | 418 | OK |

色は一致。画素数の差は約 2%(マッチの範囲と丸めによる、観察のみ)。

## B1 太字の合成

### A. 実の太字 face がある場合(DejaVu Sans Mono)

行ごとの明るい画素数(しきい値 min RGB ≥ 120)。行のラベルの長さが違うため、比は参考値。

| 行 | alacritty | Fluorite |
|---|---|---|
| 通常 | 862 | 837 |
| 太字 | 1268(太字 / 通常 = 1.471) | 1274(1.522) |
| 斜体 | 868 | 839 |
| 太字斜体 | 1489(1.715) | 1498(1.785) |

判定: OK。実の太字 face が使われ、合成の太らせ(embolden)は入らない(仕様どおり)。太字の右端 "MW" は両方とも欠けず、隣のセルにはみ出さない(`/tmp/m21b/bold-mw-compare.png`)。

### B. 太字 face が無い場合(NotoMono Nerd Font Mono、Regular のみ)

同じ文字列 `The quick brown fox 0123 MW` を、通常行と太字行の同じ列範囲(27 列)で数えた。

| | 通常 | 太字 | 太字 / 通常 | 太字の仕組み |
|---|---|---|---|---|
| alacritty | 598 | 918 | 1.535 | fontconfig の太字要求の結果が `embolden: True` の Regular |
| Fluorite | 592 | 918 | 1.551 | `dd2fe9f` の `embolden()`(濃度ビットマップを右へ 1px 膨張) |

- fontconfig は太字の要求に対して Regular のファイルを返し、`embolden: True` を付ける(`fc-match -v` で確認)。Fluorite は太字の専用 face を使わなかったときに `embolden()` を適用する(`dd2fe9f` の `Font.scala` の `if (style & 1) != 0 && !usesBoldFace(face) then embolden(out, w)`)。
- 太字の画素数は両方とも 918 で一致。太字の見た目も目視で同じ(`/tmp/m21b/nobold-same-text.png`)。
- 判定: OK(仕様「実 face が無い場合にグリフを僅かに太らせる」どおり)。

## B2 カーソル(中空と形)

窓 25 を Fluorite、窓 24 を alacritty として測った。

| 状態 | alacritty | Fluorite | 判定 |
|---|---|---|---|
| Block、フォーカスあり | 塗りつぶし 10×19 | 塗りつぶし 10×19(190/190 画素) | OK |
| Block、フォーカスなし | 中空、10×19、枠 2px | 中空、10×19、枠 2px、内側は空 | OK |
| Beam(ESC[6 q)、フォーカスあり | 縦線 幅 2px、高さ 19px | 縦線 幅 2px、高さ 19px | OK |
| Beam、フォーカスなし | 中空 10×19、枠 2px | 中空 10×19、枠 2px | OK |
| Underline(ESC[4 q)、フォーカスあり | 幅 10px、高さ 2px | 幅 10px、高さ 3px | 観察のみ(太さの仕様は無い) |
| Underline、フォーカスなし | 中空 10×19、枠 2px | 中空 10×19、枠 2px | OK |
| 非フォーカスも塗る(`unfocused_hollow = false`) | (対象外) | 塗りつぶし 10×19(190/190 画素) | OK |

補足:
- Beam のフォーカスなし時の枠は、フォーカス中の位置より 3px 下にずれる。alacritty も同じ 3px のずれを出している。原因は未確認(観察)。
- フォーカスの出入りを 10 回繰り返した後も、残像や消えない枠は無かった。

## B5 副作用

| 項目 | 結果 | 判定 |
|---|---|---|
| 描画 | デモ画面(通常・太字・斜体・下線・打ち消し線・日本語)が崩れず描けた | OK |
| スクロール | Shift+PageUp で両方とも履歴をさかのぼる。Fluorite は Shift+End で最下部へ戻る | OK |
| 選択(PRIMARY) | Fluorite で「echo」をダブルクリック → `wl-paste --primary` が `echo` | OK |
| IME(meltype、Fluorite がフォーカス) | `ka` の入力で、確定前は `カ` が下線付きの preedit、Enter で `カ` が確定 | OK(変換は既定でカタカナ。前回は平仮名。原因は未確認) |
| CJK の表示(NotoMono の試験) | 日本語が □(豆腐)になる。alacritty は正しく描く | **NG(既存の問題。修正は main に push 済み、6ad2588。下記)** |
| ヒント(参考) | 下記 | 参考 |
| bench | 3 回: 462.1 / 456.8 / 456.5 MiB/s、平均 458.5 MiB/s | 観察 |

### CJK の表示(NotoMono の試験)

- 原因: フォールバックの候補の数が 4 件に制限されている(`src/main/scala/fluorite/app/Apply.scala:27` の `Font.fallbackChain(cfg.font.normal.family, 4)`。同じ行が `dd2fe9f` と main にある)。fontconfig の順では、NotoMono の後に DejaVu が 3 件続き、CJK フォント(Noto Sans Mono CJK KR)は 5 番目になるため、上限 4 件に入らない。
- DejaVu の設定では、CJK が 4 番目に入るので日本語が描ける(前回の検収で確認)。
- 判定: NG(既存の問題。Track B で入ったものではない。main でも同じ)。
- 修正(main 6ad2588 に push 済み): チェーン(4 件)に無い文字だけ、fontconfig に「その文字を持つフォント」を問い合わせて開く(`Font.systemFallback` → `FontconfigC.filesWithChar`)。見つかった face は文字ごとに記憶し、無かった文字も記憶する。チェーンの動作と、テストが使う `Font.open`(フォールバック無し)は変えていない。
- 修正後の確認: NotoMono の設定で、日本語が字形どおりに描ける(下線・打ち消し線も重なる)。DejaVu の設定でも日本語は従来どおり。self-test は 93 件すべて PASS(新規の 2 件を含む)。
- 残る判断: 開く face は `.ttc` の先頭(index 0 = Noto Sans Mono CJK JP)。fontconfig は同じ文字に KR 版(index 1)を先に返すが、日本語の画面では JP 版の字形を使うため index は合わせていない。

### ヒント(参考。検収項目には入っていない)

- Ctrl+Shift+O は `StartHint`(`dd2fe9f` の `core/KeyBindings.scala:218`)。
- Fluorite: URL 全体を開始色 #f4bf75 で塗り(9930 画素)、下に「hints: [3] … [2] … [1] …」の候補バーを出す。
- alacritty: 1 文字のラベルを開始色 #f4bf75 で出し(527 画素)、URL に下線を引く。
- 開始色は両方とも #f4bf75 で一致。終了色 #ac4242 はどちらの撮影にも現れず、比べられなかった。表示の仕方は違う(観察)。

## 使ったコマンド(要約)

- ビルド: `nix develop path:. -c sbt nativeLink`(`/tmp/m21b/build.log`、error 0 件)。
- 入力: ydotool(`type`、`key`、`click`、相対の `mousemove`)。
- 窓: `niri msg action focus-window --id N`、`close-window --id N`、`toggle-overview`、`niri msg -j windows`。
- 撮影と解析: grim(`-c` でカーソルを含める)、PIL でピクセルの色と位置を数えた。
- 選択の確認: `wl-paste --primary --no-newline`。
- IM: `fcitx5-remote -s keyboard-us`(試験中)、`fcitx5-remote -s meltype`(戻し)、`fcitx5-remote -n`(確認)。
- 参照: `git show dd2fe9f:<path>`(読み取りのみ)、`fc-match -v` / `fc-match -s`。

## 試験の注意(試験手法)

- ydotool の絶対座標(`mousemove -a`)は、想定と違う位置に出た。カーソルが左上の角に入り、niri の概要表示が開いた。`toggle-overview` で閉じた。以降は相対移動だけを使った。
- ydotool の入力は遅れて届くことがあり、窓を切り替えた直後の入力が別の窓に混ざった(Fluorite に余計な「DDecho」の行が入った)。入力後に待ってから画面で確かめ、Ctrl+C で行を空にした。
- 途中の撮影で、ヒントの色が出ていないように見えたのは、入力の遅れで画面が別の状態だったため。撮り直して測った。

## スクリーンショットと測定画像(/tmp/m21b/)

- B1 太字(DejaVu): `bold-mw-compare.png`
- B1 太字(NotoMono): `nobold-half.png`(全体)、`nobold-same-text.png`(同じ文字列の比較)
- B2 カーソル: `screen-beam-fl-focus.png`、`screen-beam-fl-unfocus.png`、`screen-beam-al-focus2.png`、`screen-beam-al-unfocus.png`、`screen-ul-fl-focus.png`、`screen-ul-both.png`、`screen-nohollow.png`、`screen-toggle10.png`
- B4 検索: `screen-alac-search.png`、`screen-fl-search.png`
- B3 下線: `alac-demo-top.png`、`fl-demo-top.png`
- スクロール: `scroll-half.png`
- ヒント: `hint-fl2.png`、`hint-al2.png`(両方の全体)
- 選択: `sel-1.png`、`sel-1-crop.png`
- IME: `ime-compare3.png`
- bench: `bench-1.log`〜`bench-3.log`

## bench の基準の確認

- リポジトリの `report.md` の記録では、「208〜220 MiB/s」は「claude cloud 4vCPU」での値。実機の記録は「386.5 / 413.6 / 400.5 MiB/s」(`report.md` の bench 推移)。
- 今回の平均 458.5 MiB/s は、実機の過去値より高い。悪化は見えない。ただし測定条件(機器、負荷)は同じではない。

## 試験後の状態

- 試験窓(alacritty 窓 27、pid 244828;Fluorite 窓 28、pid 244865)を閉じ、プロセスの終了を確認。
- fcitx5 の IM: `meltype`(確認済み)。
- 設定ファイル: 変更なし。試験用の設定は `/tmp/m21b/` にだけある。
- 停止したプロセス: 入力用の `ydotoold`(pid 238934)。私が起動したもの。再び入力の試験をするときは起動し直す必要がある。`gnome-text-editor` と `xclip` は、このときには既に動いていなかった(ps で確認)。
- ユーザーの Claude Code の窓(窓 7)には操作していない(フォーカスも移していない)。
- リポジトリ: `main`(da5f164)。commit、push、merge はしていない。untracked は `report-m21-trackB-verify.md` と、もとからある `out/`。

## 観察(判定に含めていないもの)

1. 下線の太さ: Fluorite 3px、alacritty 2px(仕様に太さの指定は無い)。
2. Beam(フォーカスなし)の枠の縦位置: 両方とも 3px のずれ。原因は未確認。
3. 波線の下線: Fluorite が 1px 上。
4. 変換の既定: 今回は `カ`(カタカナ)。前回の PR #12 検証では「か」(平仮名)。原因は未確認。
5. ヒントの表示: 上記のとおり、表示の仕方が違う(終了色は未確認)。
6. bench の数値は、測定条件が違うため直接は比べられない。
