// 播放队列状态机，语义基线是 Android `MainScreen` 的队列函数，测试读
// `spec/fixtures/queue/queue.json`。
//
// 唯一硬不变量：`items[current]` 恒等于正在播放的歌。因此每次去重/删除/移动都
// **先记住当前歌 id，改完再按身份重新定位索引**，不能只做数值 clamp。

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum QueueMode {
    #[default]
    Cycle,
    Single,
    Shuffle,
    Line,
    Infinity,
}

impl QueueMode {
    pub fn from_name(name: &str) -> Self {
        match name {
            "SINGLE" => Self::Single,
            "SHUFFLE" => Self::Shuffle,
            "LINE" => Self::Line,
            "INFINITY" => Self::Infinity,
            _ => Self::Cycle,
        }
    }

    pub fn name(self) -> &'static str {
        match self {
            Self::Cycle => "CYCLE",
            Self::Single => "SINGLE",
            Self::Shuffle => "SHUFFLE",
            Self::Line => "LINE",
            Self::Infinity => "INFINITY",
        }
    }
}

#[derive(Debug, Clone, Default)]
pub struct Queue {
    pub items: Vec<u64>,
    /// 当前索引；-1 表示没有在播歌曲。
    pub current: i32,
    pub mode: QueueMode,
    /// 打乱表：items 下标的排列，首项恒为 current。
    pub shuffled: Vec<usize>,
    pub shuffled_pos: usize,
}

impl Queue {
    pub fn new(items: Vec<u64>, current: i32, mode: QueueMode) -> Self {
        let mut q = Self {
            items,
            current,
            mode,
            shuffled: Vec::new(),
            shuffled_pos: 0,
        };
        q.regenerate_shuffle();
        q
    }

    pub fn is_empty(&self) -> bool {
        self.items.is_empty()
    }

    pub fn current_id(&self) -> Option<u64> {
        self.items.get(self.current as usize).copied()
    }

    fn locate(&self, id: u64) -> Option<usize> {
        self.items.iter().position(|x| *x == id)
    }

    /// 记下当前歌 id → 执行修改 → 按身份回位；当前歌被删除时落到原槽位的下一项。
    fn with_current_identity(&mut self, mutate: impl FnOnce(&mut Self, Option<u64>)) {
        let id = self.current_id();
        mutate(self, id);
        if let Some(id) = id {
            match self.locate(id) {
                Some(index) => self.current = index as i32,
                None => {
                    // 当前歌不在队列里了：current 已由调用方按「原槽位」语义给出。
                }
            }
        }
        if self.current as usize >= self.items.len() {
            self.current = self.items.len() as i32 - 1;
        }
        self.regenerate_shuffle();
    }

    pub fn insert_next(&mut self, id: u64) {
        if self.items.is_empty() || self.current < 0 {
            self.items = vec![id];
            self.current = 0;
            self.regenerate_shuffle();
            return;
        }
        if self.current_id() == Some(id) {
            return;
        }
        self.with_current_identity(|q, current_id| {
            if let Some(old) = q.locate(id) {
                q.items.remove(old);
                // 旧位置可能在当前歌之前：删除后先按身份回位，再算插入点。
                if let Some(cid) = current_id {
                    q.current = q.locate(cid).map(|i| i as i32).unwrap_or(q.current);
                }
            }
            let at = q.current as usize + 1;
            q.items.insert(at, id);
        });
    }

    pub fn append(&mut self, id: u64) {
        if self.items.is_empty() || self.current < 0 {
            self.items = vec![id];
            self.current = 0;
            self.regenerate_shuffle();
            return;
        }
        if self.current_id() == Some(id) {
            return;
        }
        self.with_current_identity(|q, _| {
            if let Some(old) = q.locate(id) {
                q.items.remove(old);
            }
            q.items.push(id);
        });
    }

