use std::collections::VecDeque;
use vte::{Params, Parser, Perform};

pub const DEFAULT_FG: u32 = 0xFFE2E6EA;
pub const DEFAULT_BG: u32 = 0xFF000000;

pub const FLAG_BOLD: u8 = 1 << 0;
pub const FLAG_DIM: u8 = 1 << 1;
pub const FLAG_ITALIC: u8 = 1 << 2;
pub const FLAG_UNDERLINE: u8 = 1 << 3;
pub const FLAG_INVERSE: u8 = 1 << 4;

/// Bastion OLED 16-color ANSI palette (crisp obsidian steel + umbral violet + sage + oxblood).
const ANSI_16: [u32; 16] = [
    0xFF0E0E11, // 0 black
    0xFFE06C75, // 1 red / coral
    0xFF67C587, // 2 green / sage
    0xFFE5A94C, // 3 yellow / amber
    0xFF7E7BB8, // 4 blue / umbral violet
    0xFFA678B4, // 5 magenta / mystic violet
    0xFF8FB0C6, // 6 cyan / forged steel
    0xFFBFBDC7, // 7 white / ash silver
    0xFF5C636C, // 8 bright black
    0xFFEF828B, // 9 bright red
    0xFF83DAA0, // 10 bright green
    0xFFF2C273, // 11 bright yellow
    0xFF9A96D6, // 12 bright blue / violet glow
    0xFFC7A8E8, // 13 bright magenta
    0xFFACD0E6, // 14 bright cyan
    0xFFF2F1F8, // 15 bright white / blazing bone
];

#[derive(Debug, Clone, Copy)]
pub struct Cell {
    pub ch: char,
    pub fg: u32,
    pub bg: u32,
    pub flags: u8,
}

impl Default for Cell {
    fn default() -> Self {
        Self {
            ch: ' ',
            fg: DEFAULT_FG,
            bg: DEFAULT_BG,
            flags: 0,
        }
    }
}

/// Flat Android canvas buffers. Each cell carries one Unicode scalar and two ARGB ints.
pub struct TerminalSnapshot {
    pub cols: usize,
    pub rows: usize,
    pub cursor_col: usize,
    pub cursor_row: usize,
    pub cursor_visible: bool,
    pub scrollback_len: usize,
    pub glyphs: Vec<i32>,
    pub fg: Vec<i32>,
    pub bg: Vec<i32>,
}

struct ScreenState {
    cols: usize,
    rows: usize,
    grid: Vec<Vec<Cell>>,
    scrollback: VecDeque<Vec<Cell>>,
    max_scrollback: usize,
    alt_grid: Option<Vec<Vec<Cell>>>,
    alt_saved_cursor: (usize, usize),
    cur_col: usize,
    cur_row: usize,
    saved_cursor: (usize, usize),
    wrap_pending: bool,
    autowrap: bool,
    bracketed_paste: bool,
    cursor_visible: bool,
    scroll_top: usize,
    scroll_bottom: usize,
    fg: u32,
    bg: u32,
    flags: u8,
    title: String,
    /// Optional reply bytes (e.g. DSR `\x1b[6n` cursor position response) to send back to PTY.
    outbound: Vec<u8>,
}

impl ScreenState {
    fn new(cols: usize, rows: usize) -> Self {
        let cols = cols.max(10);
        let rows = rows.max(4);
        Self {
            cols,
            rows,
            grid: vec![vec![Cell::default(); cols]; rows],
            scrollback: VecDeque::with_capacity(1024),
            max_scrollback: 2000,
            alt_grid: None,
            alt_saved_cursor: (0, 0),
            cur_col: 0,
            cur_row: 0,
            saved_cursor: (0, 0),
            wrap_pending: false,
            autowrap: true,
            bracketed_paste: false,
            cursor_visible: true,
            scroll_top: 0,
            scroll_bottom: rows - 1,
            fg: DEFAULT_FG,
            bg: DEFAULT_BG,
            flags: 0,
            title: String::new(),
            outbound: Vec::new(),
        }
    }

