# Changelog

## 1.5.1 (2027-01-02)

- 參考前面的文字挑選整句 (sentence choice from the preceding text): a 6 MB model built into every version (Bopogram lite, CC BY-SA 4.0) chooses among the sentences the keyboard already found, together with the keyboard's own scores, and only when clearly better. Words you add or keep choosing still count. Works with missing tones. It runs on the phone, never stores or uploads text, does not read password or no-learning fields, and can be switched off in the settings. An imported 0c model takes its place.
- Clipboard history keeps text copied from pages and chats, not only from text boxes. Such places are no editors, and the keyboard mistook them for private fields. Password and no-learning fields are still left out.
- Smaller downloads: unused library code is removed from the release builds (about 3 MB).

## 1.5.0 (2027-01-02)

- 整句選字 (whole-sentence choice): the first candidate now weighs how common each word is and how well it follows the previous one, instead of dictionary order alone. On 7,213 sentences kept out of the data, fully right first candidates rose from 57% to 81%. Word-pair counts from 靈犀注音's open data (0c-ime-data, CC BY-SA 4.0) are included. Words you add or keep choosing still move ahead. Everything stays on the phone.
- 漏打聲調也能整句選字 (missing tones): a sentence with one tone left out is right at once in 79% of 3,239 test sentences (it used to offer only the first word), and 67% with no tones at all. Before the last tone is typed, ㄒㄧㄠˋㄙ offers 笑死 and ㄧㄠˋㄕ offers 要是, instead of only first-tone words (孝思, 藥師).
- 手指學習 (touch learning): the borders between Zhuyin keys move toward where you usually land, learned from taps you keep and from a key you delete and replace with its neighbor. Drawn keys do not move and the middle of a key always selects it. Only the average offset per key is stored, on the phone; private fields are never learned from. Replaying 3,788 taps recorded on the public typing test, wrong keys fell from 226 to 152. Switch and clear button: 字體大小、鍵盤高度與外觀 → 手指學習.
- Backspace deletes at once while next-word suggestions are showing, like iOS, and suggests again for what is left with the deleted character first. A × at the end of the suggestions brings the toolbar back without deleting.
- A rare dictionary word no longer hides an everyday phrase with the same reading (就變 before 就便), and close alternatives come right after the first choice.
- Half-typed words rank by how common they are (ㄕㄜˊㄇ offers 什麼, not 蛇麻), and the word just entered helps choose the next one (要 then ㄘㄜˋ offers 測).
- Next-word suggestions are counted from real sentences instead of cut-up dictionary phrases (嗎 no longer suggests 啡). On held-out sentences the next word is among the first four suggestions 15% of the time, up from 1%. 嗎 and 呢 offer 「？」 first.
- 噢 can be typed with ㄡ in any tone and 喔 with ㄛ in any tone; 齁、吼、哈、嗯、欸、耶、唷、嘿 also accept the tones people say them with.
- 按鍵震動 (key vibration) has a strength setting: 關閉、輕、標準、強、最強.
- Deleting a punctuation mark offers other common marks. Suggestions, such as 「？」 after 嗎, also appear when the last syllable was chosen without a tone.
- 貼上目前內容 in the clipboard panel also pastes a copied picture, in apps that take pictures. When nothing can be pasted, the panel says so. Pictures are not kept in the clipboard history.
- 嗎 typed with the first tone (ㄇㄚˉ) at the end of a sentence is chosen when it fits.
- ㄅㄨˊ offers 不 first. Other words with the same reading (註明 beside 著名) come before single characters, often-chosen characters no longer split words such as 事件, and crude words are not guessed from a half-typed reading.
- 單手鍵盤 (one-handed keyboard): a quick sideways swipe on the space key moves between left, full width and right, one step at a time; holding space and sliding still moves the caret. The empty strip has buttons to switch sides and to return to full width. The candidate row stays full width. Settings: 字體大小、鍵盤高度與外觀 → 單手鍵盤（關閉／靠左／靠右）.
- 按鍵放大預覽 (key preview): pressing a character key shows an enlarged bubble above it, like iOS; edge keys lean inward. On by default, with a switch beside 按鍵預測.
- Holding Backspace speeds up: after about two and a half seconds it deletes a word at a time (a Latin word, or up to four Chinese characters) instead of one character. Unconverted Zhuyin and selections still delete normally.
- Key haptics use Android's built-in click effect on Android 10 and newer, for a crisper tap.
- Narrow return keys shrink long labels such as 「下一步」 instead of clipping them.

## 1.4.0 (2026-11-19)

Reported by toshine600, thank you:

- 選字換行 (Return confirms the composition): Return no longer breaks the line while Zhuyin is still being composed: after typing a tone, it confirms the selected candidate like 選定, and the key reads 選定 until the reading is committed. A new switch in 字體大小、鍵盤高度與外觀 (換行鍵) restores confirming and breaking the line in one press.
- 口語注音 (Taiwan colloquial readings): Add Taiwan pronunciations that CC-CEDICT notes as "Taiwan pr.", such as 和 under ㄏㄢˋ (551 readings, 99 new keys). They never displace a reading's existing first candidate.
- 符號跳回注音 (punctuation returns to Zhuyin): On the number and symbol pages, 。，、？！ return to Zhuyin, like iOS.

Also in this release:

