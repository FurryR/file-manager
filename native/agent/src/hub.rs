use std::collections::HashMap;
use std::io;
use std::os::fd::OwnedFd;

use hub_client::fileagent::{
    self, agent_event, AgentApprovalReply, AgentAttachRequest, AgentMcpResult, AgentMcpTools,
    AgentPromptRequest,
};
use hub_client::filehub::{
    self, hub_request::Op, hub_response, GetAiConfigRequest, GetCapabilitiesRequest,
    GetHistoryRequest, GetModelsRequest, HubRequest, ListSessionsRequest, RemoteMcpCall,
    SetActiveSessionRequest, SetAiSelectionRequest, SetHistoryRequest,
    SubscribeSessionEventsRequest,
};
use serde_json::Value;
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use tokio::sync::mpsc::{UnboundedReceiver, UnboundedSender};

use crate::model::{AgentEvent, Message, Usage};
use crate::model_info::ModelCatalog;

/// A control connection to the file-manager hub, with the caller's container.
pub struct Hub {
    connection: Arc<hub_client::Connection>,
    inbox: Option<AgentInbox>,
    attachment: AtomicU32,
    /// Request ids are handed out concurrently: a run stream and a control
    /// request (cancel, steering) share one connection without a lock.
    next_id: AtomicU32,
    pub caller: String,
}

// One reader owns the socket for the entire attachment. A prompt ending or
// being cancelled drops only its route. No select! can discard a partial frame.
type Routes = Arc<Mutex<Option<HashMap<u32, UnboundedSender<filehub::HubResponse>>>>>;

struct AgentInbox {
    routes: Routes,
    reader: tokio::task::JoinHandle<()>,
}

impl Drop for AgentInbox {
    fn drop(&mut self) {
        self.reader.abort();
    }
}

struct Responses {
    id: u32,
    routes: Routes,
    receiver: UnboundedReceiver<filehub::HubResponse>,
}

impl Responses {
    async fn next(&mut self) -> Result<filehub::HubResponse, String> {
        self.receiver
            .recv()
            .await
            .ok_or_else(|| "Agent connection closed".to_owned())
    }
}

impl Drop for Responses {
    fn drop(&mut self) {
        if let Some(routes) = self.routes.lock().unwrap().as_mut() {
            routes.remove(&self.id);
        }
    }
}

/// Server-pushed session titles on a dedicated hub connection.
pub struct TitleStream {
    receiver: UnboundedReceiver<(String, String)>,
    task: tokio::task::JoinHandle<()>,
}

impl TitleStream {
    /// Next title, or `None` once the hub is gone.
    ///
    /// A local abstract socket does not drop on its own and the hub does not
    /// evict clients, so a finished stream is a dead hub — nothing here needs to
    /// probe for it or to re-subscribe.
    pub async fn recv(&mut self) -> Option<(String, String)> {
        self.receiver.recv().await
    }
}

impl Drop for TitleStream {
    fn drop(&mut self) {
        self.task.abort();
    }
}

#[derive(Clone)]
pub struct SessionEntry {
    pub id: String,
    pub title: String,
    pub created_at: u64,
}

pub struct AttachResult {
    pub usage: Usage,
    pub default_approval_mode: fileagent::AgentApprovalMode,
}

/// Remote MCP servers the hub may proxy for this caller, plus whether
/// workspace `.agent/mcp.json` files are trusted. Server URLs and credential
/// headers stay in the app and never reach the agent.
#[derive(Default)]
pub struct Capabilities {
    pub remote_servers: Vec<String>,
    pub workspace_mcp: bool,
}

impl Hub {
    /// Connect and perform the Hello handshake using `$HUB_SOCKET`.
    pub async fn connect() -> io::Result<Self> {
        let (connection, root) = hub_client::Connection::connect_from_env().await?;
        match root.container_id.as_str() {
            "host" | "app" => {}
            id if id.starts_with("container-") && id.len() > "container-".len() => {}
            _ => return Err(io::Error::other("hub returned an invalid caller context")),
        }
        Ok(Self {
            connection: Arc::new(connection),
            inbox: None,
            attachment: AtomicU32::new(0),
            next_id: AtomicU32::new(1),
            caller: root.container_id,
        })
    }