    fn blank_cell(&self) -> Cell {
        Cell {
            ch: ' ',
            fg: self.fg,
            bg: self.bg,
            flags: 0,
        }
    }

    fn scroll_up(&mut self, count: usize) {
        let top = self.scroll_top.min(self.rows - 1);
        let bot = self.scroll_bottom.min(self.rows - 1);
        if top > bot {
            return;
        }
        for _ in 0..count {
            let removed = self.grid.remove(top);
            if top == 0 && bot == self.rows - 1 && self.alt_grid.is_none() {
                if self.scrollback.len() >= self.max_scrollback {
                    self.scrollback.pop_front();
                }
                self.scrollback.push_back(removed);
            }
            self.grid.insert(bot, vec![self.blank_cell(); self.cols]);
        }
    }

    fn scroll_down(&mut self, count: usize) {
        let top = self.scroll_top.min(self.rows - 1);
        let bot = self.scroll_bottom.min(self.rows - 1);
        if top > bot {
            return;
        }
        for _ in 0..count {
            self.grid.remove(bot);
            self.grid.insert(top, vec![self.blank_cell(); self.cols]);
        }
    }

    fn line_feed(&mut self) {
        self.wrap_pending = false;
        if self.cur_row == self.scroll_bottom {
            self.scroll_up(1);
        } else if self.cur_row + 1 < self.rows {
            self.cur_row += 1;
        }
    }

    fn reverse_index(&mut self) {
        self.wrap_pending = false;
        if self.cur_row == self.scroll_top {
            self.scroll_down(1);
        } else if self.cur_row > 0 {
            self.cur_row -= 1;
        }
    }

    fn put_char(&mut self, ch: char) {
        if self.wrap_pending {
            self.wrap_pending = false;
            if self.autowrap {
                self.cur_col = 0;
                self.line_feed();
            }
        }
        let col = self.cur_col.min(self.cols - 1);
        let row = self.cur_row.min(self.rows - 1);
        self.grid[row][col] = Cell {
            ch,
            fg: self.fg,
            bg: self.bg,
            flags: self.flags,
        };
        if self.cur_col + 1 >= self.cols {
            if self.autowrap {
                self.wrap_pending = true;
            }
        } else {
            self.cur_col += 1;
        }
    }

    fn resize(&mut self, new_cols: usize, new_rows: usize) {
        let new_cols = new_cols.max(10);
        let new_rows = new_rows.max(4);
        if new_cols == self.cols && new_rows == self.rows {
            return;
        }
        for row in &mut self.grid {
            row.resize(new_cols, Cell::default());
        }
        if new_rows > self.rows {
            for _ in self.rows..new_rows {
                self.grid.push(vec![Cell::default(); new_cols]);
            }
        } else if new_rows < self.rows {
            let excess = self.rows - new_rows;
            // Push top lines into scrollback if cursor is near bottom (main buffer only)
            let trim_top = if self.alt_grid.is_none() && self.cur_row >= new_rows {
                (self.cur_row + 1 - new_rows).min(excess)
            } else {
                0
            };
            for _ in 0..trim_top {
                let removed = self.grid.remove(0);
                if self.scrollback.len() >= self.max_scrollback {
                    self.scrollback.pop_front();
                }
                self.scrollback.push_back(removed);
            }
            self.cur_row = self.cur_row.saturating_sub(trim_top);
            self.grid.truncate(new_rows);
        }
        if let Some(ref mut alt) = self.alt_grid {
            for row in alt.iter_mut() {
                row.resize(new_cols, Cell::default());
            }
            alt.resize(new_rows, vec![Cell::default(); new_cols]);
        }
        self.cols = new_cols;
        self.rows = new_rows;
        self.scroll_top = 0;
        self.scroll_bottom = new_rows - 1;
        self.cur_col = self.cur_col.min(new_cols - 1);
        self.cur_row = self.cur_row.min(new_rows - 1);
        self.wrap_pending = false;
    }

