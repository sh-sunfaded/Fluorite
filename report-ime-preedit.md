# Wayland IME(preedit)が実機で変換できない原因の調査

調査のみ。コードは変更していない。push していない。ログは下の一覧のファイルに残してある。

## 時刻について

- fcitx5 の通常ログ(`I2026-...`)と `ps` の起動時刻は **JST**。
- `WAYLAND_DEBUG=1` の行(`[hh:mm:ss]`)は **UTC**(JST の 9 時間前)。
- この報告の時刻は JST で書く。Fluorite のログの時刻は UTC なので、JST にするには +9 時間する。

## 症状

fcitx5 + meltype を入れた niri 上で、Fluorite だけでなく Alacritty でも meltype が変換しない(ユーザーの報告による)。Fluorite では、打ったキーがそのまま入力される(素通し)。

## 結論(現時点)

| 段階 | 判定 | 根拠 |
|---|---|---|
| (a) コンポジタが text_input を Fluorite に繋いでいない | **除外** | `enter` が届いている |
| (b) fcitx5 が input_method_v2 の席を取れていない | **除外** | `get_input_method`、`activate`、`grab_keyboard` を確認(13:35 のインスタンス) |
| (c) enter と enable は出ているのに preedit が来ない | **有力** | 入力中、Fluorite に `preedit_string` が 0 件、`commit_string` が 0 件 |
| (d) preedit は届くのに画面に出ない | **今回の試験では該当しない** | preedit が届いていないため |

判定の要点:

- Fluorite から見た Wayland の要求(enter 後の enable、set_\*、commit)と、コンポジタからの done は正常に往復している。
- キー入力は Fluorite に届いているが、IME の変換結果(preedit / commit)は届いていない。
- fcitx5 側で入力時にどう処理したかのログは取れていない。最後のデバッグ版 fcitx5 は、再起動のたびに途中で止められた(下の「再起動の経過」)。
- Alacritty でも変換できないため、Fluorite 固有の問題ではなさそうだ。
- 現在の fcitx5 プロセスには mozc_server が動いていない。meltype の変換エンジンは Mozc 関連の設定を持つので、変換が mozc_server に依存している可能性がある。ただし確認はしていない。

## 環境

| 項目 | 値 |
|---|---|
| niri | 26.04 (Nixpkgs) |
| fcitx5 | 5.1.23 |
| OS | NixOS 26.11 (Zokor) |
| XDG_SESSION_TYPE / WAYLAND_DISPLAY | wayland / wayland-1 |
| XMODIFIERS / GTK_IM_MODULE / QT_IM_MODULE | @im=fcitx / fcitx5 / fcitx5 |
| 既定の IM(プロファイル) | `DefaultIM=meltype`(group の先頭は keyboard-us) |
| Fluorite | `target/out/native0.5/scala-3.9.0/fluorite/fluorite-out`(11:08 ビルド。M20 のソース 11:08:07 より後) |

`fcitx5-diagnose` は GTK/Qt の変数が `fcitx5` になっていると警告している。ただし GTK/Qt アプリ向けの話で、GLFW の Fluorite は読まないので、今回の原因とは考えていない。

## 手順と結果

### 1. fcitx5 の Wayland IM(`/tmp/fcitx5-wl.log`、13:35 のデバッグ版)

- `zwp_input_method_manager_v2` を bind し、`get_input_method(seat)` を呼んでいる。
- Fluorite のフォーカス時に `activate`、`content_type(0,13)` を受け、`grab_keyboard` と virtual keyboard を作っている。
- `zwp_text_input_manager_v3` は global として出ているが、fcitx5 は bind していない(正常)。

### 2. Fluorite の入力試験(`/tmp/fl-wl.log`)

Fluorite の PID は 195845。13:35 から記録している。

