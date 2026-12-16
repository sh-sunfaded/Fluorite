# M21 Track A 実機検収(PRIMARY selection 共有)

状態: **ほぼ完了**。未了は、B の Wayland → X11 方向(gnome-text-editor の選択を X11 側で読む)と、A1 の gnome-text-editor の中ボタンの原因確認、C1 の変換モードの原因確認の 3 点です。

- 対象: `main` の `6998739`(M21 Track A: PRIMARY selection 共有)
- 制約: コードの変更・commit・push・merge はしていない。zwp_input_method_v2 には触っていない。fcitx5 / meltype の設定は変えていない。

## 準備

- `main` を `6998739` に更新し、`nix develop path:. -c sbt nativeLink` が成功(error 0 件)。バイナリは `target/out/native0.5/scala-3.9.0/fluorite/fluorite-out`。
- `~/.config/fluorite/fluorite.toml` は、試験の前後とも存在しない。
- 相手アプリは nix store から直接起動(プロファイルには入れていない): foot 1.28.0、wl-clipboard 2.3.0(wl-copy / wl-paste)、xclip 0.13、gnome-text-editor 51.0。
- Wayland 版 Fluorite のログ: `/tmp/m21a-A2-fluorite.log`(WAYLAND_DEBUG=1)。
- 操作: ydotool(仮想ポインタとキーボード)。ポインタの移動は相対座標。`wtype` は使っていない(後述の副作用を参照)。

## A. Wayland ネイティブ

| 項目 | 結果 | 内容 |
|---|---|---|
| A1 Fluorite → 他アプリ(中ボタン) | foot: OK / gnome-text-editor: NG(原因未確認) | Fluorite で範囲選択し、PRIMARY を Fluorite が set(06:45:17)。`wl-paste --primary` で「日本語 abc」を確認。foot で中ボタン → 貼付(send 06:45:44、画面で確認)。gnome-text-editor で中ボタン → send 要求なし、画面も変化なし。gsettings が使えず、`gtk-enable-primary-paste` は未確認 |
| A2 他アプリ → Fluorite(中ボタン / Shift+Insert) | OK | foot の選択(`日本語 abc`)を中ボタンで貼付(receive 06:47:20、画面で確認)。外部 PRIMARY(`wl-copy --primary S-probe-5`)を Shift+Insert で貼付 → receive 1 件、画面で確認。貼った後は Ctrl+C で行を取り消した |
| A3 CLIPBOARD と PRIMARY の分離 | OK | (a) 範囲選択だけでは CLIPBOARD は変わらない(`C-probe-4` のまま)。(b) Ctrl+Shift+C で CLIPBOARD が `日本語 abc` に変わり、PRIMARY は変わらない。(c) CLIPBOARD を `C-probe-3` にしてから中ボタンで貼ると、貼られたのは Fluorite 内部の PRIMARY(`日本語 abc`)で、CLIPBOARD は貼られない |
| A4 所有権の移動 | OK | foot が PRIMARY を取ると、Fluorite の PRIMARY の source が `cancelled` を受けた(06:48:56)。その後 Fluorite の中ボタンで foot の選択(`foot: ready`)が貼られた(receive あり、画面で確認) |
| A5 大きいテキスト(30000 行) | OK(範囲は限定) | `seq 1 30000` の後、プロンプト行を選択開始にして Shift+Home(履歴の先頭へ)を押しながらドラッグし、窓の上端で離した。PRIMARY は 19944〜29944 の 10001 行で、番号は途切れなし、60006 バイト。全 30000 行は履歴に残らず、この範囲が選べる上限だった(履歴は約 10000 行と推定、観察)。窓の外へドラッグしても自動スクロールせず、2 行しか選べなかった |
| A6 持ち主が消えた場合 | OK | foot(持ち主)を閉じた後、PRIMARY は `Nothing is copied`。Fluorite の中ボタンで固まらず、ログは進み続けた(receive 0 件、Fluorite は生存)。貼られたのは内部の選択 |
| A7 連打(中ボタン 5 回) | OK | 200ms 間隔で 5 回。Fluorite は生存、ログは進行、固まりなし。画面では折り返しで貼付の回数を数えきれず、回数は未確認 |
| A8 serial 拒否の確認 | 該当なし | serial の拒否は発生しなかった |

ログ集計(Wayland 版、06:22〜06:54 UTC 付近): protocol error 0 件。`cancelled` 1 件(A4 の 1 件)。

観察: 行末より右の空白を 1 行だけ選ぶと、選択は空になり PRIMARY は変わらなかった。文字を含む範囲では正常に set された。

## 前回の副作用(wtype)

- `wtype` は Insert などを別のキーコードとして送った。さらに、compositor から Fluorite へ送る keymap が一時的に変わった(35909 → 2178 → 1435 → 1433 バイト)。06:29:31 に 35909 バイトへ戻った。
- そのため Esc や誤った文字が、Fluorite の入力行に入った可能性がある。
- `wtype` はその後使っていない。