    fn enter_alt_screen(&mut self) {
        if self.alt_grid.is_none() {
            let main = std::mem::replace(&mut self.grid, vec![vec![Cell::default(); self.cols]; self.rows]);
            self.alt_grid = Some(main);
            self.alt_saved_cursor = (self.cur_col, self.cur_row);
            self.cur_col = 0;
            self.cur_row = 0;
            self.wrap_pending = false;
            self.scroll_top = 0;
            self.scroll_bottom = self.rows - 1;
        }
    }

    fn leave_alt_screen(&mut self) {
        if let Some(main) = self.alt_grid.take() {
            self.grid = main;
            self.cur_col = self.alt_saved_cursor.0.min(self.cols - 1);
            self.cur_row = self.alt_saved_cursor.1.min(self.rows - 1);
            self.wrap_pending = false;
            self.scroll_top = 0;
            self.scroll_bottom = self.rows - 1;
        }
    }

    fn apply_sgr(&mut self, params: &Params) {
        let mut iter = params.iter().peekable();
        if iter.peek().is_none() {
            self.fg = DEFAULT_FG;
            self.bg = DEFAULT_BG;
            self.flags = 0;
            return;
        }
        while let Some(slice) = iter.next() {
            let code = slice.first().copied().unwrap_or(0);
            match code {
                0 => {
                    self.fg = DEFAULT_FG;
                    self.bg = DEFAULT_BG;
                    self.flags = 0;
                }
                1 => self.flags |= FLAG_BOLD,
                2 => self.flags |= FLAG_DIM,
                3 => self.flags |= FLAG_ITALIC,
                4 => self.flags |= FLAG_UNDERLINE,
                7 => self.flags |= FLAG_INVERSE,
                22 => self.flags &= !(FLAG_BOLD | FLAG_DIM),
                23 => self.flags &= !FLAG_ITALIC,
                24 => self.flags &= !FLAG_UNDERLINE,
                27 => self.flags &= !FLAG_INVERSE,
                30..=37 => self.fg = ANSI_16[(code - 30) as usize],
                39 => self.fg = DEFAULT_FG,
                40..=47 => self.bg = ANSI_16[(code - 40) as usize],
                49 => self.bg = DEFAULT_BG,
                90..=97 => self.fg = ANSI_16[(code - 90 + 8) as usize],
                100..=107 => self.bg = ANSI_16[(code - 100 + 8) as usize],
                38 | 48 => {
                    let is_fg = code == 38;
                    // Handle colon-separated subparams OR semicolon-separated params
                    if slice.len() >= 2 {
                        match slice[1] {
                            5 if slice.len() >= 3 => {
                                let c = xterm_256_color(slice[2] as u8);
                                if is_fg { self.fg = c; } else { self.bg = c; }
                            }
                            2 if slice.len() >= 5 => {
                                let (r, g, b) = if slice.len() >= 6 {
                                    (slice[3], slice[4], slice[5])
                                } else {
                                    (slice[2], slice[3], slice[4])
                                };
                                let c = rgb_argb(r as u8, g as u8, b as u8);
                                if is_fg { self.fg = c; } else { self.bg = c; }
                            }
                            _ => {}
                        }
                    } else if let Some(mode_slice) = iter.next() {
                        match mode_slice.first().copied().unwrap_or(0) {
                            5 => {
                                if let Some(idx_s) = iter.next() {
                                    let c = xterm_256_color(idx_s[0] as u8);
                                    if is_fg { self.fg = c; } else { self.bg = c; }
                                }
                            }
                            2 => {
                                let r = iter.next().and_then(|s| s.first().copied()).unwrap_or(0) as u8;
                                let g = iter.next().and_then(|s| s.first().copied()).unwrap_or(0) as u8;
                                let b = iter.next().and_then(|s| s.first().copied()).unwrap_or(0) as u8;
                                let c = rgb_argb(r, g, b);
                                if is_fg { self.fg = c; } else { self.bg = c; }
                            }
                            _ => {}
                        }
                    }
                }
                _ => {}
            }
        }
    }
}