    pub async fn connect_agent() -> io::Result<(Self, UnboundedReceiver<filehub::HubResponse>)> {
        let mut hub = Self::connect().await?;
        let connection = Arc::clone(&hub.connection);
        let routes: Routes = Arc::new(Mutex::new(Some(HashMap::new())));
        let subscribers = Arc::clone(&routes);
        let (push, events) = tokio::sync::mpsc::unbounded_channel();
        let reader = tokio::spawn(async move {
            while let Ok((response, _)) = connection.receive_next().await {
                let route = subscribers
                    .lock()
                    .unwrap()
                    .as_ref()
                    .and_then(|map| map.get(&response.id).cloned());
                if let Some(sender) = route {
                    let _ = sender.send(response);
                } else if !response.ok
                    || matches!(response.result, Some(hub_response::Result::AgentEvent(_)))
                {
                    if push.send(response).is_err() {
                        break;
                    }
                }
            }
            subscribers.lock().unwrap().take();
        });
        hub.inbox = Some(AgentInbox { routes, reader });
        Ok((hub, events))
    }

    fn responses(&self, id: u32) -> Result<Responses, String> {
        let routes = Arc::clone(&self.inbox.as_ref().expect("agent connection").routes);
        let (sender, receiver) = tokio::sync::mpsc::unbounded_channel();
        routes
            .lock()
            .unwrap()
            .as_mut()
            .ok_or("Agent connection closed")?
            .insert(id, sender);
        Ok(Responses {
            id,
            routes,
            receiver,
        })
    }

    pub fn notification(&self, response: filehub::HubResponse) -> Option<AgentEvent> {
        if !response.ok {
            return Some(AgentEvent::ControlError(response.error));
        }
        if response.id != self.attachment.load(Ordering::Acquire) {
            return None;
        }
        let hub_response::Result::AgentEvent(event) = response.result? else {
            return None;
        };
        match event.event? {
            agent_event::Event::McpCall(call) => Some(AgentEvent::McpCall(call)),
            agent_event::Event::McpCancel(id) => Some(AgentEvent::McpCancel(id)),
            agent_event::Event::BackgroundReady(true) => Some(AgentEvent::BackgroundReady),
            agent_event::Event::Task(task) => Some(AgentEvent::Task(task)),
            agent_event::Event::Approval(request) => Some(AgentEvent::ApprovalRequest(request)),
            agent_event::Event::ApprovalExpired(id) => Some(AgentEvent::ApprovalExpired(id)),
            agent_event::Event::Usage(usage) => Some(AgentEvent::Usage(usage)),
            agent_event::Event::Error(message) => Some(AgentEvent::ControlError(message)),
            _ => None,
        }
    }

    pub async fn agent_task(
        &self,
        action: fileagent::agent_task_control::Action,
        model: &str,
        effort: &str,
    ) -> Result<(), String> {
        self.request(Op::AgentTask(fileagent::AgentTaskControl {
            action: Some(action),
            model: model.to_owned(),
            effort: effort.to_owned(),
        }))
        .await
        .map(|_| ())
    }

    pub fn attachment_id(&self) -> u32 {
        self.attachment.load(Ordering::Acquire)
    }

    pub async fn mcp_result(&self, result: AgentMcpResult) -> Result<(), String> {
        self.connection
            .send_request(HubRequest {
                id: self.next_request_id(),
                op: Some(Op::AgentMcpResult(result)),
            })
            .await
            .map_err(|e| e.to_string())
    }

    pub async fn agent_approval(
        &self,
        approval_id: u64,
        allow: bool,
        remember: bool,
    ) -> Result<(), String> {
        self.connection
            .send_request(HubRequest {
                id: self.next_request_id(),
                op: Some(Op::AgentApproval(AgentApprovalReply {
                    approval_id,
                    allow,
                    remember,
                })),
            })
            .await
            .map_err(|e| e.to_string())
    }

    async fn request(&self, op: Op) -> Result<filehub::HubResponse, String> {
        let (response, fds) = self.request_with_fds(op).await?;
        // Unexpected descriptors are closed when this vector drops.
        drop(fds);
        Ok(response)
    }

