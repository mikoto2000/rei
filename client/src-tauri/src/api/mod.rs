use crate::{domain::*, ports::*};
use async_trait::async_trait;
use futures_util::StreamExt;
use reqwest::{Client, Method, Response};
use serde::de::DeserializeOwned;
use std::time::Duration;
mod artifacts;
mod attention;
mod autonomous;
mod background;
mod checkpoints;
mod dependencies;
mod goals;
mod history;
mod llm;
mod run_diagnostics;
mod schedules;
mod stateful;
mod tasks;
#[cfg(test)]
mod tls_tests;
mod workflow;
mod workspace;
use history::*;

const RESOURCE_JSON_LIMIT: usize = 8 * 1024 * 1024;
const HISTORY_JSON_LIMIT: usize = 64 * 1024 * 1024;
const RUN_RECEIPT_JSON_LIMIT: usize = 1024 * 1024;

pub struct HttpReiClient {
    client: Client,
    base_url: String,
    credential: Option<Secret>,
}
impl HttpReiClient {
    pub fn new(base_url: &str, credential: Option<Secret>) -> Result<Self> {
        let profile = ServerProfile::new("validation", base_url)?;
        // reqwest 0.12's rustls-tls used Mozilla roots. 0.13 defaults to the OS
        // verifier, so select the same trust policy explicitly on every platform.
        let roots = webpki_root_certs::TLS_SERVER_ROOT_CERTS
            .iter()
            .map(|certificate| reqwest::Certificate::from_der(certificate.as_ref()))
            .collect::<std::result::Result<Vec<_>, _>>()
            .map_err(|_| AppError::InvalidInput)?;
        let client = Self::http_client(roots)?;
        Ok(Self {
            client,
            base_url: profile.base_url,
            credential,
        })
    }
    fn http_client(roots: impl IntoIterator<Item = reqwest::Certificate>) -> Result<Client> {
        Client::builder()
            .tls_backend_rustls()
            .tls_certs_only(roots)
            .redirect(reqwest::redirect::Policy::none())
            .connect_timeout(Duration::from_secs(10))
            .build()
            .map_err(|_| AppError::InvalidInput)
    }
    fn request(
        &self,
        method: Method,
        path: &str,
        authenticated: bool,
    ) -> Result<reqwest::RequestBuilder> {
        let request = self
            .client
            .request(method, format!("{}{path}", self.base_url));
        if !authenticated {
            return Ok(request);
        }
        let secret = self
            .credential
            .as_ref()
            .ok_or(AppError::AuthenticationFailed)?;
        Ok(request.bearer_auth(secret.expose()))
    }
    async fn send(request: reqwest::RequestBuilder) -> Result<Response> {
        request.send().await.map_err(|error| {
            if error.is_timeout() {
                AppError::RequestTimeout
            } else if error.is_builder() {
                AppError::InvalidInput
            } else {
                AppError::ServerUnreachable
            }
        })
    }
    async fn checked(request: reqwest::RequestBuilder, op: Operation) -> Result<Response> {
        let response = Self::send(request).await?;
        if !response.status().is_success() {
            return Err(http_error(response.status().as_u16(), op));
        }
        Ok(response)
    }
    async fn json<T: DeserializeOwned>(
        request: reqwest::RequestBuilder,
        op: Operation,
    ) -> Result<T> {
        Self::json_with_timeout(request, op, Duration::from_secs(30)).await
    }
    async fn json_with_timeout<T: DeserializeOwned>(
        request: reqwest::RequestBuilder,
        op: Operation,
        timeout: Duration,
    ) -> Result<T> {
        if timeout.is_zero() || timeout > Duration::from_secs(180) {
            return Err(AppError::InvalidInput);
        }
        let response = Self::checked(request.timeout(timeout), op).await?;
        if matches!(op, Operation::Resource)
            && (response.status() != reqwest::StatusCode::OK
                || !response
                    .headers()
                    .get("content-type")
                    .and_then(|v| v.to_str().ok())
                    .unwrap_or("")
                    .starts_with("application/json"))
        {
            return Err(AppError::InvalidResponse);
        }
        let limit = match op {
            Operation::Sessions | Operation::Session => HISTORY_JSON_LIMIT,
            Operation::Run | Operation::Chat => RUN_RECEIPT_JSON_LIMIT,
            _ => RESOURCE_JSON_LIMIT,
        };
        Self::decode_json(response, limit).await
    }
    async fn decode_json<T: DeserializeOwned>(response: Response, limit: usize) -> Result<T> {
        if response
            .content_length()
            .is_some_and(|size| size > limit as u64)
        {
            return Err(AppError::InvalidResponse);
        }
        let mut stream = response.bytes_stream();
        let mut bytes = Vec::new();
        while let Some(chunk) = stream.next().await {
            let chunk = chunk.map_err(|error| {
                if error.is_timeout() {
                    AppError::RequestTimeout
                } else {
                    AppError::InvalidResponse
                }
            })?;
            if chunk.len() > limit - bytes.len() {
                return Err(AppError::InvalidResponse);
            }
            bytes.extend_from_slice(&chunk);
        }
        serde_json::from_slice(&bytes).map_err(|_| AppError::InvalidResponse)
    }
    async fn send_input(
        &self,
        run: &str,
        project: &str,
        session: &str,
        message: &str,
        automatic: bool,
    ) -> Result<()> {
        let request = self.request(Method::POST, &Self::run_path(run, "/input")?, true)?;
        let request = if automatic {
            request.query(&[("automatic", true)])
        } else {
            request
        };
        let response = Self::checked(
            request
                .json(
                    &serde_json::json!({"projectId":project,"sessionId":session,"message":message}),
                )
                .timeout(Duration::from_secs(30)),
            Operation::Guidance,
        )
        .await
        .map_err(|error| match error {
            AppError::RequestTimeout
            | AppError::ServerUnreachable
            | AppError::UnexpectedServerError => AppError::GuidanceAcceptanceUnconfirmed,
            other => other,
        })?;
        if response.status() != reqwest::StatusCode::ACCEPTED {
            return Err(AppError::GuidanceAcceptanceUnconfirmed);
        }
        Ok(())
    }
    fn run_path(run: &str, suffix: &str) -> Result<String> {
        if run.is_empty() || !run.chars().all(|c| c.is_ascii_alphanumeric() || c == '-') {
            return Err(AppError::InvalidInput);
        }
        Ok(format!("/api/v1/runs/{run}{suffix}"))
    }
}
#[async_trait]
impl ReiClient for HttpReiClient {
    async fn workflow_definitions(
        &self,
        project: &str,
        session: Option<&str>,
    ) -> Result<Vec<WorkflowDefinition>> {
        self.workflow_definitions(project, session).await
    }
    async fn workflow_propose(
        &self,
        project: &str,
        session: Option<&str>,
        purpose: &str,
    ) -> Result<WorkflowDefinition> {
        self.workflow_propose(project, session, purpose).await
    }
    async fn workflow_save(
        &self,
        project: &str,
        session: Option<&str>,
        source: &str,
    ) -> Result<WorkflowDefinition> {
        self.workflow_save(project, session, source).await
    }
    async fn workflow_approve(&self, id: &str, by: &str) -> Result<WorkflowDefinition> {
        self.workflow_approve(id, by).await
    }
    async fn workflow_reject(&self, id: &str, by: &str) -> Result<WorkflowDefinition> {
        self.workflow_reject(id, by).await
    }
    async fn workflow_run(&self, id: &str, session: Option<&str>) -> Result<WorkflowRun> {
        self.workflow_run(id, session).await
    }
    async fn workflow_runs(
        &self,
        project: &str,
        session: Option<&str>,
    ) -> Result<Vec<WorkflowRun>> {
        self.workflow_runs(project, session).await
    }
    async fn workflow_run_get(&self, id: &str) -> Result<WorkflowRun> {
        self.workflow_run_get(id).await
    }
    async fn workflow_retry(&self, id: &str) -> Result<WorkflowRun> {
        self.workflow_retry(id).await
    }
    async fn workflow_cancel(&self, id: &str) -> Result<WorkflowRun> {
        self.workflow_cancel(id).await
    }
    async fn run_diagnostic_list(
        &self,
        project: &str,
        session: Option<&str>,
    ) -> Result<RunDiagnosticList> {
        self.diagnostic_list(project, session).await
    }