fn rgb_argb(r: u8, g: u8, b: u8) -> u32 {
    0xFF00_0000u32 | ((r as u32) << 16) | ((g as u32) << 8) | (b as u32)
}

fn xterm_256_color(idx: u8) -> u32 {
    if idx < 16 {
        return ANSI_16[idx as usize];
    }
    if idx >= 232 {
        let v = 8 + (idx - 232) * 10;
        return rgb_argb(v, v, v);
    }
    let n = idx - 16;
    let r = n / 36;
    let g = (n % 36) / 6;
    let b = n % 6;
    let map = |c: u8| if c == 0 { 0 } else { 55 + c * 40 };
    rgb_argb(map(r), map(g), map(b))
}

fn p1(params: &Params, idx: usize, default: usize) -> usize {
    params
        .iter()
        .nth(idx)
        .and_then(|s| s.first().copied())
        .map(|v| if v == 0 { default } else { v as usize })
        .unwrap_or(default)
}

fn p0(params: &Params, idx: usize, default: usize) -> usize {
    params
        .iter()
        .nth(idx)
        .and_then(|s| s.first().copied())
        .map(|v| v as usize)
        .unwrap_or(default)
}

impl Perform for ScreenState {
    fn print(&mut self, c: char) {
        self.put_char(c);
    }

    fn execute(&mut self, byte: u8) {
        match byte {
            0x08 => {
                // BS
                self.wrap_pending = false;
                self.cur_col = self.cur_col.saturating_sub(1);
            }
            0x09 => {
                // TAB
                self.wrap_pending = false;
                let next_tab = ((self.cur_col / 8) + 1) * 8;
                self.cur_col = next_tab.min(self.cols - 1);
            }
            0x0A..=0x0C => self.line_feed(),
            0x0D => {
                self.wrap_pending = false;
                self.cur_col = 0;
            }
            _ => {}
        }
    }

    fn osc_dispatch(&mut self, params: &[&[u8]], _bell_terminated: bool) {
        if params.len() >= 2 && (params[0] == b"0" || params[0] == b"2") {
            self.title = String::from_utf8_lossy(params[1]).into_owned();
        }
    }

    fn esc_dispatch(&mut self, _intermediates: &[u8], _ignore: bool, byte: u8) {
        match byte {
            b'7' => self.saved_cursor = (self.cur_col, self.cur_row),
            b'8' => {
                self.cur_col = self.saved_cursor.0.min(self.cols - 1);
                self.cur_row = self.saved_cursor.1.min(self.rows - 1);
                self.wrap_pending = false;
            }
            b'M' => self.reverse_index(),
            b'c' => {
                let (c, r) = (self.cols, self.rows);
                *self = ScreenState::new(c, r);
            }
            _ => {}
        }
    }

