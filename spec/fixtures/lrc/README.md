# fixtures/lrc —— 歌词解析与双语合并

LRC 时间戳解析与 `tlyric` 合并的固定答案（见 `spec/README.md`）。

## schema

`lrc.json` 是用例数组，每条带 `kind`：

| kind | input | expect |
|---|---|---|
| `parse` | `{ "lrc": "<LRC 文本>" }` | `{ "lines": [ { "timeMs": <long>, "text": "<文本>" } ] }` |
| `merge` | `{ "lrc": "<原词>", "tlyric": "<翻译>" }` | `{ "lines": [ { "timeMs": <long>, "text": "<原句>", "translation": "<译文或空串>" } ] }` |

## 规则（与 Android `LrcParser.kt` / `LyricsView.kt` 一致）

- 时间戳格式 `[MM:SS]`、`[MM:SS.mm]` 或 `[MM:SS.mmm]`；**两位**毫秒按十毫秒解释
  （`03` → 30ms），省略毫秒时按 0ms。
- **行首连续**的每一个时间戳各自生成一行歌词：`[00:01.00][00:02.00]word` 产出
  `{1000,"word"}` 与 `{2000,"word"}` 两行（#46）。行中间或末尾出现的 `[..]` 不算
  行首时间戳，会原样进入歌词文本。
- 文本取行首全部时间戳之后的剩余部分并 `trim()`；空文本的行丢弃。
- 无时间戳的行忽略；输出按 `timeMs` 升序（稳定排序）。
- 合并：译文按 `timeMs` **精确**对齐原句（网易 tlyric 与原 lrc 时间戳一致）；
  原句没有对应时间戳的译文时，`translation` 为空串；译文里多出的孤立行忽略。
