use std::time::{Duration, Instant};

use crossterm::event::{
    Event, KeyCode, KeyEvent, KeyEventKind, KeyModifiers, MouseButton, MouseEvent, MouseEventKind,
};

use crate::hub::SessionEntry;
use crate::input::Input;
use crate::model::{Entry, Message, Role};
use crate::model_info::{ModelCatalog, ModelInfo};

mod events;
mod popup;
mod prompt;
mod tasks;
mod view;

pub use popup::Popup;
use popup::{PopupAction, PopupKind};

pub const HELP: &str = "agent - terminal AI chat configured in the file manager

Enter: send   Shift+Enter / Ctrl+J: newline   Esc twice: stop foreground (a queued message is sent next)   Ctrl+C: cancel / exit   Ctrl+Q: exit and stop all
Enter while a request runs: hand it to the running turn, inserted after the current tool call
Left/Right/Home/End: move   Up/Down: previous/next wrapped line; at first/last line: prompt history   Ctrl+U: clear input   Ctrl+W: delete word
PageUp/PageDown, Ctrl/Shift+Up/Down, mouse wheel: scroll   click a Thought header: toggle thinking   click the scroll-to-end button: back to the newest line
Ctrl+P: commands   /models: switch model (type to search)   /effort: reasoning effort
/compact: summarize   /summary: toggle latest summary   /clear: clear   /undo: interrupt and revert
/bg <command>: start a background shell job   /agent <prompt>: start a read-only investigation
Manual job reports stay in this terminal's history. Model-delegated results can trigger an automatic reply.
Ctrl+B: move the running tool to the background   /tasks: list tasks   Enter: show output   x: stop selected
/tasks <id>: show output   /stop <id>: cancel
Tasks keep running across prompts. Leaving the conversation stops unfinished tasks.
Default approval mode: Settings → Terminal. Ask prompts for shell commands; Auto allows routine read-only commands.
YOLO approves all tool requests, including file deletion. /yolo only changes this conversation.
Cost: session total in USD. A trailing + means some requests have no price.
Approval: arrows or Tab to select, Enter to confirm, Esc to deny one call, PgUp/PgDn to inspect. Session grants match identical arguments.
/redo: restore it   /new: new conversation   /sessions: switch conversation
/yolo: toggle approval of all requests in this conversation
/help: shortcuts   /exit: exit

Configure an AI provider in the app's settings first.";

pub const COMMANDS: [(&str, &str); 16] = [
    ("/tasks", "List background tasks"),
    ("/bg", "Run a shell command in background"),
    ("/agent", "Start a read-only subagent"),
    ("/stop", "Cancel a task by ID"),
    ("/compact", "Summarize the conversation into a new context"),
    ("/summary", "Toggle latest summary"),
    ("/effort", "Switch reasoning effort"),
    ("/models", "Switch model"),
    ("/new", "Start a new conversation"),
    ("/sessions", "Switch conversation"),
    ("/undo", "Revert the last message"),
    ("/redo", "Restore the reverted message"),
    ("/clear", "Clear the conversation"),
    ("/yolo", "Toggle automatic approval"),
    ("/help", "Show keyboard shortcuts"),
    ("/exit", "Exit the agent"),
];

const SCROLL_LINES: usize = 3;
pub(super) const GENERATING_CALL: &str = "~ Generating call";
const MAX_LIVE_TOOL_BYTES: usize = 1024 * 1024;

pub enum Action {
    None,
    Quit,
    Cancel,
    /// Cancel the current run, then persist the restored history.
    CancelAndPersist(Vec<Message>),
    /// Esc stopped the run and a prompt typed during it starts the next one.
    CancelAndSubmit(String),
    Submit(String),
    Task(hub_client::fileagent::agent_task_control::Action),
    /// A prompt typed while a run is working. It goes to the agent loop right
    /// away and is spliced into the conversation at the next gap, instead of
    /// waiting for the run to finish.
    Steer(String),
    Compact,
    PersistSelection,
    PersistHistory(Vec<Message>),
    ListSessions,
    SelectSession {
        id: String,
        title: String,
    },
    NewSession,
    Approval {
        id: u64,
        allow: bool,
        remember: bool,
    },
}

/// The input block becomes this confirmation while a tool call is waiting.
pub struct ApprovalState {
    pub id: u64,
    pub task_id: String,
    pub name: String,
    pub detail: String,
    pub reason: String,
    pub selected: usize,
    pub confirm_always: bool,
    pub page: usize,
    pub pages: usize,
    pub opened: Instant,
    pub visible: bool,
}

pub const APPROVAL_BUTTONS: [&str; 3] = ["Once", "Session", "Deny"];

struct Pending {
    started: Instant,
    retry: Option<(hub_client::fileagent::AgentRetry, Instant)>,
    // Indices created by the current model attempt. Background events can interleave.
    draft: Vec<usize>,
}