    async fn request_with_fds(
        &self,
        op: Op,
    ) -> Result<(filehub::HubResponse, Vec<OwnedFd>), String> {
        let id = self.next_request_id();
        let request = HubRequest { id, op: Some(op) };
        let (response, fds) = if self.inbox.is_some() {
            let mut responses = self.responses(id)?;
            self.connection
                .send_request(request)
                .await
                .map_err(|error| error.to_string())?;
            (responses.next().await?, Vec::new())
        } else {
            self.connection
                .round_trip_with_fds(request, &[])
                .await
                .map_err(|error| error.to_string())?
        };
        if !response.ok {
            return Err(if response.error.is_empty() {
                "hub request failed".to_owned()
            } else {
                response.error
            });
        }
        Ok((response, fds))
    }

    pub async fn ai_config(&self) -> Result<filehub::AiConfigResponse, String> {
        let response = self.request(Op::GetAiConfig(GetAiConfigRequest {})).await?;
        match response.result {
            Some(hub_response::Result::AiConfig(config)) => Ok(config),
            _ => Err("hub returned no AI configuration".to_owned()),
        }
    }

    pub async fn list_sessions(&self) -> Result<Vec<SessionEntry>, String> {
        let response = self
            .request(Op::ListSessions(ListSessionsRequest {}))
            .await?;
        match response.result {
            Some(hub_response::Result::Sessions(sessions)) => Ok(sessions
                .sessions
                .into_iter()
                .map(|session| SessionEntry {
                    id: session.id,
                    title: session.title,
                    created_at: session.created_at,
                })
                .collect()),
            _ => Err("hub returned no sessions".to_owned()),
        }
    }

    pub async fn set_active_session(&self, session_id: &str) -> Result<(), String> {
        self.request(Op::SetActiveSession(SetActiveSessionRequest {
            session_id: session_id.to_owned(),
        }))
        .await?;
        Ok(())
    }

    pub async fn subscribe_titles() -> Result<TitleStream, String> {
        let (connection, _) = hub_client::Connection::connect_from_env()
            .await
            .map_err(|error| error.to_string())?;
        let id = 1;
        connection
            .send_request(HubRequest {
                id,
                op: Some(Op::SubscribeSessionEvents(SubscribeSessionEventsRequest {})),
            })
            .await
            .map_err(|error| error.to_string())?;
        let (response, _) = connection
            .receive_response(id)
            .await
            .map_err(|error| error.to_string())?;
        if !response.ok {
            return Err(if response.error.is_empty() {
                "hub rejected the session event subscription".to_owned()
            } else {
                response.error
            });
        }
        let (sender, receiver) = tokio::sync::mpsc::unbounded_channel();
        let task = tokio::spawn(async move {
            loop {
                match connection.receive_response(id).await {
                    Ok((response, _)) if response.ok => {
                        if let Some(hub_response::Result::SessionTitle(title)) = response.result {
                            if sender.send((title.session_id, title.title)).is_err() {
                                break;
                            }
                        }
                    }
                    // A frame-level error on the stream is not the connection
                    // ending: the hub does not evict clients, so keep reading
                    // instead of turning one bad frame into a dead UI.
                    Ok(_) => continue,
                    // The socket itself ended. A local abstract socket does not
                    // drop on its own and the hub never closes a client it still
                    // wants, so this means the hub is gone.
                    Err(_) => break,
                }
            }
        });
        Ok(TitleStream { receiver, task })
    }

    pub async fn set_ai_selection(&self, model: &str, effort: &str) -> Result<(), String> {
        self.request(Op::SetAiSelection(SetAiSelectionRequest {
            model: model.to_owned(),
            effort: effort.to_owned(),
        }))
        .await?;
        Ok(())
    }

    /// Attach this connection to a Kotlin agent session.
    pub async fn agent_attach(
        &self,
        session_id: &str,
        terminal_id: &str,
        cwd: &str,
        target: &str,
        model: &str,
        effort: &str,
        workspace_mcp: bool,
    ) -> Result<AttachResult, String> {
        let response = self
            .request(Op::AgentAttach(AgentAttachRequest {
                session_id: session_id.to_owned(),
                terminal_id: terminal_id.to_owned(),
                cwd: cwd.to_owned(),
                target: target.to_owned(),
                model: model.to_owned(),
                effort: effort.to_owned(),
                workspace_mcp,
            }))
            .await?;
        self.attachment.store(response.id, Ordering::Release);
        match response.result {
            Some(hub_response::Result::AgentAttach(attach)) => Ok(AttachResult {
                default_approval_mode: attach.default_approval_mode(),
                usage: Usage {
                    context_tokens: attach.context_tokens,
                    prompt_tokens: attach.prompt_tokens,
                    completion_tokens: attach.completion_tokens,
                    requests: attach.requests,
                    cost_usd: attach.cost_usd,
                    priced_requests: attach.priced_requests,
                    background: false,
                },
            }),
            _ => Err("hub returned no agent attachment".to_owned()),
        }
    }

