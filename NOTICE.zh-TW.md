# 聲明與第三方參考資料

本檔案記錄本專案開發過程中使用的外部資料來源與參考資料。

[English version](NOTICE.md)

## 實際打包的第三方資料

### CC-CEDICT

`app/src/main/assets/zhuyin_cedict.tsv` 是由 CC-CEDICT 轉換產生。

- 來源專案：CC-CEDICT
- 下載頁面：https://www.mdbg.net/chinese/dictionary?page=cc-cedict
- 專案／編輯頁面：https://cc-cedict.org/
- 授權：Creative Commons Attribution-ShareAlike 4.0 International
  (CC BY-SA 4.0)
- 授權網址：https://creativecommons.org/licenses/by-sa/4.0/
- 保留來源檔頭的著作權聲明：
  Referenced works: CEDICT - Copyright (C) 1997, 1998 Paul Andrew Denisowski
- 本地轉換腳本：`tools/build_zhuyin_dictionary.py`
- 打包資產 SHA-256：`94beda235364bac654694ae61cef34e0e79a76a855ce18d3aaa45ca374d93f86`

執行的轉換內容：

- 從 `cedict.txt.gz` 讀取繁體中文詞條與拼音讀音。
- 將拼音音節轉換為注音符號與聲調標記。
- 釋義中以「Taiwan pr. [...]」註明的台灣讀音（例如「和 ㄏㄢˋ」）另外加為讀音；只靠這類註記才查得到的字詞，不會排在該讀音的第一位。
- 產生 `key<TAB>candidate1 candidate2 ...` 格式的候選字資料列。
- 同時包含有聲調與無聲調的查詢鍵，以供輸入法候選字查詢使用。
- 合併下方另行標示來源的 McBopomofo 片語與注音讀音。
- 使用 McBopomofo 彙總詞頻資料排列合併後的候選字順序。

產生出的檔案屬於衍生資料資產；重新散布時應持續保留 CC-CEDICT 的標示，並採用相容的授權處理方式。

目前基準為 2026-09-23 從 MDBG 取得的 CC-CEDICT，精確 archive 保留於
`tools/data/cedict.txt.gz`，SHA-256 為 `98c1a804e9ecf103494c85c18300dcd792acced9d238350ebcd84297e77a2c30`。
MDBG 網址僅記錄來源，重建不會下載可變動的最新版。執行
`python tools/rebuild_dictionary.py --check` 可逐 byte 重建並比對字典與授權聲明。
所有字典輸入均保存在專案內並驗證 checksum。

### McBopomofo 片語讀音與彙總詞頻資料

`tools/data/mcbopomofo_bpmf_mappings.txt` 是 McBopomofo 多字片語與注音讀音表的未修改副本；`tools/data/mcbopomofo_phrase.occ` 是彙總詞語出現次數表的換行正規化副本。

- 來源專案：McBopomofo
- Repository：https://github.com/openvanilla/McBopomofo
- 固定 commit：`14f672cd9296deb4ff87034b05003b15a1e796f5`
- 片語讀音來源：https://github.com/openvanilla/McBopomofo/blob/14f672cd9296deb4ff87034b05003b15a1e796f5/Source/Data/BPMFMappings.txt
- 片語讀音 SHA-256：`51715ee5c731f9994be3b168d7681ed9692b8c335ae6fc2e7cfd4af6fd0e0781`
- 片語讀音取得日期：2026-07-17
- 詞頻來源：https://github.com/openvanilla/McBopomofo/blob/14f672cd9296deb4ff87034b05003b15a1e796f5/Source/Data/phrase.occ
- 取得日期：2026-07-11
- 上游 SHA-256：`2140ccad6945fd972dc0004ad44d2b4ba6ad50dd91dd883f51b72951fd01ed4e`
- LF 正規化 SHA-256：`0fc51c5245a8820e1003e3fa3fb2759b0d1b502a71da81bbfa265e9ac6c9fb5a`
- 授權：MIT
- 授權網址：https://github.com/openvanilla/McBopomofo/blob/14f672cd9296deb4ff87034b05003b15a1e796f5/LICENSE.txt
- 著作權標示：Copyright (c) 2011-2026 Mengjuei Hsieh et al.
- 本地授權副本：`tools/data/McBopomofo_LICENSE.txt`

