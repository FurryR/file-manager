use ratatui::layout::Position;
use ratatui::text::{Line, Span};
use unicode_segmentation::UnicodeSegmentation;
use unicode_width::UnicodeWidthStr;

use crate::text;
use crate::theme;

const MAX_BYTES: usize = 64 * 1024;

#[derive(Default)]
pub struct Input {
    text: String,
    cursor: usize,
}

pub struct InputView {
    pub lines: Vec<Line<'static>>,
    pub cursor: Option<Position>,
}

impl Input {
    pub fn text(&self) -> &str {
        &self.text
    }

    pub fn clear(&mut self) {
        self.text.clear();
        self.cursor = 0;
    }

    pub fn set(&mut self, value: String) {
        let mut clean = text::sanitize(&value);
        if clean.len() > MAX_BYTES {
            clean.truncate(clean.floor_char_boundary(MAX_BYTES));
        }
        self.cursor = clean.len();
        self.text = clean;
    }

    pub fn take(&mut self) -> String {
        self.cursor = 0;
        std::mem::take(&mut self.text)
    }

    pub fn insert(&mut self, value: &str) -> bool {
        let clean = text::sanitize(value);
        if clean.is_empty() {
            return true;
        }
        if self.text.len() + clean.len() > MAX_BYTES {
            return false;
        }
        self.text.insert_str(self.cursor, &clean);
        self.cursor += clean.len();
        true
    }

    pub fn backspace(&mut self) {
        if let Some((start, _)) = self.text[..self.cursor].grapheme_indices(true).next_back() {
            self.text.replace_range(start..self.cursor, "");
            self.cursor = start;
        }
    }

    pub fn delete(&mut self) {
        if let Some(grapheme) = self.text[self.cursor..].graphemes(true).next() {
            let end = self.cursor + grapheme.len();
            self.text.replace_range(self.cursor..end, "");
        }
    }

    pub fn left(&mut self) {
        if let Some((start, _)) = self.text[..self.cursor].grapheme_indices(true).next_back() {
            self.cursor = start;
        }
    }

    pub fn right(&mut self) {
        if let Some(grapheme) = self.text[self.cursor..].graphemes(true).next() {
            self.cursor += grapheme.len();
        }
    }

    pub fn home(&mut self) {
        self.cursor = self.text[..self.cursor]
            .rfind('\n')
            .map(|index| index + 1)
            .unwrap_or(0);
    }

    pub fn end(&mut self) {
        self.cursor = self.text[self.cursor..]
            .find('\n')
            .map(|index| self.cursor + index)
            .unwrap_or(self.text.len());
    }

    /// Move the caret one wrapped row up. False at the top row, where the
    /// caller switches to prompt history.
    pub fn up(&mut self, width: usize) -> bool {
        self.vertical(width, true)
    }

    /// Move the caret one wrapped row down. False at the bottom row.
    pub fn down(&mut self, width: usize) -> bool {
        self.vertical(width, false)
    }

    fn vertical(&mut self, width: usize, up: bool) -> bool {
        let rows = self.rows(width);
        // A soft wrap makes row i end where row i+1 starts: the caret at that
        // byte draws at the start of row i+1, so the last row starting at or
        // before the caret is the one the view shows.
        let row = rows
            .iter()
            .rposition(|(start, _)| *start <= self.cursor)
            .unwrap_or(0);
        let target = if up {
            match row.checked_sub(1) {
                Some(index) => index,
                None => return false,
            }
        } else if row + 1 < rows.len() {
            row + 1
        } else {
            return false;
        };
        let column = UnicodeWidthStr::width(&self.text[rows[row].0..self.cursor]);
        let (start, end) = rows[target];
        let mut position = start;
        let mut used = 0usize;
        for (offset, grapheme) in self.text[start..end].grapheme_indices(true) {
            let cell = UnicodeWidthStr::width(grapheme);
            if used + cell > column {
                break;
            }
            used += cell;
            position = start + offset + grapheme.len();
        }
        self.cursor = position;
        true
    }