    /// 播放单曲：已在队列则直接聚焦；否则插到当前歌之后并聚焦。
    pub fn play_song(&mut self, id: u64) {
        if self.items.is_empty() || self.current < 0 {
            self.items = vec![id];
            self.current = 0;
            self.regenerate_shuffle();
            return;
        }
        if let Some(index) = self.locate(id) {
            self.current = index as i32;
            self.regenerate_shuffle();
            return;
        }
        self.insert_next(id);
        if let Some(index) = self.locate(id) {
            self.current = index as i32;
        }
        self.regenerate_shuffle();
    }

    pub fn insert_all_next(&mut self, ids: &[u64]) {
        if self.items.is_empty() || self.current < 0 {
            self.replace(ids);
            return;
        }
        self.with_current_identity(|q, current_id| {
            let mut batch: Vec<u64> = Vec::new();
            for id in ids {
                if Some(*id) == current_id || batch.contains(id) {
                    continue;
                }
                if let Some(old) = q.locate(*id) {
                    q.items.remove(old);
                }
                batch.push(*id);
            }
            // 批里去重会移除当前歌之前的旧项：插入点必须按当前歌的新位置重算。
            if let Some(cid) = current_id {
                q.current = q.locate(cid).map(|i| i as i32).unwrap_or(q.current);
            }
            let at = (q.current as usize + 1).min(q.items.len());
            for (offset, id) in batch.into_iter().enumerate() {
                q.items.insert(at + offset, id);
            }
        });
    }

    pub fn append_all(&mut self, ids: &[u64]) {
        if self.items.is_empty() || self.current < 0 {
            self.replace(ids);
            return;
        }
        self.with_current_identity(|q, _| {
            for id in ids {
                if !q.items.contains(id) {
                    q.items.push(*id);
                }
            }
        });
    }

    /// 删除指定索引；删除当前曲时落到原槽位的下一项（队尾则前移）。
    pub fn remove_at(&mut self, index: usize) {
        if index >= self.items.len() {
            return;
        }
        self.with_current_identity(|q, current_id| {
            let removed_is_current = Some(q.items[index]) == current_id;
            if removed_is_current {
                // 先让 current 指向原槽位，删除后该槽位就是原来的下一项。
                q.current = index as i32;
            }
            q.items.remove(index);
        });
        if self.items.is_empty() {
            self.current = -1;
        }
    }

    /// 拖拽排序：目标下标按「插入后」的最终位置解释；当前项跟随其歌曲移动。
    pub fn move_item(&mut self, from: usize, to: usize) {
        if from >= self.items.len() || to >= self.items.len() || from == to {
            return;
        }
        self.with_current_identity(|q, _| {
            let item = q.items.remove(from);
            q.items.insert(to, item);
        });
    }

    pub fn play_from(&mut self, index: usize) {
        if index < self.items.len() {
            self.current = index as i32;
            self.regenerate_shuffle();
        }
    }

    pub fn replace(&mut self, ids: &[u64]) {
        self.items = ids.to_vec();
        self.current = if self.items.is_empty() { -1 } else { 0 };
        self.regenerate_shuffle();
    }

    /// 重新生成打乱表：随机排列，但首项必须是当前索引、位置归零。
    pub fn regenerate_shuffle(&mut self) {
        if self.mode != QueueMode::Shuffle {
            self.shuffled.clear();
            self.shuffled_pos = 0;
            return;
        }
        if self.items.is_empty() || self.current < 0 {
            self.shuffled.clear();
            self.shuffled_pos = 0;
            return;
        }
        let n = self.items.len();
        let mut order: Vec<usize> = (0..n).collect();
        // 与当前歌曲位置相关的确定性洗牌：测试可复现，用户仍得到打乱顺序。
        let mut state = (self.current as u64 + 1).wrapping_mul(0x9E37_79B9_7F4A_7C15);
        for i in (1..n).rev() {
            state ^= state << 13;
            state ^= state >> 7;
            state ^= state << 17;
            let j = (state % (i as u64 + 1)) as usize;
            order.swap(i, j);
        }
        let current = self.current as usize;
        if let Some(pos) = order.iter().position(|i| *i == current) {
            order.swap(0, pos);
        }
        self.shuffled = order;
        self.shuffled_pos = 0;
    }