本專案將片語讀音表轉成有聲調與無聲調的注音查詢鍵，與 CC-CEDICT 衍生候選去重合併，再使用彙總詞頻排序。上游資料說明指出 `BPMFMappings.txt` 最初由 libtabe 的 `tsi.src` 簡化後持續修改。libtabe 的 BSD 式授權聲明（TaBE Project、Pai-Hsiang Hsiao，以及中央研究院資訊科學研究所 Computer Systems and Communication Lab），連同 0.2.5 版授權要求的廣告致謝文字，完整收錄於 `app/src/main/assets/libtabe_LICENSE.txt`。本專案不會打包 McBopomofo 應用程式原始碼、原始語料或 IVS 資料；產生後的資產會在 `app/src/main/assets/zhuyin_cedict_LICENSE.txt` 保留來源與授權標示。

`app/src/main/assets/next_word.tsv`（下一詞建議）由 `tools/build_next_word_table.py` 產生，來源和授權都與下方的整句選字資料相同，詳見該節與 `sentence_model_NOTICE.txt`。

### 整句選字資料

`app/src/main/assets/sentence_model.bin` 記錄詞語和前後詞搭配的分數，用來挑選整句。由 `tools/build_sentence_model.py` 從內建字典、McBopomofo `phrase.occ` 和下列資料的短句產生：

- Mozilla Common Voice 台灣華語句子（CC0 1.0）：https://github.com/common-voice/common-voice/tree/main/server/data/zh-TW
- Tatoeba 中文句子（CC BY 2.0 FR），作者為 https://tatoeba.org 的貢獻者
- MASSIVE 1.1 zh-TW（CC BY 4.0），Copyright Amazon.com Inc. or its affiliates：https://github.com/alexa/massive
- 靈犀注音建置資料 0c-ime-data `bigram-20261019` 的 `0c_collect-ns.tsv`、`0c_collect-ss.tsv`（CC BY-SA 4.0），Copyright (C) 2026 Funmula Co., Limited：https://github.com/0c-biggo/0c-ime-data （只有詞對統計；本專案只留字典內的常見詞對並還原成次數，與 Funmula／0c 官方無關）

處理方式：依標點切句、去除重複，簡體句子用 OpenCC 轉成台灣用字。檔案只有分數，沒有句子，以 CC BY-SA 4.0 提供。短句保留在 `tools/data/sentence_corpus.txt.gz`，App 內聲明為 `sentence_model_NOTICE.txt`。

### 整句選字模型（Bopogram）

`app/src/main/assets/context_model.bin` 是 Bopogram 的輕量字級語言模型（`bopogram-charlm-lite-2026.12.1`，CC BY-SA 4.0），作者為 Bopogram 貢獻者：https://github.com/aqua0801/bopogram 。`tools/build_context_model.py` 只改檔案包裝，沒有改權重。`ContextModel.kt` 的計算程式由本專案依 Bopogram 公開的格式說明撰寫。訓練資料來源列在 App 內聲明 `context_model_NOTICE.txt`。本專案與 Bopogram 官方無關。檔案 SHA-256：`d8cca8773e269fd4b8643c4e8737d1f8c57066140616266e6c41783cc0f868d5`

### 鍵盤預設字型：思源黑體（Noto Sans TC）

`app/src/main/assets/keyboard_sans.otf` 是鍵盤的預設字型，由 Noto Sans TC Regular（Google 發行的思源黑體）可重現產生的 subset，包含 ASCII、標點、注音符號與內建字典用到的漢字。

