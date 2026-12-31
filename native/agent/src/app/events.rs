use std::time::Instant;

use crate::model::{AgentEvent, Entry, Message, WriteBlock};

use super::{tool_line, Action, App, GENERATING_CALL, MAX_LIVE_TOOL_BYTES};

impl App {
    pub fn complete_success(&mut self, messages: Vec<Message>, answer: String) {
        if self.pending.take().is_none() {
            return;
        }
        self.finish_reasoning();
        self.finish_tool(None);
        self.finish_calling(None);
        self.streaming_index = None;
        self.replace_history(messages);
        if !self.answer_streamed && !answer.is_empty() {
            self.transcript.push(Entry::assistant(answer));
        }
        self.drop_unsent_queue();
        self.esc_armed = false;
        self.bump();
    }

    pub fn complete_compact(
        &mut self,
        messages: Vec<Message>,
        summary: String,
        usage: Option<crate::model::Usage>,
    ) {
        if self.pending.take().is_none() {
            return;
        }
        self.finish_reasoning();
        self.finish_tool(None);
        self.finish_calling(None);
        self.streaming_index = None;
        self.replace_history(messages);
        if let Some(usage) = usage.filter(|u| u.requests >= self.usage.requests) {
            self.usage = usage;
        }
        if let Some(snapshot) = self.compact_snapshot.take() {
            self.push_undo(snapshot);
        }
        self.redo.clear();
        // The old conversation stays visible; the divider starts the part the
        // provider will actually receive next time.
        self.transcript.push(Entry::compaction(summary));
        self.drop_unsent_queue();
        self.esc_armed = false;
        self.follow = true;
        self.bump();
    }

    pub(super) fn drop_unsent_queue(&mut self) {
        if !self.queued.is_empty() {
            let count = self.queued.len();
            self.queued.clear();
            let label = if count == 1 { "message" } else { "messages" };
            self.transcript.push(Entry::notice(format!(
                "{count} queued {label} not delivered."
            )));
        }
    }

    /// Apply one agent event and report the action the UI must perform.
    ///
    /// Auto-approval lives here, not on the hub: when YOLO mode is on, an
    /// approval request is answered immediately instead of opening a dialog.
    pub fn agent_event(&mut self, event: AgentEvent) -> Action {
        let action = match event {
            AgentEvent::ApprovalRequest(request) => {
                if self.yolo() {
                    Action::Approval {
                        id: request.approval_id,
                        allow: true,
                        remember: false,
                    }
                } else {
                    self.open_approval(request);
                    Action::None
                }
            }
            event => {
                self.apply_event(event);
                Action::None
            }
        };
        self.bump();
        action
    }

    fn push_draft(&mut self, entry: Entry) -> usize {
        let index = self.transcript.len();
        if let Some(pending) = &mut self.pending {
            pending.draft.push(index);
            pending.retry = None;
        }
        self.transcript.push(entry);
        index
    }