    /// Wrapped rows of the input as byte ranges inside the text.
    fn rows(&self, width: usize) -> Vec<(usize, usize)> {
        let text_width = crate::markdown::block_width(width);
        let mut rows = Vec::new();
        let mut start = 0usize;
        let mut column = 0usize;
        for (index, grapheme) in self.text.grapheme_indices(true) {
            if grapheme == "\n" {
                rows.push((start, index));
                start = index + 1;
                column = 0;
                continue;
            }
            let cell = UnicodeWidthStr::width(grapheme);
            if column + cell > text_width && column > 0 {
                rows.push((start, index));
                start = index;
                column = 0;
            }
            column += cell;
        }
        rows.push((start, self.text.len()));
        rows
    }

    pub fn delete_word(&mut self) {
        if self.cursor == 0 {
            return;
        }
        let indices: Vec<(usize, &str)> = self.text[..self.cursor].grapheme_indices(true).collect();
        let mut index = indices.len();
        while index > 0 && indices[index - 1].1.chars().all(char::is_whitespace) {
            index -= 1;
        }
        while index > 0 && !indices[index - 1].1.chars().all(char::is_whitespace) {
            index -= 1;
        }
        let start = indices.get(index).map(|(offset, _)| *offset).unwrap_or(0);
        self.text.replace_range(start..self.cursor, "");
        self.cursor = start;
    }

    pub fn row_count(&self, width: usize) -> usize {
        // Keep one cell for the caret at the end of a full row.
        let text_width = crate::markdown::block_width(width);
        let mut rows = 1usize;
        let mut column = 0usize;
        for grapheme in self.text.graphemes(true) {
            if grapheme == "\n" {
                rows += 1;
                column = 0;
                continue;
            }
            let cell = UnicodeWidthStr::width(grapheme);
            if column + cell > text_width && column > 0 {
                rows += 1;
                column = 0;
            }
            column += cell;
        }
        rows
    }

    pub fn view(&self, width: usize, max_rows: usize, active: bool) -> InputView {
        let width = width.max(1);
        let text_width = crate::markdown::block_width(width);
        let mut rows: Vec<String> = Vec::new();
        let mut row = String::new();
        let mut column = 0usize;
        let mut cursor_row = 0usize;
        let mut cursor_column = 0usize;
        let mut found = false;

        for (index, grapheme) in self.text.grapheme_indices(true) {
            if grapheme == "\n" {
                if index == self.cursor {
                    cursor_row = rows.len();
                    cursor_column = column;
                    found = true;
                }
                rows.push(std::mem::take(&mut row));
                column = 0;
                continue;
            }
            let grapheme_width = UnicodeWidthStr::width(grapheme);
            if column + grapheme_width > text_width && column > 0 {
                rows.push(std::mem::take(&mut row));
                column = 0;
            }
            if index == self.cursor {
                cursor_row = rows.len();
                cursor_column = column;
                found = true;
            }
            row.push_str(grapheme);
            column += grapheme_width;
        }

        if !found {
            cursor_row = rows.len();
            cursor_column = column;
        }
        rows.push(row);

        let total_rows = rows.len();
        let visible_rows = max_rows.max(1);
        let first_row = if cursor_row >= visible_rows {
            cursor_row + 1 - visible_rows
        } else {
            0
        };
        let first_row = first_row.min(total_rows.saturating_sub(visible_rows));

        let gutter = if active {
            theme::border_focus()
        } else {
            theme::border_idle()
        };
        let mut lines = Vec::with_capacity(visible_rows);
        for index in first_row..first_row + visible_rows {
            let row = rows.get(index).cloned().unwrap_or_default();
            lines.push(Line::from(vec![
                Span::styled("┃ ", gutter),
                Span::raw(" "),
                Span::raw(row),
            ]));
        }

        let cursor = Some(Position::new(
            (3usize + cursor_column).min(width.saturating_sub(1)) as u16,
            (cursor_row - first_row) as u16,
        ));

        InputView { lines, cursor }
    }
}