impl Pending {
    fn new() -> Self {
        Self {
            started: Instant::now(),
            retry: None,
            draft: Vec::new(),
        }
    }
}

struct UndoState {
    history: Vec<Message>,
    transcript: Vec<Entry>,
    input: String,
}

pub struct App {
    provider: String,
    model: String,
    effort: String,
    models: Vec<String>,
    infos: std::collections::HashMap<String, ModelInfo>,
    context: String,
    title: String,
    transcript: Vec<Entry>,
    history: Vec<Message>,
    prompts: Vec<String>,
    prompt_index: Option<usize>,
    prompt_draft: String,
    input: Input,
    pending: Option<Pending>,
    resume_ready: bool,
    revision: u64,
    follow: bool,
    scroll: usize,
    content_height: usize,
    viewport_height: usize,
    reasoning_active: Option<usize>,
    streaming_index: Option<usize>,
    answer_streamed: bool,
    transcript_top: u16,
    transcript_height: u16,
    reasoning_headers: Vec<(usize, usize)>,
    tool_headers: Vec<(usize, usize)>,
    thinking_frame: usize,
    active_tool: Option<usize>,
    running_execution: Option<u64>,
    calling_tool: Option<usize>,
    undo: Vec<UndoState>,
    redo: Vec<UndoState>,
    compact_snapshot: Option<UndoState>,
    cwd: String,
    usage: crate::model::Usage,
    popup: Option<Popup>,
    default_approval_mode: hub_client::fileagent::AgentApprovalMode,
    /// `/yolo` is local to the current conversation, including across undo/redo.
    yolo_override: Option<bool>,
    pub approval: Option<ApprovalState>,
    /// Prompts typed while a run is working and not yet inserted by the agent.
    /// They are drawn below the newest transcript line with a grey marker.
    queued: Vec<String>,
    esc_armed: bool,
    command_selection: usize,
    command_done: bool,
    /// Terminal columns the input is wrapped at, from the last draw.
    input_width: usize,
    /// Screen rect of the "scroll to end" button while it is drawn.
    scroll_end: Option<(u16, u16, u16, u16)>,
}

fn tool_line(name: &str, detail: &str) -> String {
    let label = tool_label(name);
    let arrow = tool_arrow(name);
    if detail.is_empty() {
        format!("{arrow} {label}")
    } else {
        format!("{arrow} {label} {detail}")
    }
}

fn tool_arrow(name: &str) -> &'static str {
    match name {
        "read" | "glob" | "list_targets" => "→",
        _ => "←",
    }
}

fn tool_info(name: &str, arguments: &str) -> (String, Option<String>, Option<String>) {
    let args = serde_json::from_str::<serde_json::Value>(arguments).unwrap_or_default();
    let command = args
        .get("command")
        .and_then(|value| value.as_str())
        .map(str::to_owned);
    let detail = match name {
        "read" | "write" => args
            .get("path")
            .and_then(|value| value.as_str())
            .unwrap_or("?")
            .to_owned(),
        "glob" => args
            .get("pattern")
            .and_then(|value| value.as_str())
            .unwrap_or("?")
            .to_owned(),
        "copy" => format!(
            "{} -> {}",
            args.get("from")
                .and_then(|value| value.as_str())
                .unwrap_or("?"),
            args.get("to")
                .and_then(|value| value.as_str())
                .unwrap_or("?"),
        ),
        "exec" => command.clone().unwrap_or_default(),
        "subagent" => args
            .get("description")
            .and_then(|v| v.as_str())
            .unwrap_or("Background task")
            .to_owned(),
        "background_list" => String::new(),
        "background_output" | "background_cancel" => {
            args["task_id"].as_str().unwrap_or("?").to_owned()
        }
        "list_targets" => String::new(),
        _ => arguments.replace('\n', " ").chars().take(120).collect(),
    };
    let description = args
        .get("description")
        .and_then(|value| value.as_str())
        .map(str::trim)
        .filter(|value| !value.is_empty())
        .map(str::to_owned);
    (
        detail,
        description,
        command.filter(|_| args["background"] != true),
    )
}

fn tool_label(name: &str) -> String {
    if let Some(rest) = name.strip_prefix("mcp__") {
        let (server, tool) = rest.split_once("__").unwrap_or((rest, ""));
        if !tool.is_empty() {
            return format!("MCP {server}: {}", tool.replace('_', " "));
        }
    }
    let mut chars = name.chars();
    let Some(first) = chars.next() else {
        return String::new();
    };
    let mut label = first.to_uppercase().collect::<String>();
    label.push_str(&chars.as_str().replace('_', " "));
    label
}

