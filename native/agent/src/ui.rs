use ratatui::layout::{Alignment, Constraint, Layout, Position, Rect};
use ratatui::style::{Color, Modifier, Style};
use ratatui::text::{Line, Span};
use ratatui::widgets::{Clear, Paragraph};
use ratatui::Frame;
use unicode_width::UnicodeWidthStr;

use crate::app::{App, ApprovalState, Popup, APPROVAL_BUTTONS};
use crate::markdown::{self, fit};
use crate::{text, theme};

#[derive(Default)]
pub struct UiState {
    revision: u64,
    width: u16,
    rendered: Option<markdown::Rendered>,
    approval: Option<(u64, usize, Vec<Line<'static>>)>,
}

pub fn draw(frame: &mut Frame, app: &mut App, state: &mut UiState) {
    let outer = frame.area();
    if outer.width < 20 || outer.height < 6 {
        if let Some(approval) = app.approval.as_mut() {
            approval.visible = false;
        }
        frame.render_widget(
            Paragraph::new("Resize to 20×6").style(theme::muted()),
            outer,
        );
        return;
    }
    let pad = if outer.width < 80 { 1 } else { 2 };
    let area = Rect::new(outer.x + pad, outer.y, outer.width - 2 * pad, outer.height);
    let width = area.width as usize;
    let short = area.height < 14;
    let approving = app.approval().is_some();
    let header_rows = u16::from(area.height >= 9);
    let meta_rows = u16::from(!approving && area.height >= 8);
    let gap = u16::from(!short);
    let input_rows = if approving {
        (area.height.saturating_mul(2) / 3).clamp(4, 14)
    } else {
        let limit = (area.height / 3).min(8) as usize;
        app.input()
            .row_count(width)
            .clamp(if short { 1 } else { 2 }, limit) as u16
    };
    let [header, body, _gap, input, meta, status] = Layout::vertical([
        Constraint::Length(header_rows),
        Constraint::Fill(1),
        Constraint::Length(gap),
        Constraint::Length(input_rows),
        Constraint::Length(meta_rows),
        Constraint::Length(1),
    ])
    .areas(area);

    if header.height > 0 {
        let tasks = app.active_tasks();
        let right = if tasks > 0 && width >= 40 {
            format!("{tasks} running · /tasks")
        } else if tasks > 0 {
            format!("{tasks} running")
        } else {
            app.context().to_owned()
        };
        let style = if tasks > 0 {
            theme::tool_active()
        } else {
            theme::muted()
        };
        let title = format!("◆ {}", app.title());
        let line = columns(width, &title, theme::brand(), &right, style, width / 2);
        frame.render_widget(Paragraph::new(line), header);
    }
    draw_transcript(frame, app, state, body);
    if let Some(approval) = app.approval.as_mut() {
        draw_approval(frame, state, approval, input, status);
        return;
    }
    state.approval = None;
    let active = !app.is_pending();
    let view = app.input().view(width, input.height as usize, active);
    frame.render_widget(Paragraph::new(view.lines).style(theme::input_bg()), input);
    if meta.height > 0 {
        let (provider, model) = app
            .model()
            .split_once('/')
            .unwrap_or((app.provider(), app.model()));
        let mode = app.approval_label();
        let left = format!("┃  {mode} · {model}");
        let right = if width > 50 && !provider.is_empty() {
            format!("{provider} · {}", app.effort())
        } else {
            app.effort().to_owned()
        };
        let style = if app.yolo() {
            theme::warn()
        } else {
            theme::mode()
        };
        let line = columns(
            width - 2,
            &left,
            style,
            &right,
            theme::provider(),
            width / 2,
        );
        frame.render_widget(Paragraph::new(line).style(theme::input_bg()), meta);
    }
    draw_status(frame, app, status);
    if let Some(popup) = app.popup() {
        draw_popup(frame, popup, area);
    } else {
        if app.command_active() {
            draw_commands(frame, app, body);
        }
        if let Some(cursor) = view.cursor {
            frame.set_cursor_position(Position::new(input.x + cursor.x, input.y + cursor.y));
        }
    }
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
    let right = fit(right, right_limit.min(width.saturating_sub(3)));
    let used = right.width();
    let gap = if used > 0 { 2 } else { 0 };
    let left = fit(left, width.saturating_sub(used + gap));
    let padding = width.saturating_sub(left.width() + used);
    Line::from(vec![
        Span::styled(left, a),
        Span::raw(" ".repeat(padding)),
        Span::styled(right, b),
    ])
}

fn draw_transcript(frame: &mut Frame, app: &mut App, state: &mut UiState, area: Rect) {
    let width = area.width;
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
        let row = Rect::new(area.x, area.y + area.height.saturating_sub(1) / 2, width, 1);
        let hint = if width >= 38 {
            "Ask a question or type / for commands"
        } else {
            "Type / for help"
        };
        frame.render_widget(
            Paragraph::new(hint)
                .style(theme::muted())
                .alignment(Alignment::Center),
            row,
        );
        return;
    }
    for (i, line) in lines
        .iter()
        .skip(app.scroll())
        .take(area.height as usize)
        .enumerate()
    {
        let row = Rect::new(area.x, area.y + i as u16, area.width, 1);
        frame.buffer_mut().set_style(row, theme::text());
        frame.render_widget(line, row);
    }
}