| 段階 | 結果 |
|---|---|
| `zwp_text_input_manager_v3` の bind と `get_text_input` | あり |
| コンポジタ → Fluorite の `enter` | あり(13:35:53) |
| Fluorite → コンポジタ の `enable` / `set_content_type(0,13)` / `set_surrounding_text` / `set_cursor_rectangle` / `commit` | あり |
| コンポジタ → Fluorite の `done` | あり(`done(1)`、`done(2)` … と届く) |
| 入力試験(13:42 JST 頃)の `preedit_string` | **0 件** |
| 入力試験の `commit_string` | **0 件** |
| 入力試験の `done` | 17 件 |
| 入力試験の `wl_keyboard.key` | 30 件(キーは素通し) |

入力試験では、`q`(SKK の kana 切り替え)も変換されず、そのまま入力された。シェルの行は `…$ kana` になった。

### 3. IM 状態の観測

- 再起動直後のフォーカス中コンテキストは `keyboard-us`(英字)だった。
- `fcitx5-remote -s meltype` を 3 回実行した。いずれもその時フォーカス中のコンテキストに効いている。1 回目は Fluorite、2 回目と 3 回目は Alacritty。
- 13:41 に Fluorite のフォーカスが戻ったとき、IM は既に meltype だった(切り替えは不要だった)。
- Alacritty で `ka` を打った 1 回目は、IM が `keyboard-us` のままだったため、meltype の試験にはなっていない。2 回目は meltype に切り替えてから打った(結果は「できない」)。

### 4. 再起動の経過

fcitx5 の再起動は 2 回試みた。どちらも、デバッグ版が途中で SIGTERM(シグナル 15)で停止した。

| 時刻(JST) | 出来事 |
|---|---|
| 13:35:20 | `WAYLAND_DEBUG=1 fcitx5 -r`(PID 195779)を起動(ログ `/tmp/fcitx5-wl.log`) |
| 13:38:00 | PID 195779 が SIGTERM で終了。直後に systemd --user の下で `fcitx5 -d`(PID 196129)が起動 |
| 13:43:48 | `WAYLAND_DEBUG=1 fcitx5 -r`(PID 207107)を起動(ログ `/tmp/fcitx5-wl2.log`) |
| 13:44:15 | 新しい Alacritty(PID 207165)が起動 |
| 13:44:17 | PID 207107 が SIGTERM で終了 |
| 13:44:17〜18 | 同じ Alacritty のスコープ内から `fcitx5 -d`(PID 207215)が起動。その子として `mozc_server`(PID 207236)が 13:44:19 に起動 |

- SIGTERM の送信元は特定できていない。
- 1 回目の `fcitx5 -d` は systemd user manager の子として起動した。2 回目は、Alacritty のスコープ(`app-niri-alacritty-207165.scope`)の中から起動された。
- 自動起動ユニット `app-org.fcitx.Fcitx5@autostart.service` は inactive で、今回の起動元ではない。
- niri の設定には `spawn-at-startup "fcitx5"` と `Ctrl+Shift+Space { spawn "fcitx5-remote" "-t" }` がある。13:44 の再起動との関係は確認していない。
- シェルの設定ファイル(存在するもの)に fcitx5 の記述は見つからなかった。

### 5. MeltypeSKK のリポジトリと、インストール先の確認

対象: `sh-sunfaded/MeltypeSKK`(`linux/fcitx5/meltype.cpp` ほか)と、インストール先 `~/.local/share/meltype`(`/opt/meltype` から参照)。