- 著作權：© 2014-2021 Adobe (http://www.adobe.com/)
- 來源：https://github.com/notofonts/noto-cjk
- 固定版本：`523d033d6cb47f4a80c58a35753646f5c3608a78`（tag Sans2.004）
- 上游檔案：`Sans/SubsetOTF/TC/NotoSansTC-Regular.otf`
- 上游 SHA-256：`5bab0cb3c1cf89dde07c4a95a4054b195afbcfe784d69d75c340780712237537`
- 授權：SIL Open Font License 1.1
- 本地授權副本：`app/src/main/assets/keyboard_sans_OFL.txt`
- 本地來源聲明：`app/src/main/assets/keyboard_sans_FONT_NOTICE.txt`
- 重建腳本：`tools/build_keyboard_sans_font.py`

### ToneOZ 拼音文楷注音 subset

`app/src/main/assets/bopomofo.ttf` 是由 ToneOZ Pinyin WenKai Regular 可重現產生的 subset，只包含注音符號與聲調符號。

- 來源專案：ToneOZ Pinyin WenKai
- Repository：https://github.com/jeffreyxuan/toneoz-font-pinyin-wenkai
- 字型衍生關係：Fontworks Klee -> LXGW WenKai -> ToneOZ Pinyin WenKai
- 字型 metadata 中保留的其他著作權人：
  - Copyright 2021 LXGW (https://github.com/lxgw/LxgwWenKai)
  - Copyright 2020 The Klee Project Authors (https://github.com/fontworks-fonts/Klee)
- 固定 commit：`55facb136a7b22afd60ddf30ac0226661614d870`
- 上游檔案：`fonts/ttf/ToneOZ-Pinyin-WenKai-Regular.ttf`
- 上游 SHA-256：`153a826f06fd6d578adfd7235c72d3b5298698a319a48ff088dff43bd87c83e8`
- 授權：SIL Open Font License 1.1
- 本地授權副本：`app/src/main/assets/bopomofo_OFL.txt`
- 本地來源聲明：`app/src/main/assets/bopomofo_FONT_NOTICE.txt`
- 重建腳本：`tools/build_bopomofo_font.py`

subset 包含 U+3105-U+3129 與 U+02C7、U+02C9、U+02CA、U+02CB、U+02D9。字型軟體只因 subset 而修改，保留的 glyph outlines 沒有修改。打包檔案的 SHA-256 為 `7d2630c930012253c214100dae4fdccef582ed02be6bcbc313bed831ad672800`。

### 編譯進 App 的程式庫

App 使用 AndroidX、Material Components for Android、Kotlin 標準函式庫、kotlinx.coroutines 及少數 annotation 程式庫，全部採用 Apache License 2.0。`app/src/main/assets/dependencies_NOTICE.txt` 列出 release 版實際使用的版本，並收錄上游 Kotlin 與 kotlinx.coroutines 的 NOTICE；`app/src/main/assets/apache_LICENSE-2.0.txt` 是 repository `LICENSE` 的副本。兩者都會顯示在 App 內的「開放原始碼授權」頁。依賴變更時請同步更新清單（`gradlew :app:dependencies --configuration githubReleaseRuntimeClasspath`）。

### 按鍵預測的音節頻率

`app/src/main/assets/zhuyin_syllable_frequency.tsv` 由 `tools/build_syllable_frequency.py` 從上述同一份 McBopomofo `phrase.occ` 與 `BPMFMappings.txt` 產生：每個詞的次數加到它讀音的各個音節上。適用上述同一份 MIT 授權。

### ONNX Runtime（GitHub 完整版與 Google Play 版）

選用的選字模型使用 ONNX Runtime 1.22.0（`com.microsoft.onnxruntime:onnxruntime-android`）執行，Copyright (c) Microsoft Corporation，MIT 授權（https://onnxruntime.ai）。授權與第三方聲明取自 1.22.0 官方發行套件、未經修改，打包為 `app/src/main/assets/onnxruntime_LICENSE.txt` 與 `app/src/main/assets/onnxruntime_ThirdPartyNotices.txt`，並顯示在 App 內的「開放原始碼授權」頁。GitHub 一般版（`githubLite`）不含這個引擎。

### 選字模型包（另外發佈）

App 本身不含任何模型。隨版本另外提供的模型包，是將 0c D512（https://huggingface.co/Funmula/0c-sequence-d512）的 4-bit `q4/` 檔案原封不動重新打包，Copyright (c) 2026 Funmula Corp Limited，MIT 授權。模型包內附該授權與 NOTICE 檔。不包含其他注音輸入法的程式碼。

## 未打包的參考資料

本專案為獨立實作。

本專案與 Apple Inc. 無關，也未獲其背書或贊助。repository 名稱、套件名稱與類別名稱中的「iOS」僅用來描述啟發本設計的鍵盤操作方式。本專案不包含任何 Apple 原始碼、圖像、音效或其他素材。

開發過程中曾參考公開可取得的中文輸入法與語言資源，以了解一般輸入流程、鍵盤互動設計及注音輸入習慣。

這些參考資料僅用於行為研究、設計比較與語言資料驗證。除前述「實際打包的第三方資料」明確列出的內容外，本 repository 不包含來自這些參考資料的第三方程式碼、專有詞庫、視覺素材、商標素材、爬取資料集或其他受版權保護內容。

目前實際隨專案提供的候選字典，合併 CC-CEDICT 衍生詞條與前述另行標示來源的 McBopomofo 片語讀音及彙總詞頻資料。

## 未來新增資料的 repository 政策

新增任何字典、詞頻表、鍵盤版面素材或其他第三方資料前，請先完成以下事項：

1. 確認授權允許預期用途。
2. 在本檔案中加入來源網址、取得日期與授權條款。
3. 盡可能將產生後的資料與轉換腳本分開保存。
4. 清楚記錄轉換方式，使資料能夠重新產生。
5. 不要提交授權不明或與重新散布不相容的爬取資料、專有資料或受保護資料。