    pub async fn agent_set_mcp_tools(&self, definitions: &[Value]) -> Result<(), String> {
        let json = serde_json::to_string(definitions).map_err(|error| error.to_string())?;
        self.request(Op::AgentMcpTools(AgentMcpTools {
            definitions_json: json,
        }))
        .await?;
        Ok(())
    }

    /// Cancel the foreground run. Background tasks have separate controls.
    ///
    /// Write-only on purpose: Esc must return immediately, so this never waits
    /// for the answer. The hub cancels the job and closes every exec process
    /// tree before it replies, but the reply is not what makes the terminal
    /// responsive again — dropping the local run state is.
    pub async fn agent_cancel(&self) -> Result<(), String> {
        let id = self.next_request_id();
        self.connection
            .send_request(HubRequest {
                id,
                op: Some(Op::AgentCancel(fileagent::AgentCancelRequest {})),
            })
            .await
            .map_err(|error| error.to_string())
    }

    /// Hand a prompt typed mid-run to the agent loop, which inserts it at the
    /// next gap (right after the current turn's tool results).
    ///
    /// Also write-only: typing while a turn streams must never wait on the hub.
    pub async fn agent_steer(&self, text: &str) -> Result<(), String> {
        let id = self.next_request_id();
        self.connection
            .send_request(HubRequest {
                id,
                op: Some(Op::AgentSteer(fileagent::AgentSteerRequest {
                    text: text.to_owned(),
                })),
            })
            .await
            .map_err(|error| error.to_string())
    }

    pub async fn agent_compact(
        &self,
        model: &str,
        effort: &str,
        events: &UnboundedSender<AgentEvent>,
    ) -> Result<AgentOutcome, String> {
        let id = self.next_request_id();
        let mut responses = self.responses(id)?;
        self.connection
            .send_request(HubRequest {
                id,
                op: Some(Op::AgentCompact(fileagent::AgentCompactRequest {
                    model: model.to_owned(),
                    effort: effort.to_owned(),
                })),
            })
            .await
            .map_err(|error| error.to_string())?;
        let mut finished: Option<AgentOutcome> = None;
        let mut error: Option<String> = None;
        let mut usage: Option<Usage> = None;
        loop {
            let response = tokio::select! {
                result = responses.next() => result?,
                _ = events.closed() => return Err("Compaction cancelled".to_owned()),
            };
            if !response.ok {
                return Err(if response.error.is_empty() {
                    "compact failed".to_owned()
                } else {
                    response.error
                });
            }
            let Some(hub_response::Result::AgentEvent(event)) = response.result else {
                return Err("hub returned no compact event".to_owned());
            };
            match event.event {
                Some(agent_event::Event::Retry(retry)) => {
                    let _ = events.send(AgentEvent::Retry(retry));
                }
                Some(agent_event::Event::Usage(value)) => {
                    usage = Some(value);
                }
                Some(agent_event::Event::Finished(done)) => {
                    let messages = serde_json::from_str::<Vec<Message>>(&done.messages_json)
                        .unwrap_or_default();
                    finished = Some(AgentOutcome {
                        messages,
                        answer: done.answer,
                        usage,
                    });
                }
                Some(agent_event::Event::Error(message)) => error = Some(message),
                Some(agent_event::Event::Done(_)) => break,
                _ => {}
            }
        }
        if let Some(error) = error {
            return Err(error);
        }
        finished.ok_or_else(|| "compact returned no final history".to_owned())
    }