## B. XWayland(X11 版)

- 起動: `env -u WAYLAND_DISPLAY GLFW_PLATFORM=x11 DISPLAY=:0`。窓 ID は 23。X11 の class は `Alacritty`(X11 の WM_CLASS)。ログは出ない(WAYLAND_DEBUG は Wayland 専用のため)。
- X11 の PRIMARY を Fluorite が set: 単語 `xprobe-abc` をダブルクリックし、`xclip -selection primary -o` で `xprobe-abc` を読めた → OK。
- 外部 X11 → Fluorite の中ボタン: `xclip -selection primary` で `X-probe-7` を入れ、Fluorite の中ボタンでプロンプトに貼れた(画面で確認) → OK。
- X11 → Wayland: `wl-paste --primary` で `X-probe-7` を読めた(XWayland の橋渡し) → OK。
- Wayland → X11(gnome-text-editor の選択を X11 側で読む): **未確認**。ダブルクリックが選択にならず、PRIMARY は変わらなかった。
- 注意: 前回の試験で X11 の PRIMARY に残っていた `X-probe-1` は、試験用に起動した `xclip` のプロセスが保持していたもの。今回は、ドラッグの位置ずれで空行を選んだため、単語のダブルクリックに変えた。

## C. 副作用・通常機能

- **C1 IME(normal)**: OK。preedit `k` → `カ`、commit_string `カ`(Enter で確定。Enter は IME の確定に使われ、コマンドは実行されなかった)。注意: PR #12 の検証では `か`(平仮名)だった。今回カタカナになった理由は未確認。meltype の設定には触っていない。
- **C2 Ctrl+Shift+V**: OK。CLIPBOARD の `P-probe-6` を貼付(画面で確認)。
- **C2 OSC 52 書き込み**: OK。`python3` で ESC `]52;c;aGVsbG8=` BEL を出力し、CLIPBOARD が `hello` になった。Fluorite は clipboard の set_selection を 1 回出した。PRIMARY は変わらなかった。
- **C2 OSC 52 読み取り**(`ESC ]52;c;? BEL`): OK。応答はプロンプトに現れず、CLIPBOARD は `hello` のまま。
- **C3 描画・スクロール**: OK(観察)。Shift+Home での履歴の先頭への移動、日本語の表示幅、選択の反転表示に乱れはなかった。

注意(入力の問題): `printf '\033...'` のように `\` を含むコマンドは、ydotool の入力でバックスラッシュが落ちた。このため OSC 52 は python から送る形に変えた。Fluorite の不具合ではない。

## 観察

- Fluorite の既定の窓タイトルは `Alacritty`(`src/main/scala/fluorite/core/Config.scala:45`)。
- 選択は窓の内側でのみ更新される。窓の外へのドラッグは、自動スクロールしない。
- 履歴の上限は約 10000 行と推定(A5 で確認)。

## 試験中・試験後の状態

- fcitx5 の IM: テスト中に `keyboard-us` へ切り替えたが、最後に `meltype` へ戻し、`fcitx5-remote -n` が `meltype` であることを確認した。
- `~/.config/fluorite/fluorite.toml`: 作成も変更もしていない。
- 今回の作業で、設定ファイルは一切編集していない。
- 最後に、Fluorite の 2 つ(Wayland 版 PID 238096、X11 版 PID 240778)を窓の close で終了した。どちらも終了を確認済み。
- 起動したまま(自分で起動したもの): ydotoold(PID 238934)、gnome-text-editor(PID 238541)、`xclip`(X PRIMARY に `X-probe-7` を保持中)。
- foot は閉じた(A6)。

## 使った操作(要約)

- ポインタ: `ydotool mousemove`(相対座標。加速があるため、大きく動かすと位置がずれた)、`ydotool click`(0x40 押下、0x80 離す、0xC0 左クリック、0xC2 中クリック、`-r 2` でダブルクリック)。
- キー: `ydotool key`(Ctrl 29、Shift 42、Insert 110、Home 102、Enter 28、Ctrl+C の 46)。
- 読み取り: `wl-paste`(CLIPBOARD と PRIMARY)、`xclip -selection primary -o`(DISPLAY :0)。
- 窓: `niri msg action focus-window --id N`。概要表示を開いたときは `niri msg action toggle-overview` で閉じた。

## 未了

1. A1 gnome-text-editor の中ボタン: GTK 側が PRIMARY を要求しない原因の確認(`gtk-enable-primary-paste` の確認が必要)。
2. B の Wayland → X11 方向: gnome-text-editor で選択した文字列を、X11 側から読めるか。
3. C1 の変換モード: 今回カタカナ、PR #12 では平仮名だった理由の確認。