fn draw_approval(
    frame: &mut Frame,
    state: &mut UiState,
    approval: &mut ApprovalState,
    area: Rect,
    status: Rect,
) {
    approval.visible = true;
    let width = area.width as usize;
    let inner = width - 2;
    let per_page = area.height as usize - 2;
    if !matches!(&state.approval, Some((id, w, _)) if *id == approval.id && *w == inner) {
        let mut rows = Vec::new();
        let mut fields = vec![
            (&approval.reason, theme::warn()),
            (&approval.detail, theme::text()),
        ];
        if approval.name.width() + 23 > width {
            fields.insert(0, (&approval.name, theme::tool_active()));
        }
        for (value, style) in fields {
            // Show text-direction overrides literally in untrusted tool arguments.
            let mut safe = String::new();
            for ch in value.chars() {
                match ch {
                    '\u{061c}'
                    | '\u{200e}'..='\u{200f}'
                    | '\u{202a}'..='\u{202e}'
                    | '\u{2066}'..='\u{2069}' => safe.extend(ch.escape_unicode()),
                    _ => safe.push(ch),
                }
            }
            for line in text::sanitize(&safe).split('\n') {
                rows.extend(text::wrap_segments(
                    &[(style, line.to_owned())],
                    inner,
                    false,
                ));
            }
        }
        state.approval = Some((approval.id, inner, rows));
    }
    let rows = &state.approval.as_ref().unwrap().2;
    approval.pages = rows.len().div_ceil(per_page).max(1);
    approval.page = approval.page.min(approval.pages - 1);
    let seconds = 120u64.saturating_sub(approval.opened.elapsed().as_secs());
    let timer = if approval.pages > 1 && inner < 22 {
        format!("{}/{}", approval.page + 1, approval.pages)
    } else if approval.pages > 1 {
        format!("{}/{} {seconds}s", approval.page + 1, approval.pages)
    } else {
        format!("{seconds}s")
    };
    let label = if approval.confirm_always {
        "Session".to_owned()
    } else if width < 36 {
        format!("? {}", approval.name)
    } else {
        format!("Approval · {}", approval.name)
    };
    let title = columns(
        inner,
        &label,
        theme::warn(),
        &timer,
        theme::muted(),
        (inner / 2).max(timer.width().min(inner.saturating_sub(6))),
    );
    frame.buffer_mut().set_style(area, theme::input_bg());
    frame.render_widget(title, inset_row(area, 0));
    let visible = rows
        .iter()
        .skip(approval.page * per_page)
        .take(per_page)
        .cloned()
        .collect::<Vec<_>>();
    frame.render_widget(
        Paragraph::new(visible),
        Rect::new(area.x + 1, area.y + 1, inner as u16, per_page as u16),
    );
    let buttons = if approval.confirm_always {
        Line::from(Span::styled(
            if inner >= 18 {
                "Repeat exact call?"
            } else {
                "Repeat call?"
            },
            theme::warn(),
        ))
    } else {
        let mut spans = Vec::new();
        for (index, label) in APPROVAL_BUTTONS.iter().enumerate() {
            if index > 0 {
                spans.push(Span::raw(" "));
            }
            let selected = index == approval.selected;
            let style = if selected {
                Style::new()
                    .fg(Color::Black)
                    .bg(if index == 2 {
                        theme::ERROR
                    } else {
                        theme::ACCENT
                    })
                    .add_modifier(Modifier::BOLD)
            } else {
                theme::text()
            };
            let text = if inner >= 23 {
                format!(" {label} ")
            } else if inner < 17 && index == 1 {
                "Sess.".to_owned()
            } else {
                label.to_string()
            };
            spans.push(Span::styled(text, style));
        }
        Line::from(spans)
    };
    frame.render_widget(buttons.centered(), inset_row(area, area.height - 1));
    let hint = match (approval.confirm_always, approval.pages > 1, width >= 40) {
        (true, _, _) if width < 20 => "Enter yes Esc back",
        (_, true, _) if width < 20 => "Pg↑↓ ←→ Enter Esc",
        (_, false, _) if width < 20 => "←→ Enter Esc deny",
        (true, _, _) => "Enter yes · Esc back",
        (_, true, true) => "PgUp/PgDn · ←→ · Enter · Esc deny",
        (_, true, _) => "Pg↑↓ · ←→ Enter Esc",
        (_, _, true) => "←→ · Enter · Esc deny · Ctrl+C stop",
        _ => "←→ Enter · Esc deny",
    };
    frame.render_widget(Span::styled(fit(hint, width), theme::muted()), status);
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
    let tokens = app.context_tokens();
    let mut usage = String::new();
    if tokens > 0 {
        usage = match tokens {
            1_000_000.. => format!("{:.1}M", tokens as f64 / 1_000_000.0),
            1_000.. => format!("{:.1}K", tokens as f64 / 1_000.0),
            _ => tokens.to_string(),
        };
        if let Some(window) = app.context_window().filter(|&w| w > 0) {
            usage.push_str(&format!(" {:.0}%", tokens as f64 * 100.0 / window as f64));
        }
    }
    if let Some(cost) = app.cost() {
        if usage.is_empty() {
            usage = cost;
        } else if usage.width() + 3 + cost.width() <= width * 2 / 3 {
            usage.push_str(&format!(" · {cost}"));
        }
    }
    if width >= 68 || (usage.is_empty() && !app.is_pending()) {
        if !usage.is_empty() {
            usage.push_str("  ");
        }
        usage.push_str("Ctrl+P commands");
    }
    let (left, style) = if let Some(elapsed) = app.pending_elapsed() {
        let hint = if app.esc_armed() {
            "Esc again to stop"
        } else if app.can_background() {
            if width < 21 {
                "Ctrl+B bg"
            } else if width < 31 {
                "Ctrl+B background"
            } else {
                "Ctrl+B background · Esc ×2"
            }
        } else if width < 35 {
            "Esc ×2"
        } else {
            "Esc twice to stop"
        };
        let clock = if width >= 46 {
            format!("{}s · ", elapsed.as_secs())
        } else {
            String::new()
        };
        (
            format!("{} {clock}{hint}", theme::spinner(app.thinking_frame())),
            theme::warn(),
        )
    } else {
        (app.cwd().to_owned(), theme::muted())
    };
    let limit = if app.is_pending() {
        width.saturating_sub(left.width() + 2)
    } else {
        width * 2 / 3
    };
    if app.is_pending() && usage.width() > limit {
        usage = usage.split(" · ").next().unwrap_or_default().to_owned();
    }
    frame.render_widget(
        columns(width, &left, style, &usage, theme::muted(), limit),
        area,
    );
}