    /// Run one prompt through the Kotlin agent loop, streaming UI events.
    ///
    /// Approvals and MCP calls belong to the attachment and can outlive this stream.
    pub async fn agent_run(
        &self,
        text: Option<&str>,
        model: &str,
        effort: &str,
        events: &UnboundedSender<AgentEvent>,
    ) -> Result<AgentOutcome, String> {
        let id = self.next_request_id();
        let mut responses = self.responses(id)?;
        self.connection
            .send_request(HubRequest {
                id,
                op: Some(Op::AgentPrompt(AgentPromptRequest {
                    text: text.unwrap_or_default().to_owned(),
                    resume: text.is_none(),
                    model: model.to_owned(),
                    effort: effort.to_owned(),
                })),
            })
            .await
            .map_err(|error| error.to_string())?;
        let mut finished: Option<AgentOutcome> = None;
        let mut error: Option<String> = None;
        loop {
            let response = tokio::select! {
                result = responses.next() => result?,
                _ = events.closed() => return Err("Foreground cancelled".to_owned()),
            };
            if !response.ok {
                return Err(if response.error.is_empty() {
                    "agent request failed".to_owned()
                } else {
                    response.error
                });
            }
            let Some(hub_response::Result::AgentEvent(event)) = response.result else {
                return Err("hub returned no agent event".to_owned());
            };
            match event.event {
                Some(agent_event::Event::TurnStarted(_)) => {
                    let _ = events.send(AgentEvent::TurnStarted);
                }
                Some(agent_event::Event::Retry(retry)) => {
                    let _ = events.send(AgentEvent::Retry(retry));
                }
                Some(
                    agent_event::Event::Task(_)
                    | agent_event::Event::McpCall(_)
                    | agent_event::Event::McpCancel(_)
                    | agent_event::Event::BackgroundReady(_)
                    | agent_event::Event::ApprovalExpired(_)
                    | agent_event::Event::Approval(_),
                ) => {
                    return Err("Session event on foreground stream".to_owned());
                }
                Some(agent_event::Event::ReasoningDelta(text)) => {
                    let _ = events.send(AgentEvent::ReasoningDelta(text));
                }
                Some(agent_event::Event::ContentDelta(text)) => {
                    let _ = events.send(AgentEvent::AnswerDelta(text));
                }
                Some(agent_event::Event::ToolCalling(_)) => {
                    let _ = events.send(AgentEvent::ToolCalling);
                }
                Some(agent_event::Event::ToolRunning(token)) => {
                    let _ = events.send(AgentEvent::ToolRunning(token));
                }
                Some(agent_event::Event::ToolCall(call)) => {
                    let _ = events.send(AgentEvent::ToolCall {
                        name: call.name,
                        detail: call.detail,
                        description: (!call.description.is_empty()).then_some(call.description),
                        command: (!call.command.is_empty()).then_some(call.command),
                    });
                }
                Some(agent_event::Event::ToolWrite(write)) => {
                    let _ = events.send(AgentEvent::ToolWrite {
                        path: write.path,
                        content: write.content,
                        diff: (!write.diff.is_empty()).then_some(write.diff),
                    });
                }
                Some(agent_event::Event::ToolOutput(bytes)) => {
                    let _ = events.send(AgentEvent::ToolOutput(bytes));
                }
                Some(agent_event::Event::ToolResultOk(ok)) => {
                    let _ = events.send(AgentEvent::ToolResult { ok });
                }
                Some(agent_event::Event::Usage(usage)) => {
                    let _ = events.send(AgentEvent::Usage(usage));
                }
                Some(agent_event::Event::AcceptedPrompt(prompt)) => {
                    let _ = events.send(AgentEvent::AcceptedPrompt(prompt));
                }
                Some(agent_event::Event::Compaction(compaction)) => {
                    let _ = events.send(AgentEvent::Compaction(compaction.summary));
                }
                Some(agent_event::Event::Finished(done)) => {
                    let messages = serde_json::from_str::<Vec<Message>>(&done.messages_json)
                        .unwrap_or_default();
                    finished = Some(AgentOutcome {
                        messages,
                        answer: done.answer,
                        usage: None,
                    });
                }
                Some(agent_event::Event::Error(message)) => error = Some(message),
                Some(agent_event::Event::Done(_)) => break,
                None => {}
            }
        }
        if let Some(error) = error {
            return Err(error);
        }
        finished.ok_or_else(|| "agent returned no final history".to_owned())
    }

