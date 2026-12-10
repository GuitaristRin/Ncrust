// LRC 解析与双语合并。
//
// 规则真源 `spec/fixtures/lrc/README.md`：
// - 时间戳 `[MM:SS]` / `[MM:SS.mm]` / `[MM:SS.mmm]`，两位毫秒按十毫秒解释；
// - 行首连续多个时间戳各自生成一行（#46）；
// - 文本取全部时间戳后的剩餘并 trim，空文本丢弃；无时间戳的行忽略；
// - 输出按 timeMs 稳定升序；
// - 合并按 timeMs 精确对齐，孤立译文忽略。

#[derive(Debug, Clone, Default, PartialEq)]
pub struct LrcLine {
    pub time_ms: u64,
    pub text: String,
    pub translation: String,
}

/// 解析行首 `[MM:SS.xxx]`；返回（时间毫秒, 消费到的字节数）。
fn parse_timestamp(line: &str) -> Option<(u64, usize)> {
    let bytes = line.as_bytes();
    if bytes.first() != Some(&b'[') {
        return None;
    }
    let mut i = 1;
    let start_min = i;
    while i < bytes.len() && bytes[i].is_ascii_digit() {
        i += 1;
    }
    if i == start_min || bytes.get(i) != Some(&b':') {
        return None;
    }
    let minutes: u64 = line[start_min..i].parse().ok()?;
    i += 1;
    let start_sec = i;
    while i < bytes.len() && bytes[i].is_ascii_digit() {
        i += 1;
    }
    if i == start_sec {
        return None;
    }
    let seconds: u64 = line[start_sec..i].parse().ok()?;
    if seconds >= 60 {
        return None;
    }
    let mut millis = 0u64;
    if bytes.get(i) == Some(&b'.') {
        i += 1;
        let start_frac = i;
        while i < bytes.len() && bytes[i].is_ascii_digit() {
            i += 1;
        }
        if i == start_frac {
            return None;
        }
        let frac = &line[start_frac..i];
        let digits: String = frac.chars().take(3).collect();
        let value: u64 = digits.parse().ok()?;
        millis = match digits.len() {
            1 => value * 100,
            2 => value * 10,
            _ => value,
        };
    }
    if bytes.get(i) != Some(&b']') {
        return None;
    }
    Some(((minutes * 60 + seconds) * 1000 + millis, i + 1))
}

/// 解析一首 LRC，按时间稳定升序返回；translation 恒为空串。
pub fn parse(lrc: &str) -> Vec<LrcLine> {
    let mut out = Vec::new();
    for raw in lrc.lines() {
        let line = raw.trim_start_matches('\u{feff}');
        let mut rest = line;
        let mut times = Vec::new();
        // 行首连续时间戳；遇到第一个非时间戳前缀就停。
        while let Some((ms, consumed)) = parse_timestamp(rest) {
            times.push(ms);
            rest = &rest[consumed..];
            // 允许时间戳之间夹空格（个别客户端会写 `[00:01.00] [00:02.00]`）。
            rest = rest.trim_start();
        }
        let text = rest.trim();
        if times.is_empty() || text.is_empty() {
            continue;
        }
        for time_ms in times {
            out.push(LrcLine {
                time_ms,
                text: text.to_string(),
                translation: String::new(),
            });
        }
    }
    out.sort_by_key(|line| line.time_ms);
    out
}

/// 合并原文与译文：译文按 timeMs 精确对齐，多出的孤立行忽略。
pub fn merge(lrc: &str, tlyric: &str) -> Vec<LrcLine> {
    let mut lines = parse(lrc);
    let translations = parse(tlyric);
    for line in &mut lines {
        if let Some(t) = translations.iter().find(|t| t.time_ms == line.time_ms) {
            line.translation = t.text.clone();
        }
    }
    lines
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn multi_timestamp_shares_text() {
        let lines = parse("[00:01.00][00:02.00]word");
        assert_eq!(lines.len(), 2);
        assert_eq!(lines[0].time_ms, 1000);
        assert_eq!(lines[1].time_ms, 2000);
        assert!(lines.iter().all(|l| l.text == "word"));
    }

    #[test]
    fn empty_text_is_dropped() {
        assert!(parse("[00:01.00]   ").is_empty());
        assert!(parse("没有时间戳").is_empty());
    }
}