    fn csi_dispatch(&mut self, params: &Params, intermediates: &[u8], _ignore: bool, action: char) {
        let is_priv = intermediates.contains(&b'?');
        match action {
            'A' => {
                self.wrap_pending = false;
                self.cur_row = self.cur_row.saturating_sub(p1(params, 0, 1));
            }
            'B' | 'e' => {
                self.wrap_pending = false;
                self.cur_row = (self.cur_row + p1(params, 0, 1)).min(self.rows - 1);
            }
            'C' | 'a' => {
                self.wrap_pending = false;
                self.cur_col = (self.cur_col + p1(params, 0, 1)).min(self.cols - 1);
            }
            'D' => {
                self.wrap_pending = false;
                self.cur_col = self.cur_col.saturating_sub(p1(params, 0, 1));
            }
            'E' => {
                self.wrap_pending = false;
                self.cur_row = (self.cur_row + p1(params, 0, 1)).min(self.rows - 1);
                self.cur_col = 0;
            }
            'F' => {
                self.wrap_pending = false;
                self.cur_row = self.cur_row.saturating_sub(p1(params, 0, 1));
                self.cur_col = 0;
            }
            'G' | '`' => {
                self.wrap_pending = false;
                self.cur_col = p1(params, 0, 1).saturating_sub(1).min(self.cols - 1);
            }
            'd' => {
                self.wrap_pending = false;
                self.cur_row = p1(params, 0, 1).saturating_sub(1).min(self.rows - 1);
            }
            'H' | 'f' => {
                self.wrap_pending = false;
                let row = p1(params, 0, 1).saturating_sub(1).min(self.rows - 1);
                let col = p1(params, 1, 1).saturating_sub(1).min(self.cols - 1);
                self.cur_row = row;
                self.cur_col = col;
            }
            'J' => {
                let mode = p0(params, 0, 0);
                let blank = self.blank_cell();
                match mode {
                    0 => {
                        for c in self.cur_col..self.cols {
                            self.grid[self.cur_row][c] = blank;
                        }
                        for r in (self.cur_row + 1)..self.rows {
                            self.grid[r].fill(blank);
                        }
                    }
                    1 => {
                        for r in 0..self.cur_row {
                            self.grid[r].fill(blank);
                        }
                        for c in 0..=self.cur_col.min(self.cols - 1) {
                            self.grid[self.cur_row][c] = blank;
                        }
                    }
                    2 | 3 => {
                        for r in 0..self.rows {
                            self.grid[r].fill(blank);
                        }
                        if mode == 3 {
                            self.scrollback.clear();
                        }
                    }
                    _ => {}
                }
            }
            'K' => {
                let mode = p0(params, 0, 0);
                let blank = self.blank_cell();
                let r = self.cur_row;
                match mode {
                    0 => {
                        for c in self.cur_col..self.cols {
                            self.grid[r][c] = blank;
                        }
                    }
                    1 => {
                        for c in 0..=self.cur_col.min(self.cols - 1) {
                            self.grid[r][c] = blank;
                        }
                    }
                    2 => self.grid[r].fill(blank),
                    _ => {}
                }
            }
            'L' => {
                let n = p1(params, 0, 1);
                let bot = self.scroll_bottom.min(self.rows - 1);
                if self.cur_row >= self.scroll_top && self.cur_row <= bot {
                    let blank = self.blank_cell();
                    for _ in 0..n {
                        self.grid.remove(bot);
                        self.grid.insert(self.cur_row, vec![blank; self.cols]);
                    }
                }
            }
            'M' => {
                let n = p1(params, 0, 1);
                let bot = self.scroll_bottom.min(self.rows - 1);
                if self.cur_row >= self.scroll_top && self.cur_row <= bot {
                    let blank = self.blank_cell();
                    for _ in 0..n {
                        self.grid.remove(self.cur_row);
                        self.grid.insert(bot, vec![blank; self.cols]);
                    }
                }
            }
            'P' => {
                let n = p1(params, 0, 1).min(self.cols - self.cur_col);
                let row = &mut self.grid[self.cur_row];
                row.drain(self.cur_col..self.cur_col + n);
                row.resize(self.cols, Cell::default());
            }
            '@' => {
                let n = p1(params, 0, 1).min(self.cols - self.cur_col);
                let blank = self.blank_cell();
                let row = &mut self.grid[self.cur_row];
                for _ in 0..n {
                    row.insert(self.cur_col, blank);
                }
                row.truncate(self.cols);
            }
            'X' => {
                let n = p1(params, 0, 1);
                let blank = self.blank_cell();
                let end = (self.cur_col + n).min(self.cols);
                for c in self.cur_col..end {
                    self.grid[self.cur_row][c] = blank;
                }
            }
            'S' => self.scroll_up(p1(params, 0, 1)),
            'T' => self.scroll_down(p1(params, 0, 1)),
            'r' => {
                let top = p1(params, 0, 1).saturating_sub(1);
                let bot = p1(params, 1, self.rows).saturating_sub(1).min(self.rows - 1);
                if top < bot {
                    self.scroll_top = top;
                    self.scroll_bottom = bot;
                } else {
                    self.scroll_top = 0;
                    self.scroll_bottom = self.rows - 1;
                }
                self.cur_col = 0;
                self.cur_row = 0;
            }
            'm' => self.apply_sgr(params),
            'h' if is_priv => {
                for slice in params.iter() {
                    match slice.first().copied().unwrap_or(0) {
                        7 => self.autowrap = true,
                        25 => self.cursor_visible = true,
                        2004 => self.bracketed_paste = true,
                        1049 | 1047 | 47 => self.enter_alt_screen(),
                        _ => {}
                    }
                }
            }
            'l' if is_priv => {
                for slice in params.iter() {
                    match slice.first().copied().unwrap_or(0) {
                        7 => self.autowrap = false,
                        25 => self.cursor_visible = false,
                        2004 => self.bracketed_paste = false,
                        1049 | 1047 | 47 => self.leave_alt_screen(),
                        _ => {}
                    }
                }
            }
            'n' => {
                if p0(params, 0, 0) == 6 {
                    let reply = format!("\x1b[{};{}R", self.cur_row + 1, self.cur_col + 1);
                    self.outbound.extend_from_slice(reply.as_bytes());
                }
            }
            's' => self.saved_cursor = (self.cur_col, self.cur_row),
            'u' => {
                self.cur_col = self.saved_cursor.0.min(self.cols - 1);
                self.cur_row = self.saved_cursor.1.min(self.rows - 1);
            }
            _ => {}
        }
    }
}