- Default keyboard font is now 思源黑體 (Noto Sans TC), a dictionary-sized subset bundled with the app; a custom font can still be imported.
- Predictive key targets: when a key cannot continue the current syllable, the outer edge of that key goes to a likely neighbor, and gaps between keys go to the likelier key. Keys that can continue the syllable keep their whole drawn area. A switch 「按鍵預測」 turns it off.
- After picking the first part of a composed sentence, the rest continues word by word, also while the last syllable has no tone yet.
- 嗎, 個, 的, 了, 吧, 呢, 啦 appear for their syllable typed with any tone, and 一 / 不 also for their changed tones (ㄧˊ, ㄧˋ, ㄅㄨˊ).
- A tone typed right after ㄔ inside a reading goes to ㄔ; a fully toned reading no longer matches words with other tones; holding space to move stays inside the reading.
- Optional candidate model (experimental): the complete GitHub APK and the Play build can import the separately downloaded 0c D512 model pack (MIT) to choose the most natural sentence. Nothing is downloaded by the app, which still has no network permission.
- GitHub releases now come in two APKs with the same identity: standard (`githubLite`, no model engine) and complete (`github`, arm64 only).

## 1.3.1 (2026-10-18)

- Holding Backspace plays the key sound for every repeated deletion, not only the first press (when the key sound is on).
- Add an in-app 「開放原始碼授權」 page showing the app license, the Apple non-affiliation notice and every bundled third-party notice, including the Apache 2.0 text and the libraries compiled into the app.
- Bundle libtabe's license and acknowledgements (`libtabe_LICENSE.txt`), keep the CC-CEDICT/CEDICT copyright line in the dictionary notice, and document `next_word.tsv` and the Apple disclaimer in NOTICE.

## 1.3.0 (2026-10-18)

- Register taps more reliably: a short finger roll keeps the pressed key, overlapping fingers are tracked separately, and gaps between keys, staggered-row margins and the strip below the candidate row belong to the nearest key or candidate. Haptics fire when the finger lands.
- Add an optional key sound with its own switch and volume, independent of the system touch-sound setting (off by default; silent and vibrate modes mute it).
- Add an adjustable Zhuyin/tone key label size (16–40) with a live preview; the settings button is now 「字體大小、鍵盤高度與外觀」.
- Unconverted Zhuyin can be edited: tap inside it or hold space and slide to move the caret, then insert, delete or change a tone. Moving the caret no longer selects the first candidate; leaving the reading keeps its literal text.
- Emoji panel has seven categories with ◀/▶ paging; the spacebar shows the current page.
- Warm up the dictionary in the background to reduce first-key latency.
- Debug builds install as `.debug`, labeled 動態注音鍵盤（測試版）, beside the released app.
- Add `github` and `play` distribution flavors. GitHub APKs keep `com.ioszhuyin.keyboard` and update previous GitHub releases in place; the Google Play build uses `dynamic.zhuyin.keyboard`. The two are separate apps that do not share data. Kotlin/resource namespace remains unchanged.

## 1.2.0 (2026-10-04)

- Share one fixed-height header between idle tools, composition candidates and next-word predictions. The first Backspace dismisses predictions without deleting; another press deletes normally.
- Hold the spacebar, then slide horizontally to move the cursor; short taps retain their existing behavior.
- Add Chinese full-width punctuation, 「」『』【】, and a full/half-width toolbar switch.
- Add a common emoji panel, a clipboard history panel, and a shortcut to settings in the IME's profile. Clipboard history is opt-in, local, bounded to 50 recent clips for one hour plus 50 persistent pins, with individual deletion and clear-unpinned controls; sensitive-marked text is excluded.
- Expose keyboard height, spacing, bottom padding, width ratios and candidate sizing in release settings; presets now refresh slider values.
- Suggest next words after selecting a Chinese candidate, using a small offline starter list plus local selection-pair learning. Existing pause, clear and opt-in export controls apply.
- Label debug builds with a `-dev` version suffix.

## 1.1.1 (2026-10-03)

- Restore built-in English QWERTY with one-shot Shift and ABC / 注 round-trip controls.
- Keep password, email and force-ASCII editors in this IME using its English page.
- Use half-width numbers and punctuation from English, with a direct ABC return.
- Preserve pending composition when an editor rejects it and explain why the switch was stopped.

## 1.1.0

- System-aware light/dark colors for the keyboard, dictionary settings and bars.
- English/ASCII input delegates to another enabled system keyboard, trying the
  previous keyboard, then next keyboard, then the picker. Number/symbol pages remain.
- Local TTF/OTF import with preview, private storage, safe glyph fallback and reset.
- Continuous sentence candidates combine known phrases and characters with a
  deterministic beam; leading-character correction preserves the remaining input.
- Binary search discovers dictionary length ranges without a full cold-prefix scan.
- Retained, checksum-pinned dictionary sources and byte-for-byte rebuild checks.
- Literal percent, underscore and backslash search; asynchronous settings counts.
- Build/test/lint CI, permanent application identity and persistent release signing.

The previous Build Week APK was debug-signed. Export your dictionary before
uninstalling it to move to the stable signing identity. Future stable APKs use
the same signing identity and support normal Android updates.

## 0.1.0-buildweek (historical demo)

Debug APK showcasing the initial dynamic Zhuyin keyboard and local learning.
Its embedded Android versionName was 1.0, versionCode 1. Retained for history.
