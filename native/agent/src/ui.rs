use ratatui::layout::{Alignment, Constraint, Layout, Position, Rect};
use ratatui::style::{Color, Modifier, Style};
use ratatui::text::{Line, Span};
use ratatui::widgets::{Clear, Paragraph};
use ratatui::Frame;
use unicode_width::UnicodeWidthStr;

use crate::app::{App, ApprovalState, Popup};
use crate::input::InputView;
use crate::markdown;
use crate::text;
use crate::theme;

const MIN_INPUT_TEXT_ROWS: u16 = 3;
const MAX_INPUT_TEXT_ROWS: u16 = 8;
const INPUT_TOP_PADDING: u16 = 1;
const APPROVAL_ROWS: u16 = 5;
const POPUP_PAD_X: u16 = 4;
const POPUP_PAD_Y: u16 = 2;
const COMMAND_PAD_X: u16 = 3;
const COMMAND_PAD_Y: u16 = 1;
const COMMAND_MAX_ROWS: u16 = 8;

#[derive(Default)]
pub struct UiState {
    revision: u64,
    width: u16,
    rendered: Option<markdown::Rendered>,
}

pub fn draw(frame: &mut Frame, app: &mut App, state: &mut UiState) {
    let outer = frame.area();
    let area = Rect::new(
        outer.x.saturating_add(2),
        outer.y,
        outer.width.saturating_sub(4),
        outer.height.saturating_sub(1),
    );
    if area.width < 24 || area.height < 10 {
        if let Some(approval) = app.approval.as_mut() {
            approval.visible = false;
        }
        app.set_scroll_end(None);
        frame.render_widget(
            Paragraph::new("Terminal too small; resize to continue.")
                .style(theme::muted())
                .alignment(Alignment::Center),
            area,
        );
        return;
    }

    let input_width = area.width as usize;
    app.set_input_width(input_width);
    let active = !app.is_pending();
    let max_text_rows = area
        .height
        .saturating_sub(10)
        .clamp(MIN_INPUT_TEXT_ROWS, MAX_INPUT_TEXT_ROWS);
    let needed = app.input().row_count(input_width).max(1) as u16;
    let text_rows = needed.clamp(MIN_INPUT_TEXT_ROWS, max_text_rows);
    let input_rows = if app.approval().is_some() {
        APPROVAL_ROWS
    } else {
        text_rows + INPUT_TOP_PADDING
    };

    let [header, body, gap, input_area, meta_area, border_area, status_area] = Layout::vertical([
        Constraint::Length(1),
        Constraint::Fill(1),
        Constraint::Length(1),
        Constraint::Length(input_rows),
        Constraint::Length(1),
        Constraint::Length(1),
        Constraint::Length(1),
    ])
    .areas(area);

    draw_header(frame, app, header);
    draw_transcript(frame, app, state, body);
    if let Some(approval) = app.approval.as_mut() {
        draw_approval(frame, approval, input_area, active);
    } else {
        let view = app.input().view(input_width, text_rows as usize, active);
        draw_input(frame, view, input_area, active);
        draw_command_overlay(frame, app, input_area, area);
    }
    draw_meta(frame, app, meta_area, active);
    draw_scroll_end(frame, app, gap);
    draw_status(frame, app, status_area);
    draw_border(frame, border_area, active);
    if let Some(popup) = app.popup() {
        draw_popup(frame, popup, area);
    }
}

fn draw_header(frame: &mut Frame, app: &App, area: Rect) {
    let width = area.width as usize;
    let tasks = app.active_tasks();
    let time = Span::styled("  ·  ", theme::muted());
    let title = Span::styled(one_line(app.title()), theme::brand());
    let context = Span::styled(one_line(app.context()), theme::muted());
    if tasks > 0 && width >= 30 {
        let left = format!("◆ {}  ·  {}", one_line(app.title()), one_line(app.context()));
        let right = if width >= 50 {
            format!("{tasks} running · /tasks")
        } else {
            format!("{tasks} running")
        };
        let line = columns(width, &left, theme::brand(), &right, theme::tool_active(), width / 2);
        frame.render_widget(Paragraph::new(line), area);
        return;
    }
    let line = Line::from(vec![
        Span::styled("◆ ", theme::brand()),
        title,
        time,
        context,
    ]);
    frame.render_widget(Paragraph::new(line), area);
}