    /// 打乱模式下取下一首的下标；未打乱返回 None。
    pub fn shuffle_next_index(&mut self) -> Option<usize> {
        if self.mode != QueueMode::Shuffle || self.shuffled.is_empty() {
            return None;
        }
        self.shuffled_pos = (self.shuffled_pos + 1) % self.shuffled.len();
        self.shuffled.get(self.shuffled_pos).copied()
    }

    /// 下一首（对应 Windows `MoveNext` / Android `playNext`）。
    ///
    /// LINE 到队尾返回 None 且不动索引；CYCLE 回绕；SINGLE 返回当前曲；INFINITY 由调用方
    /// 取相似歌续队，不在本地回绕。
    pub fn next_track(&mut self) -> Option<u64> {
        if self.items.is_empty() || self.current < 0 {
            return None;
        }
        let len = self.items.len();
        let current = self.current as usize;
        match self.mode {
            QueueMode::Infinity => None,
            QueueMode::Single => self.current_id(),
            QueueMode::Shuffle => {
                let index = self.shuffle_next_index()?;
                self.current = index as i32;
                self.current_id()
            }
            QueueMode::Line => {
                if current + 1 >= len {
                    None
                } else {
                    self.current += 1;
                    self.current_id()
                }
            }
            QueueMode::Cycle => {
                self.current = ((current + 1) % len) as i32;
                self.current_id()
            }
        }
    }

    /// 上一首（对应 Windows `MovePrevious` / Android `playPrevious`）。
    ///
    /// INFINITY 不可回退；SINGLE 不动索引、返回当前曲（界面据此 seek 回 0）；SHUFFLE 在打乱表
    /// 首位时返回 None；其余模式在队首回绕到队尾。
    pub fn previous(&mut self) -> Option<u64> {
        if self.items.is_empty() || self.current < 0 {
            return None;
        }
        match self.mode {
            QueueMode::Infinity => None,
            QueueMode::Single => self.current_id(),
            QueueMode::Shuffle => {
                let index = self.shuffle_prev_index()?;
                self.current = index as i32;
                self.current_id()
            }
            QueueMode::Cycle | QueueMode::Line => {
                let len = self.items.len();
                let current = self.current as usize;
                self.current = if current > 0 { current - 1 } else { len - 1 } as i32;
                self.current_id()
            }
        }
    }

    /// 打乱模式下取上一首的下标。
    pub fn shuffle_prev_index(&mut self) -> Option<usize> {
        if self.mode != QueueMode::Shuffle || self.shuffled.is_empty() {
            return None;
        }
        // 打乱表首位没有上一首（Windows MovePrevious 同样返回 null），不做回绕。
        if self.shuffled_pos == 0 {
            return None;
        }
        self.shuffled_pos -= 1;
        self.shuffled.get(self.shuffled_pos).copied()
    }

    /// 断言用：打乱表是 0..n 的排列，首项为当前索引。
    pub fn shuffle_is_valid(&self) -> bool {
        let n = self.items.len();
        if self.shuffled.len() != n {
            return false;
        }
        let mut sorted = self.shuffled.clone();
        sorted.sort_unstable();
        sorted == (0..n).collect::<Vec<_>>()
            && self.shuffled.first() == Some(&(self.current as usize))
            && self.shuffled_pos == 0
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn remove_before_current_preserves_identity() {
        let mut q = Queue::new(vec![1, 2, 3, 4], 2, QueueMode::Cycle);
        q.remove_at(0);
        assert_eq!(q.items, vec![2, 3, 4]);
        assert_eq!(q.current_id(), Some(3));
    }

    #[test]
    fn dedupe_insert_keeps_current_song() {
        let mut q = Queue::new(vec![5, 1, 3, 2], 2, QueueMode::Cycle);
        q.insert_next(5);
        assert_eq!(q.items, vec![1, 3, 5, 2]);
        assert_eq!(q.current_id(), Some(3));
    }

    #[test]
    fn shuffle_always_starts_at_current() {
        let mut q = Queue::new(vec![1, 2, 3, 4, 5], 3, QueueMode::Shuffle);
        assert!(q.shuffle_is_valid());
        q.remove_at(0);
        assert!(q.shuffle_is_valid());
    }
}
