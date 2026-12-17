# alacritty との違い・未対応

[README](../README.md) へ戻る。v0.1.2 時点。

- **IME 入力(Wayland のみ対応)**: M20 で `zwp_text_input_v3` に対応した。fcitx5 などの preedit をカーソル位置に仮描画(下線、変換中の範囲は反転)し、確定文字列をシェルに送る。検索・ヒント・vi の入力行でも使える。X11 では未対応(確定済みの文字は従来どおり入る)。実機(niri + fcitx5 + meltype)で変換・確定を確認済み(`report-pr12-verification.md`)。`zwp_input_method_v2`(IME 側のプロトコル)は束ねない
- **PRIMARY 選択(対応、M21)**: マウスで選択を確定するとシステムの PRIMARY へ出し、中ボタン / Shift+Insert は他アプリの PRIMARY を貼る(取れない時は内部の primary、それも無ければ CLIPBOARD)。Wayland は `zwp_primary_selection_v1`、X11 は X の PRIMARY(UTF8_STRING / STRING、INCR は未対応)。vi の yank とヒントの Copy は CLIPBOARD のみ。選択だけで CLIPBOARD は書き換えない。OSC 52 の read 応答は無効のまま。実機(niri、foot、XWayland)で確認済み(`report-m21-trackA.md`)。未確認: GTK アプリ(gnome-text-editor)への中ボタン貼り付け(GTK の `gtk-enable-primary-paste` の可能性)、Wayland から X11 アプリへの方向
- **太字の合成(する、M21)**: 太字の face が無いフォント(やフォールバックのグリフ)では、通常の face のグリフを右へ 1px 膨張させて太字にする。alacritty は合成しない(Fluorite 独自)。太字で色だけ明るくする設定は別。実機で alacritty と同じ画素数になることを確認済み(`report-m21-trackB-verify.md`)
- **窓のタイトルと識別子(M21)**: OSC 0 / 2 のタイトルを窓に反映する(制御文字は除く。空のときは `-T` / `[window] title`、既定 `Fluorite` に戻る。alacritty は空をそのままタイトルにする)。`[window] dynamic_title = false` で無効にできる(既定 true)。Wayland の app_id と X11 の WM_CLASS は `Fluorite` に固定で、タイトルを変えても変わらない。alacritty の `Alacritty` を前提にしたウィンドウルールは書き換えが要る
- **背景の透過(`[window] opacity`、M22)**: 0.0〜1.0(既定 1.0。範囲外は警告して丸める)。透けるのは既定背景だけで、SGR で変えた色付き背景・選択範囲・カーソル・文字は不透明のまま(alacritty と同じ)。`colors.transparent_background_colors` は未実装で、読み飛ばす(alacritty との差)。1.0 未満のときだけ透過のフレームバッファを要求する。1.0 では描画結果は従来と同じ。実機の検収は `report-m22-verify.md`
- **ドラッグ中の自動スクロール(v0.1.2)**: 選択のドラッグ中にポインタが窓の外へ出ると、表示を自動でスクロールして選択を伸ばす。alacritty の SELECTION_SCROLLING と同じ式(端 5px 以内か外、距離 ÷ 20px、15ms ごと。DPI スケール込み)。距離が 20px の倍数のときだけ 1 行/tick 遅い(alacritty は常に +1 行)。実機の検収は `report-m22-verify.md`
- **OSC 8 のクリック**: 修飾キーなしの左クリックで開く(alacritty は hints の設定に従う)。アプリがマウス報告を要求している時は、アプリに渡す
- **フォントサイズ変更**: ウィンドウの大きさは変えず、桁数と行数を求め直して折り返し再配置する
- **処理量**: M12 までの最適化で、`tools/parity.mjs --perf` の e2e は alacritty の 1.0〜1.2 倍まで詰めた(`node tools/parity.mjs --perf` で測れる)。パーサ + グリッド単体(`--bench`)は alacritty より遅い
- **描画の差**: グリフのラスタライズ(ヒンティング/アンチエイリアス)が alacritty と完全には一致しない。比較結果は `tools/parity-report.md`。非フォーカス時の中空カーソル(`cursor.unfocused_hollow`)、下線の位置、下線・ビームのカーソルの太さ(セル幅 × `cursor.thickness`)、検索マッチの色は M21 で alacritty 0.17.0 の式・既定に合わせた(`report-m21-trackB.md`、実機の検収は `report-m21-trackB-verify.md` と `report-m21-trackB-underline-verify.md`)。ヒントの出し方(alacritty は 1 文字のラベル、Fluorite は URL 全体の着色と候補バー)など、合わせていない差もある
- 画像系(sixel / kitty graphics / OSC 1337)は alacritty 0.17.0 が未対応のため実装しない(DCS は記録して無視)。kitty keyboard の修飾キー単独イベントは未対応
- macOS / Windows / BSD は v0.2 以降