fn transcript_from_history(history: &[Message]) -> Vec<Entry> {
    let mut transcript = Vec::new();
    let mut tool_entries = std::collections::HashMap::new();
    for message in history {
        match message.role.as_str() {
            "background" => {
                if let Some(task) = &message.task {
                    transcript.push(Entry::task(
                        task.clone(),
                        message.content.clone().unwrap_or_default(),
                    ));
                }
            }
            "user" => {
                if let Some(content) = message
                    .content
                    .as_deref()
                    .filter(|text| !text.trim().is_empty())
                {
                    if message.compaction_summary == Some(true) {
                        transcript.push(Entry::compaction(compaction_body(content)));
                    } else {
                        transcript.push(Entry::user(content.to_owned()));
                    }
                }
            }
            "assistant" => {
                if let Some(reasoning) = message
                    .reasoning_content
                    .as_deref()
                    .filter(|text| !text.trim().is_empty())
                {
                    transcript.push(Entry::saved_reasoning(reasoning.to_owned()));
                }
                if let Some(content) = message
                    .content
                    .as_deref()
                    .filter(|text| !text.trim().is_empty())
                {
                    transcript.push(Entry::assistant(content.to_owned()));
                }
                if let Some(calls) = &message.tool_calls {
                    for call in calls {
                        let (detail, description, command) =
                            tool_info(&call.function.name, &call.function.arguments);
                        let mut entry = match command {
                            Some(command) => Entry::exec(description, command),
                            None => Entry::tool(tool_line(&call.function.name, &detail)),
                        };
                        // Restored entries are finished, not live.
                        entry.started = None;
                        tool_entries.insert(call.id.clone(), transcript.len());
                        transcript.push(entry);
                    }
                }
            }
            "tool" => {
                let Some(id) = message.tool_call_id.as_deref() else {
                    continue;
                };
                let Some(&index) = tool_entries.get(id) else {
                    continue;
                };
                let Some(entry) = transcript.get_mut(index) else {
                    continue;
                };
                let content = message.content.as_deref().unwrap_or_default();
                let Some(tool) = entry.tool.as_mut() else {
                    continue;
                };
                let (output, failed) = saved_tool_output(content);
                tool.output.extend_from_slice(output.as_bytes());
                tool.failed = failed;
            }
            _ => {}
        }
    }
    transcript
}

fn compaction_body(content: &str) -> String {
    content
        .strip_prefix("Summary of the earlier conversation (compacted):\n")
        .unwrap_or(content)
        .to_owned()
}

/// Split the tool's formatted result (`exit_code: N\n…`) into displayable
/// output and a failure flag.
fn saved_tool_output(result: &str) -> (String, bool) {
    let Some(rest) = result.strip_prefix("exit_code: ") else {
        // An exec result without an exit header is an error (timeout, hub
        // failure, cancelled call), never a successful command.
        return (result.to_owned(), true);
    };
    let (code, body) = rest.split_once('\n').unwrap_or((rest, ""));
    let failed = code.trim().parse::<i32>().is_ok_and(|code| code != 0);
    // Drop the wire-format section labels so a restored block looks like the
    // live exec block, which only receives the raw stream bytes.
    let body = body.strip_prefix("stdout:\n").unwrap_or(body);
    let body = body.strip_prefix("stderr:\n").unwrap_or(body);
    let output = body.replace("\nstderr:\n", "\n");
    (output.trim_end().to_owned(), failed)
}

impl App {
    pub fn new(
        context: String,
        provider: String,
        model: String,
        effort: String,
        history: Vec<Message>,
        title: String,
    ) -> Self {
        let cwd = std::env::current_dir()
            .map(|path| path.display().to_string())
            .unwrap_or_else(|_| context.clone());
        let transcript = transcript_from_history(&history);
        Self {
            provider,
            model,
            effort: if effort.is_empty() {
                "high".to_owned()
            } else {
                effort
            },
            models: Vec::new(),
            infos: std::collections::HashMap::new(),
            context,
            title: if title.is_empty() {
                "New conversation".to_owned()
            } else {
                title
            },
            transcript,
            history,
            prompts: Vec::new(),
            prompt_index: None,
            prompt_draft: String::new(),
            input: Input::default(),
            pending: None,
            resume_ready: false,
            revision: 0,
            follow: true,
            scroll: 0,
            content_height: 0,
            viewport_height: 0,
            reasoning_active: None,
            streaming_index: None,
            answer_streamed: false,
            transcript_top: 0,
            transcript_height: 0,
            reasoning_headers: Vec::new(),
            tool_headers: Vec::new(),
            thinking_frame: 0,
            active_tool: None,
            running_execution: None,
            calling_tool: None,
            undo: Vec::new(),
            redo: Vec::new(),
            compact_snapshot: None,
            cwd,
            usage: Default::default(),
            popup: None,
            default_approval_mode: Default::default(),
            yolo_override: None,
            approval: None,
            queued: Vec::new(),
            esc_armed: false,
            command_selection: 0,
            command_done: false,
            input_width: 80,
            scroll_end: None,
        }
    }