    async fn run_diagnostic_detail(
        &self,
        project: &str,
        session: Option<&str>,
        run: &str,
    ) -> Result<RunDiagnosticDetail> {
        self.diagnostic_detail(project, session, run).await
    }
    async fn llm_endpoints(&self) -> Result<Vec<LlmEndpoint>> {
        self.connection_endpoints().await
    }
    async fn llm_select(&self, endpoint: &str) -> Result<LlmEndpoint> {
        self.connection_select(endpoint).await
    }
    async fn llm_models(&self) -> Result<LlmModels> {
        self.connection_models().await
    }
    async fn llm_select_model(&self, endpoint: &str, model: &str) -> Result<LlmModels> {
        self.connection_select_model(endpoint, model).await
    }
    async fn list_artifacts(&self, query: ArtifactQuery) -> Result<ArtifactPage> {
        self.artifacts_list(query).await
    }
    async fn get_artifact(
        &self,
        project: &str,
        session: Option<&str>,
        id: &str,
    ) -> Result<DeliveryArtifact> {
        self.artifact_get(project, session, id).await
    }
    async fn artifact_content(&self, item: &DeliveryArtifact) -> Result<Vec<u8>> {
        self.artifact_bytes(item).await
    }
    async fn list_tasks(&self, query: TaskQuery) -> Result<TaskPage> {
        self.task_list(query).await
    }
    async fn get_task(
        &self,
        project: &str,
        session: Option<&str>,
        id: &str,
    ) -> Result<ManagedTask> {
        self.task_get(project, session, id).await
    }
    async fn submit_task(
        &self,
        project: &str,
        session: Option<&str>,
        message: &str,
    ) -> Result<ManagedTask> {
        self.task_submit(project, session, message).await
    }
    async fn control_task(&self, control: TaskControl<'_>) -> Result<ManagedTask> {
        self.task_control(control).await
    }
    async fn resume_checkpoint(
        &self,
        project: &str,
        task: &str,
        expected_revision: u64,
    ) -> Result<CheckpointReceipt> {
        self.saved_checkpoint_run(project, task, Some(expected_revision))
            .await
    }
    async fn goal_snapshot(&self, project: &str, goal: &str) -> Result<RunSnapshot> {
        self.saved_goal_snapshot(project, goal).await
    }
    async fn schedule_snapshot(&self, project: &str, schedule: &str) -> Result<RunSnapshot> {
        self.saved_schedule_snapshot(project, schedule).await
    }
    async fn checkpoint_run(&self, project: &str, task: &str) -> Result<CheckpointReceipt> {
        self.saved_checkpoint_run(project, task, None).await
    }
    async fn background(
        &self,
        project: &str,
        operation: BackgroundOperation,
    ) -> Result<BackgroundReceipt> {
        self.submit_background(project, operation).await
    }
    async fn workspace(&self, operation: WorkspaceOperation) -> Result<WorkspaceResult> {
        self.workspace_operation(operation).await
    }
    async fn list_sessions(
        &self,
        project: Option<&str>,
        query: HistoryQuery,
    ) -> Result<Page<SessionSummary>> {
        let request = self.history_request("/api/v1/sessions", &query)?;
        let request = if let Some(project) = project {
            request.query(&[("projectId", project)])
        } else {
            request
        };
        let response: SessionPageResponse = Self::json(request, Operation::Sessions)
            .await
            .map_err(|error| history_error(error, &query))?;
        response.into_domain(query.limit)
    }
    async fn get_session(&self, session: &str) -> Result<SessionSummary> {
        let response: SessionResponse = Self::json(
            self.request(Method::GET, &session_path(session, "")?, true)?,
            Operation::Session,
        )
        .await?;
        let model = response.into_domain()?;
        if model.session_id != session {
            return Err(AppError::InvalidResponse);
        }
        Ok(model)
    }
    async fn list_session_turns(
        &self,
        session: &str,
        query: HistoryQuery,
    ) -> Result<Page<ConversationTurn>> {
        let response: TurnPageResponse = Self::json(
            self.history_request(&session_path(session, "/turns")?, &query)?,
            Operation::Session,
        )
        .await
        .map_err(|error| history_error(error, &query))?;
        response.into_domain(session, query.limit)
    }
    async fn health(&self) -> Result<()> {
        Self::checked(
            self.request(Method::GET, "/actuator/health", false)?
                .timeout(Duration::from_secs(10)),
            Operation::Health,
        )
        .await?;
        Ok(())
    }
    async fn projects(&self) -> Result<Vec<Project>> {
        Self::json(
            self.request(Method::GET, "/api/v1/projects", true)?,
            Operation::Projects,
        )
        .await
    }
    async fn chat(
        &self,
        project: &str,
        session: Option<&str>,
        message: &str,
    ) -> Result<ChatReceipt> {
        self.chat_mode(project, session, message, RunMode::Exclusive)
            .await
    }
    async fn chat_mode(
        &self,
        project: &str,
        session: Option<&str>,
        message: &str,
        mode: RunMode,
    ) -> Result<ChatReceipt> {
        self.chat_with_key(project, session, message, mode, uuid::Uuid::new_v4())
            .await
    }
    async fn chat_with_key(
        &self,
        project: &str,
        session: Option<&str>,
        message: &str,
        mode: RunMode,
        key: uuid::Uuid,
    ) -> Result<ChatReceipt> {
        let mut body = serde_json::json!({"projectId":project,"message":message});
        if mode != RunMode::Exclusive {
            body["mode"] = serde_json::to_value(mode).map_err(|_| AppError::InvalidInput)?;
        }
        if let Some(session) = session {
            body["sessionId"] = session.into();
        }
        let response = Self::checked(
            self.request(Method::POST, "/api/v1/chat", true)?
                .header("Idempotency-Key", key.to_string())
                .json(&body)
                .timeout(Duration::from_secs(30)),
            Operation::Chat,
        )
        .await;
        let receipt = match response {
            Ok(response) if response.status() == reqwest::StatusCode::ACCEPTED => {
                Self::decode_json::<ChatReceipt>(response, RUN_RECEIPT_JSON_LIMIT)
                    .await
                    .ok()
                    .filter(|receipt| {
                        !receipt.run_id.is_empty()
                            && !receipt.session_id.is_empty()
                            && !receipt.turn_id.is_empty()
                            && session.is_none_or(|id| id == receipt.session_id)
                    })
            }
            Ok(_)
            | Err(
                AppError::ServerUnreachable
                | AppError::RequestTimeout
                | AppError::UnexpectedServerError,
            ) => None,
            Err(AppError::SessionNotFound) if session.is_none() => {
                return Err(AppError::ProjectNotFound);
            }
            Err(error) => return Err(error),
        };
        if let Some(receipt) = receipt {
            return Ok(receipt);
        }
        self.chat_receipt(project, session, key)
            .await?
            .ok_or(AppError::ChatAcceptanceUnconfirmed)
    }
    async fn chat_receipt(
        &self,
        project: &str,
        session: Option<&str>,
        key: uuid::Uuid,
    ) -> Result<Option<ChatReceipt>> {
        let snapshot: RunSnapshot = match Self::json(
            self.request(Method::GET, &format!("/api/v1/chat/receipts/{key}"), true)?,
            Operation::Chat,
        )
        .await
        {
            Ok(snapshot) => snapshot,
            Err(AppError::SessionNotFound) => return Ok(None), // This key is not recorded.
            Err(error @ AppError::ChatReceiptExpired) => return Err(error),
            Err(_) => return Err(AppError::ChatAcceptanceUnconfirmed),
        };
        if snapshot.project_id != project
            || snapshot.run_id.is_empty()
            || snapshot.session_id.is_empty()
            || snapshot.turn_id.is_empty()
            || session.is_some_and(|id| id != snapshot.session_id)
        {
            return Err(AppError::ChatAcceptanceUnconfirmed);
        }
        Ok(Some(ChatReceipt {
            run_id: snapshot.run_id,
            session_id: snapshot.session_id,
            turn_id: snapshot.turn_id,
        }))
    }
    async fn run(&self, run: &str) -> Result<RunSnapshot> {
        Self::json(
            self.request(Method::GET, &Self::run_path(run, "")?, true)?,
            Operation::Run,
        )
        .await
    }
    async fn intervention_targets(&self, project: &str, session: &str) -> Result<Vec<String>> {
        Self::json(
            self.request(Method::GET, "/api/v1/runs/input-targets", true)?
                .query(&[("projectId", project), ("sessionId", session)]),
            Operation::Run,
        )
        .await
    }
    async fn input(&self, run: &str, project: &str, session: &str, message: &str) -> Result<()> {
        self.send_input(run, project, session, message, false).await
    }
    async fn automatic_input(
        &self,
        run: &str,
        project: &str,
        session: &str,
        message: &str,
    ) -> Result<()> {
        self.send_input(run, project, session, message, true).await
    }
    async fn cancel(&self, run: &str) -> Result<RunSnapshot> {
        Ok(self.cancel_receipt(run).await?.snapshot)
    }
    async fn cancel_receipt(&self, run: &str) -> Result<CancelReceipt> {
        let response = Self::checked(
            self.request(Method::POST, &Self::run_path(run, "/cancel")?, true)?
                .timeout(Duration::from_secs(30)),
            Operation::Run,
        )
        .await?;
        let accepted = response.status() == reqwest::StatusCode::ACCEPTED;
        if !accepted && response.status() != reqwest::StatusCode::OK {
            return Err(AppError::InvalidResponse);
        }
        let snapshot = Self::decode_json(response, RUN_RECEIPT_JSON_LIMIT).await?;
        Ok(CancelReceipt { accepted, snapshot })
    }
    async fn events(&self, run: &str, last: Option<u64>) -> Result<ByteStream> {
        let mut request = self
            .request(Method::GET, &Self::run_path(run, "/events")?, true)?
            .header("Accept", "text/event-stream");
        if let Some(last) = last {
            request = request.header("Last-Event-ID", last.to_string());
        }
        let response = tokio::time::timeout(
            Duration::from_secs(15),
            Self::checked(request, Operation::Stream),
        )
        .await
        .map_err(|_| AppError::StreamDisconnected)??;
        if !response
            .headers()
            .get("content-type")
            .and_then(|h| h.to_str().ok())
            .unwrap_or("")
            .starts_with("text/event-stream")
        {
            return Err(AppError::InvalidResponse);
        }
        Ok(Box::pin(response.bytes_stream().map(|bytes| {
            bytes
                .map(|b| b.to_vec())
                .map_err(|_| AppError::StreamDisconnected)
        })))
    }
}