- fcitx5 を起動・再起動・停止するコードは見つからなかった。確認したのは、fcitx5 アドオンの C++ ソース、`linux/` の README、IBus エンジン、インストール先のテキストファイル。バイナリ(`meltype.so`、`libMeltypeNative.so`、`meltype-settings`)の中身は見ていない。
- 読み込み: 現在の fcitx5 プロセス(PID 207215)には、`meltype.so` と `libMeltypeNative.so` がマップされている。つまり読み込みは成功している。初期化の成否は、ログが取れないため未確認。
- キーの経路: アドオンは各キーを `send(ic, "KeyPressed", …)` でエンジンに渡し、エンジンが `consumed` を返したときだけキーを受け取る。`send` は、エンジンが無い(`host_` が null)、応答が空、JSON が壊れている、`state` / `result` が無い、のいずれかで `false` を返す。その場合キーは素通しになる。
- preedit の経路: 入力コンテキストが `Preedit` 機能を持つときは `setClientPreedit`、無いときは `setPreedit` を使う。
- 機能ビットの decode(`fcitx-utils/capabilityflags.h`): `cap:100000072` は Terminal(bit 32)、Preedit(bit 1)、FormattedPreedit(bit 4)、ClientUnfocusCommit(bit 5)、SurroundingText(bit 6) を含む。Fluorite も同じ text_input の要求を送っているので、同じ機能になるはず。実際の値は未確認。
- エンジンの文字列には `MozcServer`、`MozcConverter`、`SkkMozcFallback`、`MozcOnly` などがある。変換が mozc_server に依存する可能性がある。

## 未確定・未確認

1. fcitx5 側のプロトコルログ(入力時に `set_preedit_string` が出るか、`zwp_virtual_keyboard` で素通ししているか)。
2. SIGTERM の送信元と、`fcitx5 -d` を起動したプロセス。
3. 13:44:15 に開いた Alacritty の起動元(ユーザーに確認中)。
4. 今日の最初の再起動(13:35)より前に、Alacritty で meltype が変換できていたか(ユーザーに確認中)。
5. `mozc_server` の起動の仕組み、停止の理由、停止したときのエンジンの挙動。
6. エンジンの初期化が成功しているか(FCITX_ERROR は stderr に出るが、今のインスタンスは stderr を取れていない)。
7. Fluorite の入力コンテキストの実際の機能ビット。

## 修正案(方針のみ。コードは変更しない)

1. **原因の切り分け(最優先)**: 4 の答えで方針が分かれる。
   - 13:35 より前に Alacritty で変換できていた → 今日の再起動(fcitx5 の置き換え、`-d` の起動経路、mozc_server)を疑う。
   - できていなかった → meltype の既存の不具合(エンジン初期化、mozc)を疑う。
2. **fcitx5 のログを確実に取る**: stderr をファイルに保存して fcitx5 を起動する。FCITX_ERROR(エンジンの初期化エラー)を確認する。SIGTERM の送信元は、systemd の unit として起動すれば追えるかもしれない。
3. **mozc_server の確認**: 起動と停止の処理を MeltypeSKK 側で読む。必要なら上流に報告する。
4. **Fluorite 側**: 現時点で変更は不要と判断する。Wayland の text_input の経路は正常。preedit が届くようになった時点で、描画の経路を再確認する。

## 再現手順(次回)

1. 再起動の前に、Alacritty で meltype が変換できるかを確認する(基準)。
2. fcitx5 を、stderr を保存する形で起動する。
3. Fluorite を前面にし、IM を meltype にして `q` `k` `a` `n` `a` を打つ。
4. `/tmp/fl-wl.log` で `preedit_string` / `commit_string` の件数を数える。
5. fcitx5 のログで `set_preedit_string` / `zwp_virtual_keyboard_v1.key` を見る。

## 成果物(ファイル)

- `/tmp/fcitx5-wl.log`(13:35〜13:38 JST、デバッグ版 fcitx5)
- `/tmp/fcitx5-wl2.log`(13:43〜13:44 JST、デバッグ版 fcitx5)
- `/tmp/fl-wl.log`(Fluorite、13:35〜、UTC の時刻)
- `/tmp/claude-1000/fcitx5-diag.txt`(`fcitx5-diagnose` の全出力)
- `/tmp/claude-1000/meltype-fcitx5.cpp`(MeltypeSKK の fcitx5 アドオンのソース、参照用)
- `<repo>/report-ime-preedit.md`(この報告)。既存の `report.md`(M17〜M19)は変更していない。