/// Complete VT100/xterm-256/truecolor terminal emulator used for both remote PTY and local shell tabs.
pub struct VtTerminal {
    parser: Parser,
    state: ScreenState,
}

impl VtTerminal {
    pub fn new(cols: usize, rows: usize) -> Self {
        Self {
            parser: Parser::new(),
            state: ScreenState::new(cols, rows),
        }
    }

    pub fn feed(&mut self, bytes: &[u8]) {
        self.parser.advance(&mut self.state, bytes);
    }

    pub fn take_outbound(&mut self) -> Vec<u8> {
        std::mem::take(&mut self.state.outbound)
    }

    pub fn resize(&mut self, cols: usize, rows: usize) {
        self.state.resize(cols, rows);
    }

    pub fn cols(&self) -> usize {
        self.state.cols
    }

    pub fn rows(&self) -> usize {
        self.state.rows
    }

    /// Keep the exact prefix for completion. A trailing space starts a new argument.
    pub fn current_line_text(&self) -> String {
        let row = &self.state.grid[self.state.cur_row.min(self.state.rows - 1)];
        row.iter()
            .take(self.state.cur_col.min(self.state.cols))
            .map(|c| c.ch)
            .collect()
    }

    pub fn bracketed_paste(&self) -> bool {
        self.state.bracketed_paste
    }

    /// Freeze text once on selection, so scrolling output cannot move the user's endpoints.
    pub fn copy_lines(&self, scroll_offset: usize) -> (Vec<String>, usize) {
        let state = &self.state;
        let history_len = if state.alt_grid.is_none() { state.scrollback.len() } else { 0 };
        let lines = state.scrollback.iter().take(history_len).chain(state.grid.iter())
            .map(|row| row.iter().map(|cell| cell.ch).collect::<String>().trim_end_matches(' ').to_owned())
            .collect();
        (lines, history_len.saturating_sub(scroll_offset))
    }

