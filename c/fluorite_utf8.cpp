// M12: 一括 UTF-8 デコード(Ghostty の vt.cpp と同じ方式)。simdutf で検証 + デコードを一括し、
// エラーが出たら有効な接頭辞を再デコードして、不正な部分(maximal subpart)ごとに U+FFFD を 1 個出し、続きを再開する。
// ASCII だけの区間は simdutf の中で widen されるだけ。ESC(0x1b)の手前まで(VT の Ground は ESC でしか状態が変わらない)を対象にし、
// 末尾の「有効だが途中で切れた」シーケンスは消費せずに返す(呼び出し側が 1 バイトずつの状態機械で続ける)。
#include "simdutf/simdutf.h"
#include <cstddef>
#include <cstdint>
#include <cstring>

namespace {
// 先頭 1 単位を読む。戻り値: 1 = 正しいコードポイント(*cp, *len)、0 = 不正(*len 個を U+FFFD 1 個にする)、-1 = 有効だがバッファの終わりで切れた
int decode_one(const unsigned char* s, size_t avail, uint32_t* cp, size_t* len) {
  unsigned char b = s[0];
  if (b < 0x80) { *cp = b; *len = 1; return 1; }
  // 孤立した 0x80-0x9F は C1 の制御機能(vte と同じ)。そのままのコードポイントで返し、呼び出し側が execute に回す
  if (b <= 0x9f) { *cp = b; *len = 1; return 1; }
  size_t need;
  unsigned char lo = 0x80, hi = 0xbf;
  uint32_t v;
  if (b >= 0xc2 && b <= 0xdf) { need = 1; v = b & 0x1f; }
  else if (b >= 0xe0 && b <= 0xef) {
    need = 2; v = b & 0x0f;
    if (b == 0xe0) lo = 0xa0; else if (b == 0xed) hi = 0x9f;
  } else if (b >= 0xf0 && b <= 0xf4) {
    need = 3; v = b & 0x07;
    if (b == 0xf0) lo = 0x90; else if (b == 0xf4) hi = 0x8f;
  } else { *len = 1; return 0; } // 孤立した継続バイト・不正な先頭バイト
  for (size_t k = 1; k <= need; k++) {
    if (k >= avail) return -1;
    unsigned char c = s[k];
    if (c < lo || c > hi) { *len = k; return 0; }
    v = (v << 6) | (c & 0x3f);
    lo = 0x80; hi = 0xbf;
  }
  *cp = v; *len = need + 1;
  return 1;
}
}

extern "C" {
// src[0, len) の ESC より前を dst(容量 >= len)へデコードする。戻り値 = (消費バイト数 << 32) | 書いたコードポイント数。
uint64_t fl_utf8_decode(const unsigned char* src, size_t len, uint32_t* dst) {
  const void* esc = memchr(src, 0x1b, len);
  if (esc != nullptr) len = (size_t)((const unsigned char*)esc - src);
  size_t pos = 0, out = 0;
  while (pos < len) {
    simdutf::result r = simdutf::convert_utf8_to_utf32_with_errors((const char*)src + pos, len - pos, (char32_t*)dst + out);
    if (r.error == simdutf::error_code::SUCCESS) { out += r.count; pos = len; break; }
    // r.count = 最初のエラーの位置(不正な単位の先頭のはず)。念のため、接頭辞 [0, e) が途中で切れたシーケンスで終わっていたら
    // その先頭まで戻す(完全なシーケンスの後ろの孤立した継続バイトなどでは戻さない)。そこから 1 単位ずつ自前で読む
    size_t e = r.count;
    size_t s = e;
    for (size_t k = 1; k <= 3 && k <= e; k++) {
      unsigned char b = src[pos + e - k];
      if (b < 0x80) break;
      if (b >= 0xc0) {
        size_t need = b >= 0xf0 ? 4 : b >= 0xe0 ? 3 : 2;
        if (need > k) s = e - k;
        break;
      }
    }
    if (s > 0) out += simdutf::convert_utf8_to_utf32((const char*)src + pos, s, (char32_t*)dst + out);
    pos += s;
    uint32_t cp; size_t ulen;
    int k = decode_one(src + pos, len - pos, &cp, &ulen);
    if (k < 0) break; // 末尾の途中で切れたシーケンス: 消費せずに返す
    dst[out++] = k == 1 ? cp : 0xfffd;
    pos += ulen;
  }
  return ((uint64_t)pos << 32) | (uint64_t)out;
}
}