/// Budget in terminal cells and reserve a real gap even when both labels overflow.
fn columns(
    width: usize,
    left: &str,
    a: Style,
    right: &str,
    b: Style,
    right_limit: usize,
) -> Line<'static> {
    let right = markdown::fit(right, right_limit.min(width.saturating_sub(3)));
    let used = UnicodeWidthStr::width(right.as_str());
    let gap = if used > 0 { 2 } else { 0 };
    let left = markdown::fit(left, width.saturating_sub(used + gap));
    let padding = width.saturating_sub(
        UnicodeWidthStr::width(left.as_str()) + used,
    );
    Line::from(vec![
        Span::styled(left, a),
        Span::raw(" ".repeat(padding)),
        Span::styled(right, b),
    ])
}

fn draw_transcript(
    frame: &mut Frame,
    app: &mut App,
    state: &mut UiState,
    area: Rect,
) {
    let width = area.width.max(1);
    if state.revision != app.revision() || state.width != width || state.rendered.is_none() {
        let mut rendered = markdown::render(app.transcript(), width as usize, app.thinking_frame());
        rendered
            .lines
            .extend(markdown::queued(app.queued(), width as usize));
        if let Some((retry, _)) = app.retry() {
            markdown::render_retry(&mut rendered.lines, &retry.reason, width as usize);
        }
        app.set_transcript_map(
            std::mem::take(&mut rendered.reasoning_headers),
            std::mem::take(&mut rendered.tool_headers),
        );
        state.rendered = Some(rendered);
        state.revision = app.revision();
        state.width = width;
    }

    app.set_viewport(area.y, area.height);
    let lines = &state.rendered.as_ref().expect("rendered transcript").lines;
    app.sync_view(lines.len(), area.height as usize);

    if lines.is_empty() {
        if area.height > 0 {
            let centered = Rect {
                x: area.x,
                y: area.y + area.height.saturating_sub(1) / 2,
                width: area.width,
                height: 1,
            };
            frame.render_widget(
                Paragraph::new("Ask a question or type / for commands")
                    .style(theme::muted())
                    .alignment(Alignment::Center),
                centered,
            );
        }
        return;
    }

    let start = app.scroll().min(lines.len());
    let end = (start + area.height as usize).min(lines.len());
    let visible = lines[start..end].to_vec();
    frame.render_widget(Paragraph::new(visible).style(theme::text()), area);
}

fn draw_input(frame: &mut Frame, view: InputView, area: Rect, active: bool) {
    let InputView { lines, cursor, .. } = view;
    let gutter = if active {
        theme::border_focus()
    } else {
        theme::border_idle()
    };
    let mut lines = lines;
    for _ in 0..INPUT_TOP_PADDING {
        lines.insert(
            0,
            Line::from(vec![Span::styled("┃ ", gutter), Span::raw(" ")]),
        );
    }
    frame.render_widget(Paragraph::new(lines).style(theme::input_bg()), area);
    if let Some(cursor) = cursor {
        frame.set_cursor_position(Position::new(
            area.x + cursor.x,
            area.y + INPUT_TOP_PADDING + cursor.y,
        ));
    }
}

