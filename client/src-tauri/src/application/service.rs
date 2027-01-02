use super::*;
use crate::{domain::*, ports::*};
use serde::Serialize;
use std::{
    collections::{HashMap, HashSet},
    sync::{Arc, Mutex},
    time::Duration,
};

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ServerView {
    pub id: String,
    pub name: String,
    pub base_url: String,
    pub has_credential: bool,
}
#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ConnectionView {
    pub server_id: String,
    pub state: ConnectionState,
    pub reachable: bool,
    pub authenticated: bool,
    pub error: Option<AppError>,
}
impl ConnectionView {
    fn failed(server: &str, error: AppError, reachable: bool) -> Self {
        Self {
            server_id: server.into(),
            state: match error {
                AppError::AuthenticationFailed | AppError::VaultLocked => {
                    ConnectionState::AuthFailed
                }
                AppError::ServerUnreachable | AppError::RequestTimeout => {
                    ConnectionState::ServerUnreachable
                }
                _ => ConnectionState::ConnectionFailed,
            },
            reachable,
            authenticated: false,
            error: Some(error),
        }
    }
}

pub struct Application {
    pub conversations: ConversationService,
    pub runs: Arc<RunManager>,
    vault: Mutex<Option<Box<dyn CredentialStore>>>,
    credentials: Arc<dyn CredentialFactory>,
    clients: Arc<dyn ClientFactory>,
    submitting: Mutex<HashSet<String>>,
    pending_chats: Mutex<HashMap<String, PendingChat>>,
}
impl Application {
    pub async fn workflow_definitions(
        &self,
        server: &str,
        project: &str,
        session: Option<&str>,
    ) -> Result<Vec<WorkflowDefinition>> {
        self.api(server, true)?
            .workflow_definitions(project, session)
            .await
    }
    pub async fn workflow_propose(
        &self,
        server: &str,
        project: &str,
        session: Option<&str>,
        purpose: &str,
    ) -> Result<WorkflowDefinition> {
        self.api(server, true)?
            .workflow_propose(project, session, purpose)
            .await
    }
    pub async fn workflow_save(
        &self,
        server: &str,
        project: &str,
        session: Option<&str>,
        source_json: &str,
    ) -> Result<WorkflowDefinition> {
        self.api(server, true)?
            .workflow_save(project, session, source_json)
            .await
    }
    pub async fn workflow_approve(
        &self,
        server: &str,
        id: &str,
        by: &str,
    ) -> Result<WorkflowDefinition> {
        self.api(server, true)?.workflow_approve(id, by).await
    }
    pub async fn workflow_reject(
        &self,
        server: &str,
        id: &str,
        by: &str,
    ) -> Result<WorkflowDefinition> {
        self.api(server, true)?.workflow_reject(id, by).await
    }
    pub async fn workflow_run(
        &self,
        server: &str,
        id: &str,
        session: Option<&str>,
    ) -> Result<WorkflowRun> {
        self.api(server, true)?.workflow_run(id, session).await
    }
    pub async fn workflow_runs(
        &self,
        server: &str,
        project: &str,
        session: Option<&str>,
    ) -> Result<Vec<WorkflowRun>> {
        self.api(server, true)?
            .workflow_runs(project, session)
            .await
    }
    pub async fn workflow_run_get(&self, server: &str, id: &str) -> Result<WorkflowRun> {
        self.api(server, true)?.workflow_run_get(id).await
    }
    pub async fn workflow_retry(&self, server: &str, id: &str) -> Result<WorkflowRun> {
        self.api(server, true)?.workflow_retry(id).await
    }
    pub async fn workflow_cancel(&self, server: &str, id: &str) -> Result<WorkflowRun> {
        self.api(server, true)?.workflow_cancel(id).await
    }
    pub async fn llm_endpoints(&self, server: &str) -> Result<Vec<LlmEndpoint>> {
        self.api(server, true)?.llm_endpoints().await
    }
    pub async fn llm_select(&self, server: &str, endpoint: &str) -> Result<LlmEndpoint> {
        self.api(server, true)?.llm_select(endpoint).await
    }
    pub async fn llm_models(&self, server: &str) -> Result<LlmModels> {
        self.api(server, true)?.llm_models().await
    }
    pub async fn llm_select_model(
        &self,
        server: &str,
        endpoint: &str,
        model: &str,
    ) -> Result<LlmModels> {
        self.api(server, true)?
            .llm_select_model(endpoint, model)
            .await
    }
    pub async fn tasks_list(
        &self,
        server: &str,
        project: Option<&str>,
        session: Option<&str>,
        limit: Option<i32>,
        cursor: Option<String>,
    ) -> Result<TaskPage> {
        let query = TaskQuery::new(
            project.map(str::to_owned),
            session.map(str::to_owned),
            limit,
            cursor,
        )?;
        let page = self.api(server, true)?.list_tasks(query.clone()).await?;
        page.validate(&query)?;
        Ok(page)
    }
    pub async fn task_get(
        &self,
        server: &str,
        project: &str,
        session: Option<&str>,
        id: &str,
    ) -> Result<ManagedTask> {
        let task = self
            .api(server, true)?
            .get_task(project, session, id)
            .await?;
        task.owned(project, session, Some(id))?;
        Ok(task)
    }
    pub async fn task_submit(
        &self,
        server: &str,
        project: &str,
        session: Option<&str>,
        message: &str,
    ) -> Result<ManagedTask> {
        if message.trim().is_empty() || message.encode_utf16().count() > 16384 {
            return Err(AppError::InvalidInput);
        }
        let task = self
            .api(server, true)?
            .submit_task(project, session, message)
            .await?;
        task.validate()?;
        if task.project_id != project
            || task.session_id.is_none()
            || session.is_some_and(|s| task.session_id.as_deref() != Some(s))
        {
            return Err(AppError::InvalidResponse);
        }
        Ok(task)
    }
    pub async fn task_control(
        &self,
        server: &str,
        control: TaskControl<'_>,
    ) -> Result<ManagedTask> {
        let TaskControl {
            project,
            session,
            id,
            run,
            revision,
            action,
            ..
        } = control;
        let api = self.api(server, true)?;
        let current = api.get_task(project, session, id).await?;
        current.owned(project, session, Some(id))?;
        if current.run_id.as_deref() != run || current.revision != revision {
            return Err(AppError::Conflict);
        }
        let supported = match action {
            TaskAction::Cancel => current.cancel_supported,
            TaskAction::Suspend => current.suspend_supported,
            TaskAction::Resume => current.resume_supported,
            TaskAction::Input => current.input_supported,
        };
        if !supported {
            return Err(AppError::Conflict);
        }
        let task = api.control_task(control).await?;
        task.owned(project, session, Some(id))?;
        Ok(task)
    }
    pub async fn workspace(
        &self,
        server: &str,
        operation: WorkspaceOperation,
    ) -> Result<WorkspaceResult> {
        self.api(server, true)?.workspace(operation).await
    }
    pub async fn checkpoint(
        &self,
        server: &str,
        project: &str,
        task: &str,
        expected_revision: Option<u64>,
    ) -> Result<RunView> {
        let key = format!("checkpoint:{server}:{project}:{task}");
        {
            let mut active = self.submitting.lock().unwrap();
            if !active.insert(key.clone()) {
                return Err(AppError::Busy);
            }
        }
        let _reservation = Submission {
            ids: &self.submitting,
            id: key,
        };
        let api = self.api(server, true)?;
        if !api.projects().await?.iter().any(|p| p.id == project) {
            return Err(AppError::ProjectNotFound);
        }
        let receipt = if let Some(revision) = expected_revision {
            api.resume_checkpoint(project, task, revision).await?
        } else {
            api.checkpoint_run(project, task).await?
        };
        if receipt.task_id != task
            || receipt.snapshot.project_id != project
            || receipt.snapshot.session_id.is_empty()
        {
            return Err(AppError::InvalidResponse);
        }
        let mut run = self
            .track_saved_snapshot(
                server,
                project,
                &format!("Checkpoint {task}"),
                receipt.snapshot,
                api,
            )
            .await?;
        run.checkpoint_recovery = receipt.recovery;
        Ok(run)
    }
    pub async fn goal_track(&self, server: &str, project: &str, goal: &str) -> Result<RunView> {
        let key = format!("goal:{server}:{project}:{goal}");
        if !self.submitting.lock().unwrap().insert(key.clone()) {
            return Err(AppError::Busy);
        }
        let _reservation = Submission {
            ids: &self.submitting,
            id: key,
        };
        let api = self.api(server, true)?;
        if !api.projects().await?.iter().any(|p| p.id == project) {
            return Err(AppError::ProjectNotFound);
        }
        let snapshot = api.goal_snapshot(project, goal).await?;
        if snapshot.project_id != project
            || snapshot.session_id.is_empty()
            || snapshot.run_id.is_empty()
        {
            return Err(AppError::InvalidResponse);
        }
        self.track_saved_snapshot(server, project, &format!("Goal {goal}"), snapshot, api)
            .await
    }
    pub async fn schedule_track(
        &self,
        server: &str,
        project: &str,
        schedule: &str,
    ) -> Result<RunView> {
        let key = format!("schedule:{server}:{project}:{schedule}");
        if !self.submitting.lock().unwrap().insert(key.clone()) {
            return Err(AppError::Busy);
        }
        let _reservation = Submission {
            ids: &self.submitting,
            id: key,
        };
        let api = self.api(server, true)?;
        if !api.projects().await?.iter().any(|p| p.id == project) {
            return Err(AppError::ProjectNotFound);
        }
        let snapshot = api.schedule_snapshot(project, schedule).await?;
        if snapshot.project_id != project
            || snapshot.session_id.is_empty()
            || snapshot.run_id.is_empty()
        {
            return Err(AppError::InvalidResponse);
        }
        self.track_saved_snapshot(
            server,
            project,
            &format!("Schedule {schedule}"),
            snapshot,
            api,
        )
        .await
    }
    async fn track_saved_snapshot(
        &self,
        server: &str,
        project: &str,
        prompt: &str,
        snapshot: RunSnapshot,
        api: Arc<dyn ReiClient>,
    ) -> Result<RunView> {
        let run = snapshot.run_id.clone();
        let (existing, identity_error) = match self.runs.get(server, &run) {
            Ok(existing) => (existing, AppError::InvalidResponse),
            Err(AppError::RunNotFound) => {
                let mut projection = Projection::new(
                    server,
                    "",
                    project,
                    ChatReceipt {
                        run_id: run.clone(),
                        session_id: snapshot.session_id.clone(),
                        turn_id: snapshot.turn_id.clone(),
                    },
                    prompt,
                );
                projection.recover(snapshot.clone())?;
                match self.runs.register(projection) {
                    Ok(()) => {
                        self.runs.subscribe(server, &run, api)?;
                        return self.runs.get(server, &run);
                    }
                    // A chat receipt or another tracking action registered it during inspection.
                    Err(AppError::Busy) => (self.runs.get(server, &run)?, AppError::Busy),
                    Err(error) => return Err(error),
                }
            }
            Err(error) => return Err(error),
        };
        if existing.project_id != snapshot.project_id
            || existing.session_id != snapshot.session_id
            || existing.turn_id != snapshot.turn_id
        {
            return Err(identity_error);
        }
        let updated = self.runs.refresh(server, &run, api.clone()).await?;
        self.runs.subscribe(server, &run, api)?;
        Ok(updated)
    }
    pub async fn background(
        &self,
        server: &str,
        project: &str,
        operation: BackgroundOperation,
    ) -> Result<RunView> {
        let prompt = match &operation {
            BackgroundOperation::Summary { url } => format!("Summarize: {url}"),
            BackgroundOperation::Image { prompt, .. } => format!("Image: {prompt}"),
        };
        let api = self.api(server, true)?;
        // Registered project IDs only, consistent with new-conversation selection.
        if !api.projects().await?.iter().any(|p| p.id == project) {
            return Err(AppError::ProjectNotFound);
        }
        let receipt = api.background(project, operation).await?;
        self.runs.register(Projection::background(
            server,
            project,
            &receipt.run_id,
            &prompt,
        ))?;
        self.runs.subscribe(server, &receipt.run_id, api)?;
        self.runs.get(server, &receipt.run_id)
    }
    pub async fn session_list(
        &self,
        server: &str,
        project: Option<&str>,
        limit: Option<i32>,
        cursor: Option<String>,
    ) -> Result<Page<SessionSummary>> {
        SessionHistoryService::new(self.api(server, true)?)
            .list_sessions(project, limit, cursor)
            .await
    }
    pub async fn session_get(&self, server: &str, id: &str) -> Result<SessionSummary> {
        SessionHistoryService::new(self.api(server, true)?)
            .get_session(id)
            .await
    }
    pub async fn session_turns(
        &self,
        server: &str,
        id: &str,
        limit: Option<i32>,
        cursor: Option<String>,
    ) -> Result<Page<ConversationTurn>> {
        SessionHistoryService::new(self.api(server, true)?)
            .list_turns(id, limit, cursor)
            .await
    }
    pub async fn resume_session(&self, server: &str, id: &str) -> Result<Conversation> {
        let session = self.session_get(server, id).await?;
        self.conversations.open_session(server, &session)
    }
    pub fn new(
        repository: Arc<dyn Repository>,
        credentials: Arc<dyn CredentialFactory>,
        clients: Arc<dyn ClientFactory>,
        observer: Arc<dyn RunObserver>,
        notifications: Arc<dyn NotificationPort>,
    ) -> Result<Self> {
        Ok(Self {
            conversations: ConversationService::new(repository)?,
            runs: Arc::new(RunManager::new(
                observer,
                notifications,
                Duration::from_secs(1),
            )),
            vault: Mutex::new(None),
            credentials,
            clients,
            submitting: Mutex::new(HashSet::new()),
            pending_chats: Mutex::new(HashMap::new()),
        })
    }
    pub fn unlock(&self, password: Secret) -> Result<()> {
        let mut vault = self.vault.lock().unwrap();
        if vault.is_some() {
            return Ok(());
        }
        *vault = Some(self.credentials.unlock(password)?);
        Ok(())
    }
    pub fn unlocked(&self) -> bool {
        self.vault.lock().unwrap().is_some()
    }
    pub fn servers(&self) -> Result<Vec<ServerView>> {
        let data = self.conversations.store.snapshot();
        let vault = self.vault.lock().unwrap();
        data.servers
            .into_iter()
            .map(|s| {
                Ok(ServerView {
                    has_credential: match &*vault {
                        Some(v) => v.exists(&s.credential_ref)?,
                        None => false,
                    },
                    id: s.id,
                    name: s.name,
                    base_url: s.base_url,
                })
            })
            .collect()
    }
    fn profile(&self, id: &str) -> Result<ServerProfile> {
        self.conversations
            .store
            .snapshot()
            .servers
            .into_iter()
            .find(|s| s.id == id)
            .ok_or(AppError::NotFound)
    }
    fn busy_server(&self, id: &str) -> bool {
        !self.submitting.lock().unwrap().is_empty()
            || self.runs.active().iter().any(|r| r.server_id == id)
    }
    pub fn save_server(&self, id: Option<&str>, name: &str, url: &str) -> Result<String> {
        let mut profile = ServerProfile::new(name, url)?;
        if let Some(id) = id {
            if self.busy_server(id) {
                return Err(AppError::Busy);
            }
            let old = self.profile(id)?;
            // A server identity owns its sessions; changing origin would silently move sessions.
            if old.base_url != profile.base_url
                && self
                    .conversations
                    .list()
                    .iter()
                    .any(|c| c.server_profile_id == id)
            {
                return Err(AppError::SessionProjectConflict);
            }
            profile.id = old.id;
            profile.credential_ref = old.credential_ref;
        }
        self.conversations.store.transact(|data| {
            data.servers.retain(|s| s.id != profile.id);
            let id = profile.id.clone();
            data.servers.push(profile);
            if data.selected_server.is_none() {
                data.selected_server = Some(id.clone());
            }
            Ok(id)
        })
    }
    pub fn select_server(&self, id: &str) -> Result<()> {
        self.profile(id)?;
        self.conversations.store.transact(|data| {
            data.selected_server = Some(id.into());
            Ok(())
        })
    }
    pub fn remove_server(&self, id: &str) -> Result<()> {
        if self.busy_server(id) {
            return Err(AppError::Busy);
        }
        if self
            .conversations
            .list()
            .iter()
            .any(|c| c.server_profile_id == id)
        {
            return Err(AppError::Busy);
        }
        self.delete_credential(id)?;
        self.conversations.store.transact(|data| {
            data.servers.retain(|s| s.id != id);
            if data.selected_server.as_deref() == Some(id) {
                data.selected_server = data.servers.first().map(|s| s.id.clone());
            }
            Ok(())
        })
    }
    pub fn set_credential(&self, id: &str, secret: Secret) -> Result<()> {
        let profile = self.profile(id)?;
        self.vault
            .lock()
            .unwrap()
            .as_mut()
            .ok_or(AppError::VaultLocked)?
            .set(&profile.credential_ref, secret)
    }
    pub fn delete_credential(&self, id: &str) -> Result<()> {
        let profile = self.profile(id)?;
        self.vault
            .lock()
            .unwrap()
            .as_mut()
            .ok_or(AppError::VaultLocked)?
            .delete(&profile.credential_ref)
    }
    pub fn api(&self, id: &str, authenticated: bool) -> Result<Arc<dyn ReiClient>> {
        let profile = self.profile(id)?;
        let credential = if authenticated {
            Some(
                self.vault
                    .lock()
                    .unwrap()
                    .as_ref()
                    .ok_or(AppError::VaultLocked)?
                    .get(&profile.credential_ref)?,
            )
        } else {
            None
        };
        self.clients.create(&profile, credential)
    }
    pub async fn test_server(&self, id: &str) -> Result<ConnectionView> {
        let reachable = match self.api(id, false) {
            Ok(api) => api.health().await,
            Err(error) => return Ok(ConnectionView::failed(id, error, false)),
        };
        if let Err(error) = reachable {
            let responded = matches!(
                error,
                AppError::AuthenticationFailed
                    | AppError::PermissionDenied
                    | AppError::HealthAuthenticationRequired
                    | AppError::EndpointNotFound
                    | AppError::HttpRedirect
                    | AppError::RequestRejected
                    | AppError::RateLimited
                    | AppError::UnexpectedServerError
            );
            return Ok(ConnectionView::failed(id, error, responded));
        }
        let authenticated = match self.api(id, true) {
            Ok(api) => api.projects().await.map(|_| ()),
            Err(e) => Err(e),
        };
        Ok(ConnectionView {
            server_id: id.into(),
            state: match authenticated {
                Ok(_) => ConnectionState::Connected,
                Err(AppError::AuthenticationFailed | AppError::VaultLocked) => {
                    ConnectionState::AuthFailed
                }
                Err(_) => ConnectionState::ConnectionFailed,
            },
            reachable: true,
            authenticated: authenticated.is_ok(),
            error: authenticated.err(),
        })
    }
    pub async fn submit(&self, id: &str, message: &str) -> Result<RunView> {
        self.submit_mode(id, message, RunMode::Exclusive).await
    }
    pub async fn intervention_targets(&self, id: &str) -> Result<Vec<String>> {
        // The next ordinary send must resolve the original admission key first.
        if self.pending_chats.lock().unwrap().contains_key(id) {
            return Ok(vec![]);
        }
        let conversation = self.conversations.get(id)?;
        let Some(session) = conversation.session_id else {
            return Ok(vec![]);
        };
        match self
            .api(&conversation.server_profile_id, true)?
            .intervention_targets(&conversation.project_id, &session)
            .await
        {
            Err(AppError::RunNotFound) => Ok(vec![]), // Backend predates guidance lookup.
            result => result,
        }
    }
    pub async fn intervene_selected(
        &self,
        id: &str,
        run: &str,
        message: &str,
        automatic: bool,
    ) -> Result<()> {
        if message.trim().is_empty() || message.encode_utf16().count() > 16384 {
            return Err(AppError::InvalidInput);
        }
        let _reservation = self.reserve_submission(id)?;
        if automatic && self.pending_chats.lock().unwrap().contains_key(id) {
            return Err(AppError::ChatAcceptanceUnconfirmed);
        }
        let conversation = self.conversations.get(id)?;
        let session = conversation
            .session_id
            .ok_or(AppError::GuidanceUnavailable)?;
        let api = self.api(&conversation.server_profile_id, true)?;
        if automatic {
            api.automatic_input(run, &conversation.project_id, &session, message)
                .await
        } else {
            api.input(run, &conversation.project_id, &session, message)
                .await
        }
    }
    pub async fn intervene(&self, server: &str, run: &str, message: &str) -> Result<()> {
        if message.trim().is_empty() || message.chars().count() > 16384 {
            return Err(AppError::InvalidInput);
        }
        let owner = self.runs.get(server, run)?;
        if owner.status.terminal() {
            return Err(AppError::Conflict);
        }
        self.api(server, true)?
            .input(run, &owner.project_id, &owner.session_id, message)
            .await
    }
    fn reserve_submission(&self, id: &str) -> Result<Submission<'_>> {
        if !self.submitting.lock().unwrap().insert(id.into()) {
            return Err(AppError::Busy);
        }
        Ok(Submission {
            ids: &self.submitting,
            id: id.into(),
        })
    }
    pub async fn submit_mode(&self, id: &str, message: &str, mode: RunMode) -> Result<RunView> {
        if message.trim().is_empty() {
            return Err(AppError::InvalidInput);
        }
        let _reservation = self.reserve_submission(id)?;
        let pending = self.pending_chats.lock().unwrap().get(id).cloned();
        if pending.is_none() {
            // Repair a previously accepted Session before permitting a new POST.
            if let Some(run) = self.runs.all().iter().find(|r| r.conversation_id == id) {
                self.conversations
                    .record_turn(id, &run.session_id, &run.prompt)?;
            }
        }
        let c = self.conversations.get(id)?;
        let api = self.api(&c.server_profile_id, true)?;
        let retrying = pending.is_some();
        let entry = if let Some(entry) = pending {
            if entry.project != c.project_id || entry.message != message || entry.mode != mode {
                return Err(AppError::ChatAcceptanceUnconfirmed);
            }
            // The original payload can predate the local binding to a Session.
            // Replaying its key must also replay its original Project, Session and mode.
            entry
        } else {
            let target = match &c.session_id {
                Some(session) => {
                    let summary = SessionHistoryService::new(api.clone())
                        .get_session(session)
                        .await?;
                    self.conversations
                        .open_session(&c.server_profile_id, &summary)?;
                    ConversationTarget::Existing(summary)
                }
                None => ConversationTarget::New {
                    project_id: c.project_id.clone(),
                },
            };
            let entry = PendingChat {
                project: target.project_id().into(),
                session: target.session_id().map(str::to_owned),
                message: message.into(),
                mode,
                key: uuid::Uuid::new_v4(),
            };
            self.pending_chats
                .lock()
                .unwrap()
                .insert(id.into(), entry.clone());
            entry
        };
        let recovered = if retrying {
            api.chat_receipt(&entry.project, entry.session.as_deref(), entry.key)
                .await
        } else {
            Ok(None)
        };
        let result = match recovered {
            Ok(Some(receipt)) => Ok(receipt),
            Ok(None) => {
                api.chat_with_key(
                    &entry.project,
                    entry.session.as_deref(),
                    &entry.message,
                    entry.mode,
                    entry.key,
                )
                .await
            }
            Err(error) => Err(error),
        };
        if !retrying
            && result.is_err()
            && !matches!(
                result,
                Err(AppError::ChatAcceptanceUnconfirmed | AppError::ChatReceiptExpired)
            )
        {
            self.pending_chats.lock().unwrap().remove(id);
        }
        let receipt = match result {
            Err(AppError::SessionProjectConflict) => {
                if let Some(session) = entry.session.as_deref() {
                    if let Ok(summary) = api.get_session(session).await {
                        let _ = self
                            .conversations
                            .open_session(&c.server_profile_id, &summary);
                    }
                }
                return Err(AppError::SessionProjectConflict);
            }
            result => result?,
        };
        if receipt.run_id.is_empty() || receipt.session_id.is_empty() || receipt.turn_id.is_empty()
        {
            return Err(AppError::InvalidResponse);
        }
        if entry
            .session
            .as_deref()
            .is_some_and(|id| id != receipt.session_id)
            || c.session_id
                .as_deref()
                .is_some_and(|id| id != receipt.session_id)
        {
            return Err(AppError::ChatAcceptanceUnconfirmed);
        }
        let run_id = receipt.run_id.clone();
        let session = receipt.session_id.clone();
        let mut projection =
            Projection::new(&c.server_profile_id, id, &entry.project, receipt, message);
        projection.mode = mode;
        let registered = if retrying {
            self.runs.register_recovered_chat(projection)?
        } else {
            self.runs.register(projection)?;
            true
        };
        // An accepted Run must remain trackable even if metadata persistence fails.
        let persisted = self.conversations.record_turn(id, &session, message);
        if registered {
            self.runs.subscribe(&c.server_profile_id, &run_id, api)?;
        }
        persisted?;
        self.pending_chats.lock().unwrap().remove(id);
        // Refresh once after acceptance; failure must not make an accepted POST look retryable.
        if let Ok(summary) = self.session_get(&c.server_profile_id, &session).await {
            let _ = self
                .conversations
                .open_session(&c.server_profile_id, &summary);
        }
        self.runs.get(&c.server_profile_id, &run_id)
    }
    pub fn delete_conversation(&self, id: &str) -> Result<()> {
        if self.submitting.lock().unwrap().contains(id)
            || self.runs.active().iter().any(|r| r.conversation_id == id)
        {
            return Err(AppError::Busy);
        }
        self.conversations.delete(id)?;
        self.pending_chats.lock().unwrap().remove(id);
        Ok(())
    }
    pub fn notifications(&self, enabled: bool) -> Result<()> {
        self.conversations.store.transact(|data| {
            data.notifications = enabled;
            Ok(())
        })
    }
}
#[derive(Clone)]
struct PendingChat {
    project: String,
    session: Option<String>,
    message: String,
    mode: RunMode,
    key: uuid::Uuid,
}

struct Submission<'a> {
    ids: &'a Mutex<HashSet<String>>,
    id: String,
}
impl Drop for Submission<'_> {
    fn drop(&mut self) {
        self.ids.lock().unwrap().remove(&self.id);
    }
}