fn inset_row(panel: Rect, offset: u16) -> Rect {
    Rect::new(
        panel.x + 1,
        panel.y + offset,
        panel.width.saturating_sub(2),
        1,
    )
}

fn draw_item(frame: &mut Frame, row: Rect, label: &str, hint: &str, selected: bool) {
    let style = if selected {
        theme::popup_selected()
    } else {
        theme::popup_bg()
    };
    let label_style = if selected {
        Style::new().fg(Color::White).add_modifier(Modifier::BOLD)
    } else {
        theme::text()
    };
    let width = row.width as usize - 2;
    let limit = width.saturating_sub(label.width().min(width / 2) + 2);
    let line = columns(width, label, label_style, hint, theme::muted(), limit);
    frame.buffer_mut().set_style(row, style);
    frame.render_widget(line, inset_row(row, 0));
}

fn draw_commands(frame: &mut Frame, app: &App, area: Rect) {
    let choices = app.command_matches();
    let count = choices.len().clamp(1, 8).min(area.height as usize);
    let start = app
        .command_selection()
        .saturating_sub(count.saturating_sub(1));
    let menu = Rect::new(
        area.x,
        area.bottom() - count as u16,
        area.width,
        count as u16,
    );
    frame.render_widget(Clear, menu);
    if choices.is_empty() {
        draw_item(frame, menu, "No matching command", "", false);
    }
    for (offset, (label, hint)) in choices.iter().skip(start).take(count).enumerate() {
        let row = Rect::new(menu.x, menu.y + offset as u16, menu.width, 1);
        draw_item(
            frame,
            row,
            label,
            hint,
            start + offset == app.command_selection(),
        );
    }
}