    fn apply_event(&mut self, event: AgentEvent) {
        // A finished model response is committed before any tools execute. A later
        // retry (including automatic compaction) must keep those entries intact.
        if matches!(
            &event,
            AgentEvent::TurnStarted | AgentEvent::ToolCall { .. } | AgentEvent::Compaction(_)
        ) || matches!(&event, AgentEvent::Usage(usage) if !usage.background)
        {
            if let Some(pending) = &mut self.pending {
                pending.draft.clear();
                pending.retry = None;
            }
        }
        match event {
            AgentEvent::Retry(retry) => {
                if let Some(pending) = &mut self.pending {
                    for index in pending.draft.drain(..).rev() {
                        self.transcript.remove(index);
                    }
                    self.reasoning_active = None;
                    self.streaming_index = None;
                    self.calling_tool = None;
                    self.answer_streamed = false;
                    pending.retry = Some((retry, Instant::now()));
                }
            }
            AgentEvent::TurnStarted => {
                self.finish_reasoning();
                self.streaming_index = None;
                self.answer_streamed = false;
            }
            AgentEvent::Task(task) => self.update_task(task),
            AgentEvent::ToolRunning(token) => {
                if self.active_tool.is_some() && token != 0 {
                    self.running_execution = Some(token);
                }
            }
            AgentEvent::BackgroundReady => self.resume_ready = true,
            AgentEvent::ControlError(message) => self.push_error(&message),
            AgentEvent::ApprovalExpired(id) => {
                if self.approval.as_ref().is_some_and(|a| a.id == id) {
                    self.approval = None;
                    self.transcript
                        .push(Entry::notice("Approval expired. Operation denied."));
                }
            }
            AgentEvent::ReasoningDelta(text) => {
                let index = match self.reasoning_active {
                    Some(index) if index < self.transcript.len() => index,
                    _ => {
                        let index = self.push_draft(Entry::reasoning());
                        self.reasoning_active = Some(index);
                        index
                    }
                };
                if let Some(entry) = self.transcript.get_mut(index) {
                    entry.content.push_str(&text);
                }
            }
            AgentEvent::AnswerDelta(text) => {
                self.finish_reasoning();
                self.answer_streamed = true;
                let index = match self.streaming_index {
                    Some(index) if index < self.transcript.len() => index,
                    _ => {
                        let index = self.push_draft(Entry::assistant(""));
                        self.streaming_index = Some(index);
                        index
                    }
                };
                if let Some(entry) = self.transcript.get_mut(index) {
                    entry.content.push_str(&text);
                }
            }
            AgentEvent::ToolCalling => {
                self.finish_reasoning();
                self.streaming_index = None;
                if self.calling_tool.is_none() {
                    let index = self.push_draft(Entry::tool(GENERATING_CALL));
                    self.calling_tool = Some(index);
                }
            }
            AgentEvent::ToolCall {
                name,
                detail,
                description,
                command,
            } => {
                self.finish_reasoning();
                self.finish_tool(None);
                self.streaming_index = None;
                let index = match self.calling_tool.take() {
                    Some(index) => index,
                    None => {
                        let index = self.transcript.len();
                        self.transcript.push(Entry::tool(GENERATING_CALL));
                        index
                    }
                };
                if let Some(command) = command {
                    if let Some(entry) = self.transcript.get_mut(index) {
                        *entry = Entry::exec(description, command);
                    }
                } else if let Some(entry) = self.transcript.get_mut(index) {
                    entry.content = tool_line(&name, &detail);
                    entry.started = Some(Instant::now());
                }
                self.active_tool = Some(index);
            }
            AgentEvent::ToolWrite {
                path,
                content,
                diff,
            } => {
                if let Some(index) = self.active_tool {
                    if let Some(entry) = self.transcript.get_mut(index) {
                        entry.content.clear();
                        entry.write = Some(WriteBlock {
                            path,
                            content,
                            diff,
                            failed: false,
                        });
                        self.bump();
                    }
                }
            }
            AgentEvent::ToolOutput(bytes) => {
                if let Some(index) = self.active_tool {
                    if let Some(entry) = self.transcript.get_mut(index) {
                        if let Some(tool) = entry.tool.as_mut() {
                            if tool.output.len() < MAX_LIVE_TOOL_BYTES {
                                let take =
                                    (MAX_LIVE_TOOL_BYTES - tool.output.len()).min(bytes.len());
                                tool.output.extend_from_slice(&bytes[..take]);
                            }
                        }
                    }
                }
            }
            AgentEvent::ToolResult { ok, .. } => {
                self.finish_tool((!ok).then_some("failed"));
            }
            AgentEvent::Usage(usage) => {
                // The foreground stream can arrive after a newer background snapshot.
                if usage.requests >= self.usage.requests {
                    self.usage = usage;
                }
            }
            AgentEvent::AcceptedPrompt(prompt) => {
                // The agent loop reports the exact moment a mid-run prompt was
                // spliced into the conversation. Move it from the grey queue
                // into the transcript below everything already shown.
                if let Some(index) = self.queued.iter().position(|queued| queued == &prompt) {
                    self.queued.remove(index);
                }
                self.transcript.push(Entry::user(prompt));
                self.follow = true;
            }
            AgentEvent::Compaction(summary) => {
                self.transcript.push(Entry::compaction(summary));
                self.follow = true;
            }
            AgentEvent::ApprovalRequest(_) | AgentEvent::McpCall(_) | AgentEvent::McpCancel(_) => {
                unreachable!()
            }
        }
    }

    pub fn complete_error(&mut self, error: String, messages: Option<Vec<Message>>) {
        if self.pending.take().is_none() {
            return;
        }
        self.compact_snapshot = None;
        self.finish_reasoning();
        self.finish_tool(Some("failed"));
        self.finish_calling(Some("failed"));
        self.streaming_index = None;
        self.transcript.push(Entry::error(error));
        if let Some(messages) = messages {
            self.replace_history(messages);
        }
        self.drop_unsent_queue();
        self.esc_armed = false;
        self.follow = true;
        self.bump();
    }

    pub(super) fn finish_tool(&mut self, status: Option<&str>) {
        self.running_execution = None;
        let Some(index) = self.active_tool.take() else {
            return;
        };
        if let Some(entry) = self.transcript.get_mut(index) {
            entry.started = None;
            if let Some(write) = entry.write.as_mut() {
                write.failed = matches!(status, Some("failed"));
            } else if let Some(tool) = entry.tool.as_mut() {
                tool.failed = matches!(status, Some("failed"));
            } else {
                entry.content = match status {
                    Some(status) => format!("{} ({status})", entry.content),
                    None => entry.content.clone(),
                };
            }
        }
    }

    pub(super) fn finish_calling(&mut self, status: Option<&str>) {
        let Some(index) = self.calling_tool.take() else {
            return;
        };
        if let Some(entry) = self.transcript.get_mut(index) {
            entry.started = None;
            if entry.content == GENERATING_CALL {
                entry.content = match status {
                    Some(status) => format!("← Tools ({status})"),
                    None => "← Tools".to_owned(),
                };
            }
        }
    }

    pub(super) fn finish_reasoning(&mut self) {
        let Some(index) = self.reasoning_active.take() else {
            return;
        };
        if let Some(entry) = self.transcript.get_mut(index) {
            if entry.duration.is_none() {
                entry.duration = entry.started.map(|started| started.elapsed());
            }
            entry.started = None;
        }
    }

    pub(super) fn toggle_at(&mut self, row: u16) {
        if row < self.transcript_top || row >= self.transcript_top + self.transcript_height {
            return;
        }
        let line = self.scroll + (row - self.transcript_top) as usize;
        if let Some(index) = self
            .reasoning_headers
            .iter()
            .find(|(header, _)| *header == line)
            .map(|(_, index)| *index)
        {
            self.toggle_reasoning(index);
            return;
        }
        if let Some(index) = self
            .tool_headers
            .iter()
            .find(|(header, _)| *header == line)
            .map(|(_, index)| *index)
        {
            self.toggle_tool(index);
        }
    }
}
