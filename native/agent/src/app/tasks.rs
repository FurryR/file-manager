use hub_client::fileagent::{agent_task_control::Action as Control, AgentTask};

use super::popup::{Popup, PopupItem, PopupKind};
use super::{Action, App};
use crate::model::{Entry, Message, TaskBlock};

impl App {
    /// Leave the input, undo stack and scroll position alone on automatic follow-ups.
    pub(crate) fn begin_resume(&mut self) -> bool {
        if !self.resume_ready || self.pending.is_some() {
            return false;
        }
        self.resume_ready = false;
        self.answer_streamed = false;
        self.pending = Some(super::Pending::new());
        true
    }

    pub(super) fn task_command(&mut self, text: &str) -> Option<Action> {
        let (command, args) = text.split_once(char::is_whitespace).unwrap_or((text, ""));
        let args = args.trim();
        if !matches!(command, "/tasks" | "/bg" | "/agent" | "/stop") {
            return None;
        }
        self.detach_prompt_browse();
        self.reset_command_menu();
        if command != "/tasks" && args.is_empty() {
            self.input.set(format!("{command} "));
            self.transcript.push(Entry::notice(match command {
                "/bg" => "Usage: /bg <shell command>",
                "/agent" => "Usage: /agent <read-only assignment>",
                _ => "Usage: /stop <task ID>",
            }));
            self.follow = true;
            self.bump();
            return Some(Action::None);
        }
        if command == "/agent" && self.model.is_empty() {
            self.push_error("Choose a model before starting a subagent.");
            return Some(Action::None);
        }
        self.input.clear();
        let id = args.trim_start_matches('#');
        Some(match command {
            "/tasks" if args.is_empty() => self.open_tasks(),
            "/tasks" => {
                self.show_task(id);
                Action::None
            }
            "/stop" => self.stop_task(id),
            _ => {
                self.follow = true;
                self.remember_prompt(text);
                Action::Task(if command == "/bg" {
                    Control::Command(args.into())
                } else {
                    Control::Prompt(args.into())
                })
            }
        })
    }

    pub(super) fn in_tasks(&self) -> bool {
        matches!(self.popup.as_ref().map(|p| &p.kind), Some(PopupKind::Tasks))
    }

    pub(super) fn open_tasks(&mut self) -> Action {
        let items: Vec<_> = self
            .transcript
            .iter()
            .rev()
            .filter_map(|entry| {
                let task = entry.task.as_ref()?;
                Some(PopupItem {
                    label: format!("#{} {}", task.id, task.status()),
                    hint: task.title.clone(),
                    group: None,
                    session: Some(task.id.clone()),
                    action: None,
                })
            })
            .collect();
        if items.is_empty() {
            self.transcript.push(Entry::notice(
                "No tasks. Use /agent <prompt> or /bg <command>.",
            ));
            self.follow = true;
            self.bump();
        } else {
            self.popup = Some(Popup {
                title: "Tasks · x stop",
                kind: PopupKind::Tasks,
                items,
                selected: 0,
                query: String::new(),
                searchable: false,
            });
        }
        Action::None
    }

    fn task_index(&self, id: &str) -> Option<usize> {
        self.transcript
            .iter()
            .rposition(|e| e.task.as_ref().is_some_and(|t| t.id == id))
    }

    pub(super) fn show_task(&mut self, id: &str) {
        if let Some(index) = self.task_index(id) {
            self.transcript[index].expanded = true;
            self.focus_card(index, true);
        } else {
            self.push_error(&format!("No task #{id}. Use /tasks."));
        }
    }

    pub(super) fn stop_task(&mut self, id: &str) -> Action {
        if self
            .task_index(id)
            .is_some_and(|i| self.transcript[i].started.is_some())
        {
            return Action::Task(Control::CancelId(id.to_owned()));
        }
        self.push_error(&format!("No running task #{id}. Use /tasks."));
        Action::None
    }

    pub(super) fn block_history_change(&mut self) -> bool {
        if self.active_tasks() == 0 {
            return false;
        }
        self.push_error("Stop running tasks in /tasks before rewriting history.");
        true
    }

    pub(super) fn update_task(&mut self, update: AgentTask) {
        let task = TaskBlock {
            id: update.task_id,
            title: update.title,
            kind: update.kind,
            delegated: update.delegated,
            state: if update.cancelled {
                "cancelled"
            } else if update.failed {
                "failed"
            } else if update.finished {
                "completed"
            } else {
                "running"
            }
            .into(),
        };
        let index = self.task_index(&task.id);
        let mut entry = Entry::task(task.clone(), update.detail);
        if !update.finished {
            if let Some(index) = index {
                if self.transcript[index].started.is_some() {
                    self.transcript[index].content = entry.content;
                }
                return;
            }
        }
        if let Some(index) = index {
            let old = &mut self.transcript[index];
            if old.started.is_none() {
                return;
            }
            entry.expanded = old.expanded;
            *old = entry.clone();
        } else {
            self.transcript.push(entry.clone());
        }
        if update.finished {
            let report = Message::report(task.clone(), entry.content.clone());
            if !self
                .history
                .iter()
                .any(|m| m.task.as_ref().is_some_and(|t| t.id == task.id))
            {
                self.history.push(report.clone());
            }
            // A prompt can be sent while a job runs. Undo must never resurrect a live job.
            for snapshot in self
                .undo
                .iter_mut()
                .chain(&mut self.redo)
                .chain(self.compact_snapshot.iter_mut())
            {
                if let Some(old) = snapshot
                    .transcript
                    .iter_mut()
                    .find(|e| e.task.as_ref().is_some_and(|t| t.id == task.id))
                {
                    *old = entry.clone();
                    snapshot.history.push(report.clone());
                }
            }
            if index.is_some_and(|i| i + 1 < self.transcript.len()) {
                self.transcript.push(Entry::notice(format!(
                    "#{} {} · {} · /tasks {}",
                    task.id,
                    task.status(),
                    task.title,
                    task.id
                )));
            }
        }
        if self.in_tasks() {
            let selected = self
                .popup
                .as_ref()
                .and_then(Popup::selected_item)
                .and_then(|i| i.session.clone());
            self.open_tasks();
            if let Some(popup) = &mut self.popup {
                popup.selected = popup
                    .items
                    .iter()
                    .position(|item| item.session == selected)
                    .unwrap_or(0);
            }
        }
    }

    // The prompt's final snapshot and a completion notification can cross in flight.
    pub(super) fn replace_history(&mut self, mut messages: Vec<Message>) {
        let seen: std::collections::HashSet<_> = messages
            .iter()
            .filter_map(|m| m.task.as_ref().map(|t| t.id.clone()))
            .collect();
        messages.extend(
            self.history
                .drain(..)
                .filter(|m| m.task.as_ref().is_some_and(|task| !seen.contains(&task.id))),
        );
        self.history = messages;
    }
}