fn draw_popup(frame: &mut Frame, popup: &Popup, area: Rect) {
    let visible = popup.visible();
    let selected = visible.get(popup.selected).copied();
    let width = area.width.min(78);
    let chrome = 1 + u16::from(popup.searchable);
    let count = visible
        .len()
        .max(1)
        .min((area.height - chrome).min(16) as usize);
    let height = chrome + count as u16;
    let panel = Rect::new(
        area.x + (area.width - width) / 2,
        area.y + (area.height - height) / 2,
        width,
        height,
    );
    let full = frame.area();
    frame
        .buffer_mut()
        .set_style(full, Style::new().add_modifier(Modifier::DIM));
    frame.render_widget(Clear, panel);
    frame.buffer_mut().set_style(panel, theme::popup_bg());
    let row = |offset| Rect::new(panel.x, panel.y + offset, width, 1);
    let inner = width as usize - 2;
    let progress = format!(
        "{}/{}",
        if selected.is_some() {
            popup.selected + 1
        } else {
            0
        },
        visible.len()
    );
    frame.render_widget(
        columns(
            inner,
            popup.title,
            theme::brand(),
            &progress,
            theme::muted(),
            inner / 2,
        ),
        inset_row(panel, 0),
    );
    if popup.searchable {
        let text = if popup.query.is_empty() {
            "Type to search".to_owned()
        } else {
            format!("/{}", popup.query)
        };
        frame.render_widget(
            Span::styled(fit(&text, inner), theme::accent()),
            inset_row(panel, 1),
        );
    }
    if visible.is_empty() {
        draw_item(frame, row(chrome), "No matches", "", false);
    }
    let start = popup
        .selected
        .saturating_sub(count / 2)
        .min(visible.len().saturating_sub(count));
    for (offset, &index) in visible.iter().skip(start).take(count).enumerate() {
        let item = &popup.items[index];
        let hint = match item.group.as_deref() {
            Some(group) if item.hint.is_empty() => group.to_owned(),
            Some(group) => format!("{group} · {}", item.hint),
            None => item.hint.clone(),
        };
        draw_item(
            frame,
            row(chrome + offset as u16),
            &item.label,
            &hint,
            Some(index) == selected,
        );
    }
}