    pub async fn load_history(&self, session_id: &str) -> Result<(String, String), String> {
        let response = self
            .request(Op::GetHistory(GetHistoryRequest {
                session_id: session_id.to_owned(),
            }))
            .await?;
        match response.result {
            Some(hub_response::Result::History(history)) => {
                Ok((history.messages_json, history.title))
            }
            _ => Err("hub returned no history".to_owned()),
        }
    }

    pub async fn save_history(&self, session_id: &str, messages: &[Message]) -> Result<(), String> {
        let messages_json = serde_json::to_string(messages).map_err(|error| error.to_string())?;
        self.request(Op::SetHistory(SetHistoryRequest {
            session_id: session_id.to_owned(),
            messages_json,
        }))
        .await?;
        Ok(())
    }

    pub async fn catalog(&self) -> Result<ModelCatalog, String> {
        let response = self.request(Op::GetModels(GetModelsRequest {})).await?;
        match response.result {
            Some(hub_response::Result::Models(models)) => {
                Ok(ModelCatalog::from_json(&models.catalog_json))
            }
            _ => Err("hub returned no model catalog".to_owned()),
        }
    }

    pub async fn capabilities(&self, cwd: &str) -> Result<Capabilities, String> {
        let response = self
            .request(Op::GetCapabilities(GetCapabilitiesRequest {
                cwd: cwd.to_owned(),
            }))
            .await?;
        match response.result {
            Some(hub_response::Result::Capabilities(capabilities)) => Ok(Capabilities {
                remote_servers: capabilities.remote_mcp_servers,
                workspace_mcp: capabilities.workspace_mcp,
            }),
            _ => Err("hub returned no capabilities".to_owned()),
        }
    }

    /// Proxy one HTTP request for a remote MCP server, referenced by its
    /// configured name. The hub injects the server's credential headers; the
    /// supplied headers carry protocol state only.
    pub async fn remote_mcp_call(
        server: &str,
        cwd: &str,
        method: &str,
        path: &str,
        headers: &HashMap<String, String>,
        body: Vec<u8>,
    ) -> Result<RemoteMcpResult, String> {
        let request = RemoteMcpCall {
            server: server.to_owned(),
            cwd: cwd.to_owned(),
            method: method.to_owned(),
            path: path.to_owned(),
            headers: headers.clone(),
            body,
        };
        // A cancelled background request may drop a partially read frame. Give
        // each HTTP exchange its own connection so a sibling cannot lose data.
        let hub = Self::connect().await.map_err(|error| error.to_string())?;
        let id = hub.next_request_id();
        hub.connection
            .send_request(HubRequest {
                id,
                op: Some(Op::RemoteMcpCall(request)),
            })
            .await
            .map_err(|error| error.to_string())?;
        let mut result = RemoteMcpResult::default();
        let mut error: Option<String> = None;
        loop {
            let (response, _) = hub
                .connection
                .receive_response(id)
                .await
                .map_err(|error| error.to_string())?;
            if !response.ok {
                return Err(if response.error.is_empty() {
                    "hub MCP request failed".to_owned()
                } else {
                    response.error
                });
            }
            match response.result {
                Some(hub_response::Result::RemoteMcpCall(event)) => {
                    result.headers.extend(event.headers);
                    if !event.data.is_empty() {
                        result.body.extend_from_slice(&event.data);
                    }
                    if !event.error.is_empty() {
                        error = Some(event.error);
                    }
                    if event.done {
                        break;
                    }
                }
                _ => return Err("hub returned no MCP response".to_owned()),
            }
        }
        if let Some(error) = error {
            return Err(error);
        }
        Ok(result)
    }

    fn next_request_id(&self) -> u32 {
        let id = self.next_id.fetch_add(1, Ordering::Relaxed);
        if id == 0 {
            // Wrapped past the handshake id; never hand out 0 again.
            self.next_id.store(2, Ordering::Relaxed);
            return 1;
        }
        id
    }
}

pub struct AgentOutcome {
    pub messages: Vec<Message>,
    pub answer: String,
    pub usage: Option<Usage>,
}

#[derive(Default)]
pub struct RemoteMcpResult {
    pub headers: HashMap<String, String>,
    pub body: Vec<u8>,
}