    pub fn cwd(&self) -> &str {
        &self.cwd
    }

    pub fn title(&self) -> &str {
        &self.title
    }

    pub fn set_title(&mut self, title: String) {
        let title = title.trim();
        if title.is_empty() || title == self.title {
            return;
        }
        self.title = title.to_owned();
        self.bump();
    }

    pub fn context_tokens(&self) -> u64 {
        self.usage.context_tokens
    }

    pub fn effort(&self) -> &str {
        &self.effort
    }

    pub fn yolo(&self) -> bool {
        self.yolo_override
            .unwrap_or(self.default_approval_mode == hub_client::fileagent::AgentApprovalMode::Yolo)
    }

    pub fn approval_label(&self) -> &'static str {
        if self.yolo() {
            "YOLO"
        } else if self.default_approval_mode == hub_client::fileagent::AgentApprovalMode::Ask {
            "Ask"
        } else {
            "Auto"
        }
    }

    fn info(&self) -> Option<&ModelInfo> {
        self.infos.get(&self.model)
    }

    pub fn context_window(&self) -> Option<u64> {
        self.info().and_then(|info| info.context_window)
    }

    pub fn efforts(&self) -> Vec<String> {
        self.info()
            .map(|info| info.efforts.clone())
            .unwrap_or_default()
    }

    pub fn set_attachment(&mut self, attached: crate::hub::AttachResult) {
        self.usage = attached.usage;
        self.default_approval_mode = attached.default_approval_mode;
        self.bump();
    }

    pub fn queued(&self) -> &[String] {
        &self.queued
    }

    pub fn esc_armed(&self) -> bool {
        self.esc_armed
    }

    pub fn approval(&self) -> Option<&ApprovalState> {
        self.approval.as_ref()
    }

    pub fn command_active(&self) -> bool {
        let text = self.input.text();
        !self.command_done && text.starts_with('/') && !text.chars().any(char::is_whitespace)
    }

    /// Commands whose name starts with the current `/...` token.
    pub fn command_matches(&self) -> Vec<(&'static str, &'static str)> {
        let token = self.input.text();
        COMMANDS
            .iter()
            .copied()
            .filter(|(command, _)| command.starts_with(token))
            .collect()
    }

    pub fn command_selection(&self) -> usize {
        self.command_selection
    }

    fn reset_command_menu(&mut self) {
        self.command_selection = 0;
        self.command_done = false;
    }

    fn complete_command(&mut self) {
        let matches = self.command_matches();
        let Some((command, _)) = matches.get(self.command_selection) else {
            return;
        };
        self.input
            .set(if matches!(*command, "/agent" | "/bg" | "/stop") {
                format!("{command} ")
            } else {
                (*command).to_owned()
            });
        self.command_done = true;
        self.command_selection = 0;
        self.bump();
    }

    pub fn cost(&self) -> Option<String> {
        if self.usage.priced_requests == 0 {
            return None;
        }
        let cost = self.usage.cost_usd;
        let mut text = format!("${cost:.2}");
        if self.usage.priced_requests < self.usage.requests {
            text.push('+');
        }
        Some(text)
    }

    pub fn set_catalog(&mut self, catalog: ModelCatalog) {
        self.models = catalog.models;
        self.infos = catalog.info;
        if !self.models.is_empty() && !self.models.iter().any(|model| model == &self.model) {
            self.model = self.models[0].clone();
        }
        self.bump();
    }

    pub fn popup(&self) -> Option<&Popup> {
        self.popup.as_ref()
    }

    pub fn handle_event(&mut self, event: Event) -> Action {
        match event {
            Event::Key(key) => self.handle_key(key),
            Event::Mouse(mouse) => self.handle_mouse(mouse),
            Event::Paste(value) if self.approval.is_none() && self.popup.is_none() => {
                self.insert_text(&value)
            }
            _ => Action::None,
        }
    }

    fn handle_mouse(&mut self, mouse: MouseEvent) -> Action {
        if let Some(approval) = self.approval.as_mut() {
            match mouse.kind {
                MouseEventKind::ScrollUp => approval.page = approval.page.saturating_sub(1),
                MouseEventKind::ScrollDown => {
                    approval.page = (approval.page + 1).min(approval.pages - 1)
                }
                _ => {}
            }
            return Action::None;
        }
        if self.popup.is_some() || self.command_active() {
            return Action::None;
        }
        if mouse.kind == MouseEventKind::Down(MouseButton::Left) {
            if let Some((x, y, width, height)) = self.scroll_end {
                if mouse.column >= x
                    && mouse.column < x.saturating_add(width)
                    && mouse.row >= y
                    && mouse.row < y.saturating_add(height)
                {
                    self.scroll_to_end();
                    return Action::None;
                }
            }
        }
        match mouse.kind {
            MouseEventKind::ScrollUp => {
                self.scroll_lines(true, SCROLL_LINES);
                Action::None
            }
            MouseEventKind::ScrollDown => {
                self.scroll_lines(false, SCROLL_LINES);
                Action::None
            }
            MouseEventKind::Down(MouseButton::Left) => {
                self.toggle_at(mouse.row);
                Action::None
            }
            _ => Action::None,
        }
    }

    fn handle_key(&mut self, key: KeyEvent) -> Action {
        if key.kind != KeyEventKind::Press {
            return Action::None;
        }
        if key.modifiers.contains(KeyModifiers::CONTROL) && key.code == KeyCode::Char('q') {
            return Action::Quit;
        }
        if self.approval.is_some() {
            return self.handle_approval_key(key);
        }
        if self.popup.is_some() {
            return self.handle_popup_key(key);
        }
        if self.command_active() {
            match key.code {
                KeyCode::Up => {
                    let total = self.command_matches().len();
                    if total > 0 {
                        self.command_selection = self.command_selection.saturating_sub(1);
                    }
                    return Action::None;
                }
                KeyCode::Down => {
                    let total = self.command_matches().len();
                    if total > 0 {
                        self.command_selection = (self.command_selection + 1) % total;
                    }
                    return Action::None;
                }
                KeyCode::Enter => {
                    let choices = self.command_matches();
                    if choices.is_empty()
                        || choices.iter().any(|(name, _)| *name == self.input.text())
                    {
                        return self.submit();
                    }
                    // Prefix completion must never accidentally enable /yolo or clear a session.
                    self.complete_command();
                    return Action::None;
                }
                KeyCode::Tab => {
                    if !self.command_matches().is_empty() {
                        self.complete_command();
                    }
                    return Action::None;
                }
                KeyCode::Esc if self.pending.is_none() => {
                    self.command_done = true;
                    return Action::None;
                }
                KeyCode::Esc => {}
                _ => {}
            }
        }
        if self.pending.is_some() && key.code != KeyCode::Esc {
            self.esc_armed = false;
        }
        let control = key.modifiers.contains(KeyModifiers::CONTROL);
        let alt = key.modifiers.contains(KeyModifiers::ALT);
        let shift = key.modifiers.contains(KeyModifiers::SHIFT);
        match key.code {
            KeyCode::Char(c) if control => match c.to_ascii_lowercase() {
                'c' => self.interrupt(),
                'd' => Action::Quit,
                'u' => {
                    self.input.clear();
                    self.detach_prompt_browse();
                    Action::None
                }
                'w' => {
                    self.input.delete_word();
                    self.detach_prompt_browse();
                    self.reset_command_menu();
                    Action::None
                }
                'a' => {
                    self.input.home();
                    Action::None
                }
                'e' => {
                    self.input.end();
                    Action::None
                }
                'j' => self.insert_text("\n"),
                'b' => match self.running_execution {
                    Some(token) => Action::Task(
                        hub_client::fileagent::agent_task_control::Action::BackgroundExecution(
                            token,
                        ),
                    ),
                    None => Action::None,
                },
                'p' => {
                    self.open_commands();
                    Action::None
                }
                _ => Action::None,
            },
            KeyCode::Enter if control || alt || shift => self.insert_text("\n"),
            KeyCode::Enter => self.submit(),
            KeyCode::Backspace if control || alt => {
                self.input.delete_word();
                self.detach_prompt_browse();
                Action::None
            }
            KeyCode::Backspace => {
                self.input.backspace();
                self.detach_prompt_browse();
                self.reset_command_menu();
                Action::None
            }
            KeyCode::Delete => {
                self.input.delete();
                self.detach_prompt_browse();
                self.reset_command_menu();
                Action::None
            }
            KeyCode::Left => {
                self.input.left();
                Action::None
            }
            KeyCode::Right => {
                self.input.right();
                Action::None
            }
            KeyCode::Home => {
                self.input.home();
                Action::None
            }
            KeyCode::End => {
                self.input.end();
                Action::None
            }
            KeyCode::Up if control || alt || shift => {
                self.scroll_lines(true, SCROLL_LINES);
                Action::None
            }
            KeyCode::Down if control || alt || shift => {
                self.scroll_lines(false, SCROLL_LINES);
                Action::None
            }
            KeyCode::Up => {
                if !self.input.up(self.input_width) {
                    self.previous_prompt();
                }
                Action::None
            }
            KeyCode::Down => {
                if !self.input.down(self.input_width) {
                    self.next_prompt();
                }
                Action::None
            }
            KeyCode::PageUp => {
                self.scroll_page(true);
                Action::None
            }
            KeyCode::PageDown => {
                self.scroll_page(false);
                Action::None
            }
            KeyCode::Esc => {
                if self.pending.is_some() {
                    if self.esc_armed {
                        self.stop_and_continue()
                    } else {
                        // Two-step interrupt: the first Esc only arms it, so a
                        // stray keypress cannot kill a running build.
                        self.esc_armed = true;
                        self.bump();
                        Action::None
                    }
                } else {
                    Action::None
                }
            }
            KeyCode::Tab => self.insert_text("    "),
            KeyCode::Char(c) if !control && !alt => self.insert_text(&c.to_string()),
            _ => Action::None,
        }
    }

    fn handle_popup_key(&mut self, key: KeyEvent) -> Action {
        let control = key.modifiers.contains(KeyModifiers::CONTROL);
        match key.code {
            KeyCode::Char('x') if self.in_tasks() && !control => {
                let selected = self
                    .popup
                    .as_ref()
                    .and_then(Popup::selected_item)
                    .and_then(|i| i.session.clone());
                self.popup = None;
                return selected.map_or(Action::None, |id| self.stop_task(&id));
            }
            KeyCode::Esc => {
                self.popup = None;
                Action::None
            }
            KeyCode::Char('p') if control => {
                self.popup = None;
                Action::None
            }
            KeyCode::Up | KeyCode::Char('k') if !self.popup_search_active() => {
                if let Some(popup) = self.popup.as_mut() {
                    popup.move_selection(false);
                }
                Action::None
            }
            KeyCode::Down | KeyCode::Char('j') if !self.popup_search_active() => {
                if let Some(popup) = self.popup.as_mut() {
                    popup.move_selection(true);
                }
                Action::None
            }
            KeyCode::Up => {
                if let Some(popup) = self.popup.as_mut() {
                    popup.move_selection(false);
                }
                Action::None
            }
            KeyCode::Down => {
                if let Some(popup) = self.popup.as_mut() {
                    popup.move_selection(true);
                }
                Action::None
            }
            KeyCode::Backspace if self.popup_search_active() => {
                if let Some(popup) = self.popup.as_mut() {
                    popup.query.pop();
                    popup.selected = 0;
                }
                Action::None
            }
            KeyCode::Char(c) if self.popup_search_active() && !control => {
                if let Some(popup) = self.popup.as_mut() {
                    popup.query.push(c);
                    popup.selected = 0;
                }
                Action::None
            }
            KeyCode::Enter => {
                let Some(popup) = self.popup.take() else {
                    return Action::None;
                };
                let Some(item) = popup.selected_item().cloned() else {
                    return Action::None;
                };
                match popup.kind {
                    PopupKind::Tasks => {
                        if let Some(id) = item.session {
                            self.show_task(&id);
                        }
                        Action::None
                    }
                    PopupKind::Commands => match item.action {
                        Some(PopupAction::Compact) => self.begin_compact().unwrap_or(Action::None),
                        Some(PopupAction::Tasks) => self.open_tasks(),
                        Some(PopupAction::TaskInput) => {
                            self.input.set(format!("{} ", item.label));
                            self.reset_command_menu();
                            Action::None
                        }
                        Some(PopupAction::Summary) => {
                            self.toggle_summary();
                            Action::None
                        }
                        Some(PopupAction::Yolo) => self.toggle_yolo(),
                        Some(PopupAction::Models) => {
                            self.open_models();
                            Action::None
                        }
                        Some(PopupAction::Effort) => {
                            self.open_efforts();
                            Action::None
                        }
                        Some(PopupAction::Sessions) => Action::ListSessions,
                        Some(PopupAction::NewSession) if self.is_pending() => Action::None,
                        Some(PopupAction::NewSession) => Action::NewSession,
                        Some(PopupAction::Undo) => {
                            self.input.clear();
                            return self.undo();
                        }
                        Some(PopupAction::Redo) => {
                            self.input.clear();
                            return self.redo();
                        }
                        Some(PopupAction::Clear) => {
                            if self.pending.is_none() && !self.block_history_change() {
                                self.clear_conversation();
                                return Action::PersistHistory(Vec::new());
                            }
                            Action::None
                        }
                        Some(PopupAction::Help) => {
                            self.show_help();
                            Action::None
                        }
                        Some(PopupAction::Exit) => Action::Quit,
                        None => Action::None,
                    },
                    PopupKind::Models => {
                        let Some(model) = item.session else {
                            return Action::None;
                        };
                        self.model = model;
                        self.bump();
                        Action::PersistSelection
                    }
                    PopupKind::Effort => {
                        self.effort = item.label.clone();
                        self.bump();
                        Action::PersistSelection
                    }
                    PopupKind::Sessions => {
                        // Switching while a request runs would land its result
                        // and history writes on the wrong session.
                        if self.pending.is_some() {
                            return Action::None;
                        }
                        match item.session.clone() {
                            Some(id) => Action::SelectSession {
                                id,
                                title: item.label.clone(),
                            },
                            None => Action::NewSession,
                        }
                    }
                }
            }
            _ => Action::None,
        }
    }

    fn popup_search_active(&self) -> bool {
        self.popup.as_ref().is_some_and(|popup| popup.searchable)
    }

    fn handle_approval_key(&mut self, key: KeyEvent) -> Action {
        let control = key.modifiers.contains(KeyModifiers::CONTROL);
        if control && key.code == KeyCode::Char('c') {
            if let Some(id) = self
                .approval
                .as_ref()
                .map(|a| a.task_id.clone())
                .filter(|id| !id.is_empty())
            {
                self.approval = None;
                return self.stop_task(&id);
            }
            return self.interrupt();
        }
        let Some(approval) = self.approval.as_mut() else {
            return Action::None;
        };
        if !approval.visible && key.code != KeyCode::Esc {
            return Action::None;
        }
        match key.code {
            KeyCode::PageUp => approval.page = approval.page.saturating_sub(1),
            KeyCode::PageDown => approval.page = (approval.page + 1).min(approval.pages - 1),
            KeyCode::Home => approval.page = 0,
            KeyCode::End => approval.page = approval.pages - 1,
            KeyCode::Esc if approval.confirm_always => approval.confirm_always = false,
            KeyCode::Left | KeyCode::Up | KeyCode::Char('h') if !approval.confirm_always => {
                approval.selected =
                    (approval.selected + APPROVAL_BUTTONS.len() - 1) % APPROVAL_BUTTONS.len();
            }
            KeyCode::Right | KeyCode::Down | KeyCode::Tab | KeyCode::Char('l')
                if !approval.confirm_always =>
            {
                approval.selected = (approval.selected + 1) % APPROVAL_BUTTONS.len();
            }
            KeyCode::Enter if approval.selected == 1 && !approval.confirm_always && !control => {
                approval.confirm_always = true;
            }
            KeyCode::Enter | KeyCode::Esc if !control => {
                let id = approval.id;
                let allow = key.code == KeyCode::Enter && approval.selected != 2;
                let remember = allow && approval.confirm_always;
                self.approval = None;
                self.esc_armed = false;
                return Action::Approval {
                    id,
                    allow,
                    remember,
                };
            }
            _ => {}
        }
        Action::None
    }

    fn open_commands(&mut self) {
        self.popup = Some(Popup::commands());
    }

    pub(super) fn open_sessions(&mut self, sessions: &[SessionEntry], current: &str) {
        self.popup = Some(Popup::sessions(sessions, current));
    }

    pub(super) fn switch_session(&mut self, history: Vec<Message>, title: &str) {
        self.resume_ready = false;
        self.yolo_override = None;
        self.title = if title.is_empty() {
            "New conversation".to_owned()
        } else {
            title.to_owned()
        };
        // A restored conversation has no in-memory undo history. Seed one
        // snapshot per user turn so /undo works on messages that predate this
        // terminal, walking back one turn at a time.
        self.undo.clear();
        self.redo.clear();
        for index in 0..history.len() {
            if history[index].role != "user" {
                continue;
            }
            let earlier = &history[..index];
            self.push_undo(UndoState {
                history: earlier.to_vec(),
                transcript: transcript_from_history(earlier),
                input: String::new(),
            });
        }
        self.transcript = transcript_from_history(&history);
        self.history = history;
        self.queued.clear();
        self.compact_snapshot = None;
        self.approval = None;
        self.detach_prompt_browse();
        self.input.clear();
        self.reasoning_active = None;
        self.active_tool = None;
        self.running_execution = None;
        self.calling_tool = None;
        self.streaming_index = None;
        self.answer_streamed = false;
        self.esc_armed = false;
        self.follow = true;
        self.scroll = 0;
        self.bump();
    }

    fn open_approval(&mut self, request: hub_client::fileagent::AgentApprovalRequest) {
        self.popup = None;
        self.approval = Some(ApprovalState {
            id: request.approval_id,
            task_id: request.task_id,
            name: request.name,
            detail: request.detail,
            reason: request.reason,
            selected: 2,
            confirm_always: false,
            page: 0,
            pages: 1,
            opened: Instant::now(),
            visible: false,
        });
        self.bump();
    }

    pub fn active_tasks(&self) -> usize {
        self.transcript
            .iter()
            .filter(|entry| entry.task.is_some() && entry.started.is_some())
            .count()
    }

    pub fn can_background(&self) -> bool {
        self.running_execution.is_some()
    }

    pub fn backgrounded(&mut self) {
        self.finish_tool(Some("background"));
        self.esc_armed = false;
        self.bump();
    }

    fn toggle_summary(&mut self) {
        let Some(index) = self
            .transcript
            .iter()
            .rposition(|entry| entry.role == Role::Compaction)
        else {
            self.transcript
                .push(Entry::notice("No summary yet. Use /compact."));
            self.follow = true;
            self.bump();
            return;
        };
        let expand = !self.transcript[index].expanded;
        self.transcript[index].expanded = expand;
        self.focus_card(index, expand);
    }

    fn focus_card(&mut self, index: usize, expand: bool) {
        self.follow = !expand;
        if let Some((line, _)) = self
            .reasoning_headers
            .iter()
            .find(|(_, entry)| *entry == index)
        {
            self.scroll = *line;
        }
        self.bump();
    }

    fn open_models(&mut self) {
        if self.models.is_empty() {
            return;
        }
        self.popup = Some(Popup::models(&self.models, &self.infos, &self.model));
    }

    fn open_efforts(&mut self) {
        self.popup = Some(Popup::efforts(&self.efforts(), &self.effort));
    }

    fn begin_compact(&mut self) -> Option<Action> {
        if self.pending.is_some() {
            return None;
        }
        if self.model.is_empty() {
            return None;
        }
        if self.history.is_empty() {
            return None;
        }
        self.compact_snapshot = Some(UndoState {
            history: self.history.clone(),
            transcript: self.transcript.clone(),
            input: self.input.text().to_owned(),
        });
        self.pending = Some(Pending::new());
        self.follow = true;
        self.bump();
        Some(Action::Compact)
    }

    pub fn tick(&mut self) {
        // Only running entries that draw a braille frame need a new animation
        // step. Exec blocks do; plain tool/read lines do not.
        let exec_running = self
            .active_tool
            .and_then(|index| self.transcript.get(index))
            .is_some_and(|entry| entry.tool.is_some() && entry.started.is_some());
        // A pending run animates the interrupt hint in the status bar even
        // when the model is silent and no tool is drawing a spinner.
        self.thinking_frame = self.thinking_frame.wrapping_add(1);
        if self.reasoning_active.is_some() || exec_running {
            self.bump();
        }
    }

    pub fn thinking_frame(&self) -> usize {
        self.thinking_frame
    }

    fn toggle_reasoning(&mut self, index: usize) {
        if let Some(entry) = self.transcript.get_mut(index) {
            if matches!(entry.role, Role::Reasoning | Role::Task | Role::Compaction) {
                entry.expanded = !entry.expanded;
                if entry.expanded {
                    self.follow = false;
                }
                self.bump();
            }
        }
    }

    fn toggle_tool(&mut self, index: usize) {
        if let Some(entry) = self.transcript.get_mut(index) {
            if entry.role == Role::Tool && entry.tool.is_some() {
                entry.expanded = !entry.expanded;
                self.bump();
            }
        }
    }

    pub fn model(&self) -> &str {
        &self.model
    }

    pub fn provider(&self) -> &str {
        &self.provider
    }

    pub fn context(&self) -> &str {
        &self.context
    }

    pub fn transcript(&self) -> &[Entry] {
        &self.transcript
    }

    pub fn input(&self) -> &Input {
        &self.input
    }

    pub fn revision(&self) -> u64 {
        self.revision
    }

    pub fn scroll(&self) -> usize {
        self.scroll
    }

    /// True while the transcript follows the newest line.
    pub fn follow(&self) -> bool {
        self.follow
    }

    pub fn set_input_width(&mut self, width: usize) {
        self.input_width = width;
    }

    pub(crate) fn set_scroll_end(&mut self, rect: Option<(u16, u16, u16, u16)>) {
        self.scroll_end = rect;
    }

    /// Jump to the newest line and resume following the stream.
    pub(super) fn scroll_to_end(&mut self) {
        self.follow = true;
        self.scroll = self.content_height.saturating_sub(self.viewport_height);
        self.bump();
    }

    pub fn is_pending(&self) -> bool {
        self.pending.is_some()
    }

    pub fn retry(&self) -> Option<(&hub_client::fileagent::AgentRetry, u64)> {
        let (retry, started) = self.pending.as_ref()?.retry.as_ref()?;
        let remaining = u64::from(retry.delay_seconds).saturating_sub(started.elapsed().as_secs());
        Some((retry, remaining))
    }

    pub fn pending_elapsed(&self) -> Option<Duration> {
        self.pending
            .as_ref()
            .map(|pending| pending.started.elapsed())
    }

    fn bump(&mut self) {
        self.revision = self.revision.wrapping_add(1);
    }
}