    /// Render a flat snapshot (with optional scrollback offset: 0 = live bottom).
    pub fn snapshot(&self, scroll_offset: usize) -> TerminalSnapshot {
        let cols = self.state.cols;
        let rows = self.state.rows;
        let sb_len = if self.state.alt_grid.is_some() {
            0
        } else {
            self.state.scrollback.len()
        };
        let offset = scroll_offset.min(sb_len);

        let total = cols * rows;
        let mut glyphs = Vec::with_capacity(total);
        let mut fg = Vec::with_capacity(total);
        let mut bg = Vec::with_capacity(total);

        for r in 0..rows {
            let line = if r < offset {
                &self.state.scrollback[sb_len - offset + r]
            } else {
                &self.state.grid[r - offset]
            };
            for c in 0..cols {
                // Scrollback rows may predate a change in column count.
                let cell = line.get(c).copied().unwrap_or_default();
                let (cell_fg, cell_bg) = if (cell.flags & FLAG_INVERSE) != 0 {
                    (cell.bg, cell.fg)
                } else {
                    (cell.fg, cell.bg)
                };
                glyphs.push(cell.ch as i32);
                fg.push(cell_fg as i32);
                bg.push(cell_bg as i32);
            }
        }

        TerminalSnapshot {
            cols,
            rows,
            cursor_col: self.state.cur_col,
            cursor_row: self.state.cur_row,
            cursor_visible: self.state.cursor_visible && offset == 0,
            scrollback_len: sb_len,
            glyphs,
            fg,
            bg,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn completion_preserves_spaces_before_the_cursor() {
        let mut vt = VtTerminal::new(32, 4);
        vt.feed(b"PS> git  status\x1b[6D");
        assert_eq!(vt.current_line_text(), "PS> git  ");
    }

    #[test]
    fn copy_includes_scrollback_and_tracks_bracketed_paste() {
        let mut vt = VtTerminal::new(16, 4);
        vt.feed("first\r\nsecond\r\nthird\r\nfourth\r\nfifth".as_bytes());
        let (lines, start) = vt.copy_lines(1);
        assert_eq!(lines, ["first", "second", "third", "fourth", "fifth"]);
        assert_eq!(start, 0);
        assert_eq!(vt.copy_lines(0).1, 1);
        assert!(!vt.bracketed_paste());
        vt.feed(b"\x1b[?2004h\x1b[?1049hALT");
        assert!(vt.bracketed_paste());
        assert_eq!(vt.copy_lines(99), (vec!["ALT".into(), "".into(), "".into(), "".into()], 0));
        vt.feed(b"\x1b[?1049l\x1b[?2004l");
        assert!(!vt.bracketed_paste());
        vt.feed(b"\x1b[?2004h\x1bc");
        assert!(!vt.bracketed_paste());
    }

    #[test]
    fn snapshot_keeps_one_cell_per_scalar_across_split_utf8() {
        let mut vt = VtTerminal::new(10, 4);
        let line = "A🚀𐐷界Z";
        for byte in line.as_bytes().chunks(1) {
            vt.feed(byte);
        }
        let s = vt.snapshot(0);
        assert_eq!(&s.glyphs[..6], &[65, 0x1F680, 0x10437, 0x754C, 90, 32]);
        assert_eq!(s.cursor_col, 5);
        assert_eq!(vt.current_line_text(), line);
    }

    #[test]
    fn snapshot_preserves_inverted_colors_and_pads_older_scrollback() {
        let mut vt = VtTerminal::new(10, 4);
        vt.feed("\x1b[31;44;7m🚀\x1b[0m\r\nB\r\nC\r\nD\r\nE".as_bytes());
        vt.resize(12, 4);
        let s = vt.snapshot(1);
        assert_eq!(s.glyphs[0], 0x1F680);
        assert_eq!(s.fg[0] as u32, ANSI_16[4]);
        assert_eq!(s.bg[0] as u32, ANSI_16[1]);
        assert_eq!(&s.glyphs[10..13], &[32, 32, 'B' as i32]);
        assert_eq!((s.glyphs.len(), s.fg.len(), s.bg.len()), (48, 48, 48));
        assert!(!s.cursor_visible);
    }

    #[test]
    fn vt_truecolor_and_alt_screen() {
        let mut vt = VtTerminal::new(40, 10);
        vt.feed(b"\x1b[38;2;126;123;184mBastion\x1b[0m\r\n");
        let s = vt.snapshot(0);
        assert_eq!(s.glyphs[0], 'B' as i32);
        assert_eq!(s.fg[0] as u32, 0xFF7E7BB8);
        assert_eq!(s.cursor_row, 1);

        vt.feed(b"\x1b[?1049hALT");
        assert_eq!(vt.snapshot(0).glyphs[0], 'A' as i32);
        vt.feed(b"\x1b[?1049l");
        assert_eq!(vt.snapshot(0).glyphs[0], 'B' as i32);
    }
}