fn draw_approval(frame: &mut Frame, approval: &mut ApprovalState, area: Rect, active: bool) {
    approval.visible = true;
    let gutter = if active {
        theme::border_focus()
    } else {
        theme::border_idle()
    };
    frame.buffer_mut().set_style(area, theme::input_bg());
    let width = area.width as usize;
    let inner = width.saturating_sub(3).max(1);
    let title = if approval.confirm_always {
        format!("Session {}", approval.name)
    } else {
        format!("Approve {}", approval.name)
    };
    let title_width = UnicodeWidthStr::width(title.as_str());
    let detail = if approval.detail.is_empty() {
        approval.reason.clone()
    } else {
        approval.detail.clone()
    };
    let mut rows = vec![approval_line(
        gutter,
        vec![
            Span::styled(title, theme::tool_active()),
            Span::styled("  ", theme::muted()),
            Span::styled(
                markdown::fit(&detail, inner.saturating_sub(title_width + 2)),
                theme::text(),
            ),
        ],
        width,
    )];
    if approval.confirm_always {
        rows.push(approval_line(
            gutter,
            vec![Span::styled(
                "Allow this access every time?",
                theme::warn(),
            )],
            width,
        ));
    } else if !approval.reason.is_empty() && approval.detail != approval.reason {
        rows.push(approval_line(
            gutter,
            vec![Span::styled(
                markdown::fit(&approval.reason, inner),
                theme::muted(),
            )],
            width,
        ));
    } else {
        rows.push(approval_line(gutter, Vec::new(), width));
    }
    rows.push(approval_line(gutter, Vec::new(), width));
    rows.push(approval_line(gutter, Vec::new(), width));
    rows.push(approval_line(
        gutter,
        if approval.confirm_always {
            vec![
                Span::styled("Enter", theme::tool_active()),
                Span::styled(" confirm   ", theme::muted()),
                Span::styled("Esc", theme::tool_active()),
                Span::styled(" back", theme::muted()),
            ]
        } else {
            vec![
                Span::styled("Enter", theme::tool_active()),
                Span::styled(" select   ", theme::muted()),
                Span::styled("Esc", theme::tool_active()),
                Span::styled(" deny and stop", theme::muted()),
            ]
        },
        width,
    ));
    frame.render_widget(Paragraph::new(rows).style(theme::input_bg()), area);

    if !approval.confirm_always {
        let mut spans = vec![Span::styled("  ", theme::input_bg())];
        for (index, label) in crate::app::APPROVAL_BUTTONS.iter().enumerate() {
            let selected = index == approval.selected;
            let style = if selected {
                Style::new()
                    .fg(Color::Black)
                    .bg(if index == 2 { theme::ERROR } else { theme::ACCENT })
                    .add_modifier(Modifier::BOLD)
            } else {
                theme::muted().bg(theme::INPUT_BG)
            };
            spans.push(Span::styled(format!(" {label} "), style));
            spans.push(Span::styled(" ", theme::input_bg()));
        }
        frame.render_widget(
            Paragraph::new(Line::from(spans)),
            Rect {
                x: area.x,
                y: area.y + 3,
                width: area.width,
                height: 1,
            },
        );
    }
}

fn approval_line(gutter: Style, mut spans: Vec<Span<'static>>, width: usize) -> Line<'static> {
    let mut line = vec![Span::styled("┃ ", gutter), Span::styled(" ", theme::input_bg())];
    line.append(&mut spans);
    let used: usize = line
        .iter()
        .map(|span| UnicodeWidthStr::width(span.content.as_ref()))
        .sum();
    if used < width {
        line.push(Span::styled(" ".repeat(width - used), theme::input_bg()));
    }
    Line::from(line).style(theme::input_bg())
}

fn draw_meta(frame: &mut Frame, app: &App, area: Rect, active: bool) {
    let gutter = if active {
        theme::border_focus()
    } else {
        theme::border_idle()
    };
    let (model, provider) = model_parts(app.model(), app.provider());
    let mut spans = vec![
        Span::styled("┃ ", gutter),
        Span::raw(" "),
        Span::styled(
            app.approval_label(),
            if app.yolo() { theme::warn() } else { theme::mode() },
        ),
        Span::styled(" · ", theme::muted()),
        Span::styled(text::sanitize(&model), theme::text()),
    ];
    if let Some(provider) = provider {
        spans.push(Span::styled(format!(" {provider}"), theme::provider()));
    }
    spans.push(Span::styled(" · ", theme::muted()));
    spans.push(Span::styled(app.effort().to_owned(), theme::accent()));
    frame.render_widget(
        Paragraph::new(Line::from(spans)).style(theme::input_bg()),
        area,
    );
}

fn draw_status(frame: &mut Frame, app: &App, area: Rect) {
    let width = area.width as usize;
    if let Some((retry, remaining)) = app.retry() {
        let count = format!("{}/{}", retry.attempt, retry.limit);
        let left = match (width >= 32, remaining) {
            (true, 0) => format!("Retrying {count}…"),
            (true, _) => format!("Retry {count} in {remaining}s"),
            (false, 0) => format!("Retry {count}"),
            (false, _) => format!("{count} {remaining}s"),
        };
        let hint = match (app.esc_armed(), width) {
            (true, 0..=19) => "Esc ×1",
            (true, _) => "Esc again",
            _ => "Esc ×2",
        };
        frame.render_widget(
            columns(
                width,
                &left,
                theme::warn(),
                hint,
                theme::muted(),
                hint.width(),
            ),
            area,
        );
        return;
    }
    let muted = theme::muted();
    let mut right = Vec::new();
    let tokens = app.context_tokens();
    if tokens > 0 {
        let mut text = format_tokens(tokens);
        if let Some(window) = app.context_window().filter(|window| *window > 0) {
            let percent = (tokens as f64 / window as f64 * 100.0).round();
            if percent < 1.0 {
                text.push_str(" (<1%)");
            } else {
                text.push_str(&format!(" ({percent:.0}%)"));
            }
        }
        right.push(Span::styled(text, muted));
        if let Some(cost) = app.cost() {
            right.push(Span::styled(" · ", muted));
            right.push(Span::styled(cost, muted));
        }
    }
    if width >= 68 || (right.is_empty() && !app.is_pending()) {
        if !right.is_empty() {
            right.push(Span::styled("  ", muted));
        }
        right.push(Span::styled("ctrl+p", Style::new().fg(Color::White)));
        right.push(Span::styled(" commands", muted));
    }

    let right_width: usize = right
        .iter()
        .map(|span| UnicodeWidthStr::width(span.content.as_ref()))
        .sum();
    let gap = usize::from(right_width > 0);
    let left_width = width.saturating_sub(right_width + gap);
    let interrupt = app.pending_elapsed().map(|elapsed| {
        let hint = if app.esc_armed() {
            if width < 30 {
                " esc again"
            } else {
                " esc again to interrupt"
            }
        } else if app.can_background() {
            if width < 34 {
                " ctrl+b bg · esc"
            } else {
                " ctrl+b background · esc interrupt"
            }
        } else if width < 24 {
            " esc interrupt"
        } else {
            " esc interrupt"
        };
        let spinner = format!(" {}", theme::spinner((elapsed.as_millis() / 100) as usize));
        (spinner, hint)
    });
    let reserved = interrupt
        .as_ref()
        .map(|(spinner, hint)| UnicodeWidthStr::width(spinner.as_str()) + hint.len())
        .unwrap_or(0);
    // While a request runs the interrupt hint owns the left side: the path
    // would only crowd it out (and change width as the spinner animates).
    let path = if interrupt.is_some() {
        String::new()
    } else if left_width > reserved {
        markdown::fit(app.cwd(), left_width - reserved)
    } else {
        String::new()
    };
    let mut spans = Vec::with_capacity(right.len() + 6);
    let mut used = 0;
    if !path.is_empty() {
        used += UnicodeWidthStr::width(path.as_str());
        spans.push(Span::styled(path, muted));
    }
    if let Some((spinner, hint)) = interrupt {
        used += UnicodeWidthStr::width(spinner.as_str()) + hint.len();
        spans.push(Span::styled(spinner, theme::warn()));
        spans.push(Span::styled(
            hint,
            if app.esc_armed() {
                theme::error()
            } else {
                theme::muted()
            },
        ));
    }
    let padding = width.saturating_sub(used + right_width);
    if padding > 0 {
        spans.push(Span::raw(" ".repeat(padding)));
    }
    spans.extend(right);
    frame.render_widget(
        Paragraph::new(Line::from(spans)).style(Style::new().bg(Color::Reset)),
        area,
    );
}

/// While the transcript is scrolled up, a "scroll to end" button sits at the
/// right edge of the row above the input block; clicking it resumes following.
fn draw_scroll_end(frame: &mut Frame, app: &mut App, area: Rect) {
    let label = " ↓ scroll to end ";
    let width = UnicodeWidthStr::width(label).min(area.width as usize) as u16;
    let blocked = app.approval().is_some() || app.command_active() || app.popup().is_some();
    if app.follow() || blocked || area.height == 0 || width == 0 || area.width < 18 {
        app.set_scroll_end(None);
        return;
    }
    let rect = Rect {
        x: area.x + area.width.saturating_sub(width),
        y: area.y,
        width,
        height: 1,
    };
    let style = Style::new()
        .fg(theme::ACCENT)
        .bg(theme::POPUP_BG)
        .add_modifier(Modifier::BOLD);
    frame.render_widget(Paragraph::new(Span::styled(label, style)), rect);
    app.set_scroll_end(Some((rect.x, rect.y, rect.width, rect.height)));
}

fn draw_command_overlay(frame: &mut Frame, app: &App, input_area: Rect, area: Rect) {
    if !app.command_active() {
        return;
    }
    let matches = app.command_matches();
    // The completion bar is a continuation of the input block: same left edge,
    // same width.
    let width = input_area.width;
    let space_above = input_area.y.saturating_sub(area.y);
    let height = (matches.len().max(1) as u16 + COMMAND_PAD_Y * 2)
        .min(space_above.max(1))
        .min(COMMAND_MAX_ROWS + COMMAND_PAD_Y * 2);
    let content_rows = height.saturating_sub(COMMAND_PAD_Y * 2).max(1);
    let pad_y = COMMAND_PAD_Y.min(height.saturating_sub(content_rows) / 2);
    let box_area = Rect {
        x: input_area.x,
        y: input_area.y.saturating_sub(height),
        width,
        height,
    };
    frame.render_widget(Clear, box_area);
    frame.buffer_mut().set_style(box_area, theme::popup_bg());
    let inner_x = box_area.x + COMMAND_PAD_X;
    let inner_width = box_area.width.saturating_sub(COMMAND_PAD_X * 2);
    if matches.is_empty() {
        frame.render_widget(
            Paragraph::new(Span::styled("no matching command", theme::muted())),
            Rect {
                x: inner_x,
                y: box_area.y + pad_y,
                width: inner_width,
                height: 1,
            },
        );
        return;
    }
    let rows = content_rows as usize;
    let start = app
        .command_selection()
        .saturating_sub(rows.saturating_sub(1));
    for (offset, (command, hint)) in matches.iter().skip(start).take(rows).enumerate() {
        let index = start + offset;
        let selected = index == app.command_selection();
        let y = box_area.y + pad_y + offset as u16;
        frame.buffer_mut().set_style(
            Rect {
                x: box_area.x,
                y,
                width: box_area.width,
                height: 1,
            },
            if selected {
                theme::popup_selected()
            } else {
                theme::popup_bg()
            },
        );
        let style = if selected {
            Style::new().fg(Color::White).add_modifier(Modifier::BOLD)
        } else {
            theme::text()
        };
        let used = UnicodeWidthStr::width(*command) + UnicodeWidthStr::width(*hint);
        let gap = (inner_width as usize).saturating_sub(used);
        let gap = if gap > 1 { gap } else { 2 };
        let mut spans = vec![Span::styled((*command).to_owned(), style)];
        spans.push(Span::raw(" ".repeat(gap)));
        spans.push(Span::styled((*hint).to_owned(), theme::muted()));
        frame.render_widget(
            Paragraph::new(Line::from(spans)),
            Rect {
                x: inner_x,
                y,
                width: inner_width,
                height: 1,
            },
        );
    }
}

fn format_tokens(tokens: u64) -> String {
    if tokens >= 1_000_000 {
        format!("{:.1}M", tokens as f64 / 1_000_000.0)
    } else if tokens >= 1_000 {
        format!("{:.1}K", tokens as f64 / 1_000.0)
    } else {
        tokens.to_string()
    }
}

enum PopupRow {
    Blank,
    Group(String),
    Item(usize),
}

fn draw_popup(frame: &mut Frame, popup: &Popup, area: Rect) {
    let full = frame.area();
    frame
        .buffer_mut()
        .set_style(full, Style::new().add_modifier(Modifier::DIM));

    let visible = popup.visible();
    let selected_item = visible.get(popup.selected).copied();
    let mut rows: Vec<PopupRow> = Vec::new();
    let mut seen = None;
    for index in &visible {
        let Some(item) = popup.items.get(*index) else {
            continue;
        };
        if item.group.is_some() && item.group != seen {
            seen = item.group.clone();
            if !rows.is_empty() {
                rows.push(PopupRow::Blank);
            }
            rows.push(PopupRow::Group(item.group.clone().unwrap_or_default()));
        }
        rows.push(PopupRow::Item(*index));
    }
    let natural = popup
        .items
        .iter()
        .map(|item| {
            let label = UnicodeWidthStr::width(text::sanitize(&item.label).as_str());
            let hint = UnicodeWidthStr::width(item.hint.as_str());
            let group = item
                .group
                .as_deref()
                .map(UnicodeWidthStr::width)
                .unwrap_or(0);
            (label + if hint > 0 { hint + 2 } else { 0 }).max(group)
        })
        .max()
        .unwrap_or(0)
        .max(UnicodeWidthStr::width(popup.title));
    let width = ((natural as u16).saturating_add(POPUP_PAD_X * 2))
        .clamp(34, 84)
        .min(area.width.saturating_sub(4));
    let chrome = POPUP_PAD_Y * 2 + 2 + u16::from(popup.searchable);
    let content_rows = (rows.len() as u16)
        .min(area.height.saturating_sub(chrome))
        .max(1);
    let height = content_rows + chrome;
    let box_area = Rect {
        x: area.x + area.width.saturating_sub(width) / 2,
        y: area.y + area.height.saturating_sub(height) / 2,
        width,
        height,
    };
    frame.render_widget(Clear, box_area);
    frame.buffer_mut().set_style(box_area, theme::popup_bg());

    let inner_x = box_area.x + POPUP_PAD_X;
    let inner_width = box_area.width.saturating_sub(POPUP_PAD_X * 2);
    let title_y = box_area.y + POPUP_PAD_Y;
    frame.render_widget(
        Paragraph::new(Span::styled(popup.title, theme::muted())),
        Rect {
            x: inner_x,
            y: title_y,
            width: inner_width,
            height: 1,
        },
    );
    if popup.searchable {
        let text = if popup.query.is_empty() {
            Span::styled("Type to search", theme::muted())
        } else {
            Span::styled(format!("Search: {}", popup.query), theme::text())
        };
        frame.render_widget(
            Paragraph::new(text),
            Rect {
                x: inner_x,
                y: title_y + 1,
                width: inner_width,
                height: 1,
            },
        );
    }

    // One blank row separates the title/search from the list.
    let list_y = title_y + 2 + u16::from(popup.searchable);
    let visible_target = content_rows as usize;
    let selected_row = rows
        .iter()
        .position(|row| matches!(row, PopupRow::Item(index) if Some(*index) == selected_item))
        .unwrap_or(0);
    let start = selected_row.saturating_sub(visible_target.saturating_sub(1));
    for (offset, row) in rows.iter().skip(start).take(visible_target).enumerate() {
        let y = list_y + offset as u16;
        match row {
            PopupRow::Blank => {}
            PopupRow::Group(group) => {
                frame.render_widget(
                    Paragraph::new(Span::styled(
                        group.clone(),
                        Style::new()
                            .fg(theme::PROVIDER)
                            .add_modifier(Modifier::BOLD),
                    )),
                    Rect {
                        x: inner_x,
                        y,
                        width: inner_width,
                        height: 1,
                    },
                );
            }
            PopupRow::Item(index) => {
                let Some(item) = popup.items.get(*index) else {
                    continue;
                };
                let selected = Some(*index) == selected_item;
                frame.buffer_mut().set_style(
                    Rect {
                        x: box_area.x,
                        y,
                        width: box_area.width,
                        height: 1,
                    },
                    if selected {
                        theme::popup_selected()
                    } else {
                        theme::popup_bg()
                    },
                );
                let label = text::sanitize(&item.label);
                let label_style = if selected {
                    Style::new().fg(Color::White).add_modifier(Modifier::BOLD)
                } else {
                    theme::text()
                };
                let hint_style = if selected {
                    Style::new().fg(Color::White).add_modifier(Modifier::DIM)
                } else {
                    theme::provider()
                };
                let mut spans = vec![Span::styled(label.clone(), label_style)];
                if !item.hint.is_empty() {
                    let used = UnicodeWidthStr::width(label.as_str());
                    let hint = UnicodeWidthStr::width(item.hint.as_str());
                    let gap = (inner_width as usize).saturating_sub(used + hint);
                    if gap > 0 {
                        spans.push(Span::raw(" ".repeat(gap)));
                    }
                    spans.push(Span::styled(item.hint.clone(), hint_style));
                }
                frame.render_widget(
                    Paragraph::new(Line::from(spans)),
                    Rect {
                        x: inner_x,
                        y,
                        width: inner_width,
                        height: 1,
                    },
                );
            }
        }
    }
}

fn draw_border(frame: &mut Frame, area: Rect, active: bool) {
    let gutter = if active { theme::ACCENT } else { theme::BORDER };
    let width = area.width as usize;
    let line = Line::from(vec![
        Span::styled("╹", Style::new().fg(gutter)),
        Span::styled(
            "▀".repeat(width.saturating_sub(1)),
            Style::new().fg(theme::INPUT_BG),
        ),
    ]);
    frame.render_widget(
        Paragraph::new(line).style(Style::new().bg(Color::Reset)),
        area,
    );
}

fn model_parts(model: &str, provider: &str) -> (String, Option<String>) {
    let (name, derived) = match model.split_once('/') {
        Some((prefix, name)) => (name, Some(prefix.to_owned())),
        None => (model, None),
    };
    let label = derived.or_else(|| (!provider.is_empty()).then(|| provider.to_owned()));
    (display_model(name), label)
}

fn display_model(model: &str) -> String {
    model
        .split(|c| c == '-' || c == '_')
        .filter(|part| !part.is_empty())
        .map(|part| {
            if part.eq_ignore_ascii_case("deepseek") {
                "DeepSeek".to_owned()
            } else if part.eq_ignore_ascii_case("gpt") {
                "GPT".to_owned()
            } else {
                let mut chars = part.chars();
                let Some(first) = chars.next() else {
                    return String::new();
                };
                let mut word = first.to_uppercase().collect::<String>();
                word.push_str(chars.as_str());
                word
            }
        })
        .collect::<Vec<_>>()
        .join(" ")
}

fn one_line(value: &str) -> String {
    text::sanitize(value).replace('\n', " ")
}
