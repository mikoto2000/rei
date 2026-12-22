use super::workspace::{result, segment};
use super::*;
use reqwest::StatusCode;
use serde::Deserialize;
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Goal {
    id: String,
    project_id: String,
    session_id: String,
    objective: String,
    status: String,
    current_run_id: Option<String>,
    stop_target: Option<StopTarget>,
    latest_stop: Option<SavedStopReceipt>,
    reason: String,
    max_runs: u32,
    max_llm_calls: u32,
    attempts: u32,
    llm_calls_used: u32,
    criteria: Vec<Criterion>,
}
#[derive(Deserialize, serde::Serialize)]
#[serde(rename_all = "camelCase")]
struct Criterion {
    relative_file: String,
    sha256: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    json_pointer: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    expected_json: Option<String>,
}
#[derive(Deserialize)]
struct Inspection {
    goal: Goal,
    verification: Verification,
}
#[derive(Deserialize)]
struct Verification {
    satisfied: bool,
    reason: String,
}
#[derive(Deserialize)]
struct History {
    history: Vec<serde_json::Value>,
    attempts: Vec<serde_json::Value>,
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct StopReceipt {
    request_id: uuid::Uuid,
    target: Option<StopTarget>,
    acceptance: String,
    saved_goal_state: Option<String>,
    request_result: Option<String>,
    run_state: String,
    external_state: String,
    diagnostic: Option<String>,
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct StopTarget {
    generation: u64,
    run_id: Option<String>,
}

impl StopReceipt {
    fn validate_post(
        &self,
        status: StatusCode,
        submitted: Option<&serde_json::Value>,
    ) -> Result<()> {
        let result = self.request_result.as_deref();
        let valid = match status {
            StatusCode::OK => {
                self.acceptance == "ACCEPTED" && matches!(result, Some("CANCELLED" | "RECONCILED"))
            }
            StatusCode::ACCEPTED => {
                matches!(self.acceptance.as_str(), "ACCEPTED" | "UNCONFIRMED") && result.is_none()
            }
            StatusCode::CONFLICT => self.acceptance == "REJECTED" && result.is_none(),
            _ => false,
        };
        if !valid {
            return Err(AppError::InvalidResponse);
        }
        if let Some(submitted) = submitted {
            let target = self.target.as_ref().ok_or(AppError::InvalidResponse)?;
            if submitted["requestId"].as_str() != Some(self.request_id.to_string().as_str())
                || submitted["generation"].as_u64() != Some(target.generation)
                || submitted["runId"].as_str() != target.run_id.as_deref()
            {
                return Err(AppError::InvalidResponse);
            }
        }
        Ok(())
    }
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SavedStopReceipt {
    request_id: uuid::Uuid,
    target: StopTarget,
    request_result: Option<String>,
}
fn append_stop_target(fields: &mut Vec<(String, String)>, target: StopTarget) {
    fields.extend([
        (
            "Stop request generation".into(),
            target.generation.to_string(),
        ),
        ("Stop request Run".into(), target.run_id.unwrap_or_default()),
    ]);
}
impl Goal {
    fn validate(&self, project: &str, id: Option<&str>) -> Result<()> {
        if self.project_id != project
            || self.id.is_empty()
            || self.session_id.is_empty()
            || id.is_some_and(|id| id != self.id)
            || self.criteria.is_empty()
            || self.criteria.len() > 16
            || !(1..=10).contains(&self.max_runs)
            || !(1..=100).contains(&self.max_llm_calls)
            || self.attempts > self.max_runs
            || self.llm_calls_used > self.max_llm_calls
            || ![
                "READY",
                "RUNNING",
                "WAITING_APPROVAL",
                "BLOCKED",
                "FAILED",
                "PAUSED",
                "COMPLETED",
                "CANCELLED",
            ]
            .contains(&self.status.as_str())
        {
            return Err(AppError::InvalidResponse);
        }
        Ok(())
    }
    fn item(self) -> WorkspaceItem {
        let mut item = WorkspaceItem {
            id: Some(self.id),
            title: self.objective,
            fields: vec![
                ("Project".into(), self.project_id),
                ("Session".into(), self.session_id),
                ("Status".into(), self.status),
                ("Run".into(), self.current_run_id.unwrap_or_default()),
                ("Reason".into(), self.reason),
                (
                    "Runs".into(),
                    format!("{} / {}", self.attempts, self.max_runs),
                ),
                (
                    "LLM calls".into(),
                    format!("{} / {}", self.llm_calls_used, self.max_llm_calls),
                ),
                (
                    "Criteria".into(),
                    serde_json::to_string_pretty(&self.criteria).unwrap_or_default(),
                ),
            ],
        };
        if let Some(target) = self.stop_target {
            item.fields.extend([
                ("Stop generation".into(), target.generation.to_string()),
                ("Stop Run".into(), target.run_id.unwrap_or_default()),
            ]);
        }
        if let Some(receipt) = self.latest_stop {
            item.fields.extend([
                ("Stop request".into(), receipt.request_id.to_string()),
                ("Stop acceptance".into(), "ACCEPTED".into()),
                (
                    "Stop result".into(),
                    receipt.request_result.unwrap_or_else(|| "PENDING".into()),
                ),
            ]);
            append_stop_target(&mut item.fields, receipt.target);
        }
        item
    }
}
impl HttpReiClient {
    pub(super) async fn saved_goal_snapshot(&self, project: &str, id: &str) -> Result<RunSnapshot> {
        let goal: Goal = Self::json(
            self.request(
                Method::GET,
                &format!(
                    "/api/v1/projects/{}/goals/{}",
                    segment(project)?,
                    segment(id)?
                ),
                true,
            )?,
            Operation::Resource,
        )
        .await?;
        goal.validate(project, Some(id))?;
        let run = goal
            .current_run_id
            .as_deref()
            .filter(|id| !id.is_empty())
            .ok_or(AppError::RunNotFound)?;
        let snapshot = self.run(run).await?;
        if snapshot.run_id != run
            || snapshot.project_id != project
            || snapshot.session_id != goal.session_id
        {
            return Err(AppError::InvalidResponse);
        }
        Ok(snapshot)
    }
    pub(super) async fn goal_operation(&self, op: WorkspaceOperation) -> Result<WorkspaceResult> {
        if let WorkspaceOperation::Goals { project_id } = op {
            let rows: Vec<Goal> = Self::json(
                self.request(
                    Method::GET,
                    &format!("/api/v1/projects/{}/goals", segment(&project_id)?),
                    true,
                )?,
                Operation::Resource,
            )
            .await?;
            if rows.len() > 256 {
                return Err(AppError::InvalidResponse);
            }
            for row in &rows {
                row.validate(&project_id, None)?;
            }
            return Ok(result("Goals", rows.into_iter().map(Goal::item).collect()));
        }
        let (project, id, action, body) = match op {
            WorkspaceOperation::Goal { project_id, id } => (project_id, id, "", None),
            WorkspaceOperation::GoalHistory { project_id, id } => (project_id, id, "history", None),
            WorkspaceOperation::GoalVerify { project_id, id } => (project_id, id, "verify", None),
            WorkspaceOperation::GoalRun { project_id, id } => (project_id, id, "run", None),
            WorkspaceOperation::GoalCancel { project_id, id } => (project_id, id, "cancel", None),
            WorkspaceOperation::GoalCancelAt {
                project_id,
                id,
                request_id,
                generation,
                run_id,
            } => (
                project_id,
                id,
                "cancel",
                Some(
                    serde_json::json!({"requestId":request_id,"generation":generation,"runId":run_id}),
                ),
            ),
            WorkspaceOperation::GoalStopStatus {
                project_id,
                id,
                request_id,
            } => (
                project_id,
                id,
                "stop-status",
                Some(serde_json::json!({"requestId":request_id})),
            ),
            WorkspaceOperation::GoalReconcile {
                project_id,
                id,
                expected_run_id,
                expected_generation,
                acknowledge_uncertain_side_effects,
            } => {
                if !acknowledge_uncertain_side_effects || expected_run_id.trim().is_empty() {
                    return Err(AppError::InvalidInput);
                }
                (
                    project_id,
                    id,
                    "reconcile",
                    Some(
                        serde_json::json!({"expectedRunId":expected_run_id,"expectedGeneration":expected_generation,"acknowledgeUncertainSideEffects":true}),
                    ),
                )
            }
            _ => return Err(AppError::InvalidInput),
        };
        let base = format!(
            "/api/v1/projects/{}/goals/{}",
            segment(&project)?,
            segment(&id)?
        );
        if action == "history" {
            let owner: Goal =
                Self::json(self.request(Method::GET, &base, true)?, Operation::Resource).await?;
            owner.validate(&project, Some(&id))?;
            let history: History = Self::json(
                self.request(Method::GET, &format!("{base}/history"), true)?,
                Operation::Resource,
            )
            .await?;
            if history.history.len() > 256 || history.attempts.len() > 10 {
                return Err(AppError::InvalidResponse);
            }
            let mut item = owner.item();
            item.fields.push((
                "History".into(),
                serde_json::to_string_pretty(&history.history).unwrap_or_default(),
            ));
            item.fields.push((
                "Attempts".into(),
                serde_json::to_string_pretty(&history.attempts).unwrap_or_default(),
            ));
            return Ok(result("Goal history", vec![item]));
        }
        let status_request = if action == "stop-status" {
            Some(
                body.as_ref()
                    .and_then(|body| body["requestId"].as_str())
                    .ok_or(AppError::InvalidInput)?,
            )
        } else {
            None
        };
        let mut request = self.request(
            if action.is_empty() || status_request.is_some() {
                Method::GET
            } else {
                Method::POST
            },
            &if let Some(request) = status_request {
                format!("{base}/stops/{request}")
            } else if action.is_empty() {
                base
            } else {
                format!("{base}/{action}")
            },
            true,
        )?;
        if let Some(body) = body.as_ref().filter(|_| status_request.is_none()) {
            request = request.json(body);
        }
        if action == "verify" {
            let inspection: Inspection = Self::json(request, Operation::Resource).await?;
            inspection.goal.validate(&project, Some(&id))?;
            let mut item = inspection.goal.item();
            item.fields.push((
                "Satisfied".into(),
                inspection.verification.satisfied.to_string(),
            ));
            item.fields
                .push(("Verification".into(), inspection.verification.reason));
            return Ok(result("Goal verification", vec![item]));
        }
        if action == "cancel" || status_request.is_some() {
            let (post_status, response) = if action == "cancel" {
                let (status, value) = Self::goal_stop_response(request).await?;
                (Some(status), value)
            } else {
                (None, Self::json(request, Operation::Resource).await?)
            };
            let receipt = if status_request.is_some() {
                Some(&response)
            } else {
                response.get("stop")
            };
            if let Some(stop) = receipt {
                let stop: StopReceipt =
                    serde_json::from_value(stop.clone()).map_err(|_| AppError::InvalidResponse)?;
                if status_request.is_some_and(|expected| stop.request_id.to_string() != expected) {
                    return Err(AppError::InvalidResponse);
                }
                if let Some(status) = post_status {
                    stop.validate_post(status, body.as_ref())?;
                }
                let mut item = if response.get("id").is_some() {
                    let goal: Goal =
                        serde_json::from_value(response).map_err(|_| AppError::InvalidResponse)?;
                    goal.validate(&project, Some(&id))?;
                    goal.item()
                } else {
                    WorkspaceItem {
                        id: Some(id),
                        title: "Goal stop".into(),
                        fields: vec![("Project".into(), project)],
                    }
                };
                item.fields.extend([
                    ("Stop request".into(), stop.request_id.to_string()),
                    ("Stop acceptance".into(), stop.acceptance),
                    (
                        "Saved Goal state".into(),
                        stop.saved_goal_state.unwrap_or_default(),
                    ),
                    (
                        "Stop result".into(),
                        stop.request_result.unwrap_or_else(|| "PENDING".into()),
                    ),
                    ("Original Run state".into(), stop.run_state),
                    ("External state".into(), stop.external_state),
                    (
                        "Stop diagnostic".into(),
                        stop.diagnostic.unwrap_or_default(),
                    ),
                ]);
                if let Some(target) = stop.target {
                    append_stop_target(&mut item.fields, target);
                }
                return Ok(result("Goal stop", vec![item]));
            }
            if post_status == Some(StatusCode::CONFLICT) {
                return Err(AppError::Conflict);
            }
            if post_status != Some(StatusCode::OK) || body.is_some() {
                return Err(AppError::InvalidResponse);
            }
            let goal: Goal =
                serde_json::from_value(response).map_err(|_| AppError::InvalidResponse)?;
            goal.validate(&project, Some(&id))?;
            if goal.status != "CANCELLED" {
                return Err(AppError::InvalidResponse);
            }
            return Ok(result("Goal", vec![goal.item()]));
        }
        let goal: Goal = Self::json(request, Operation::Resource).await?;
        goal.validate(&project, Some(&id))?;
        if action == "reconcile" {
            // A paused Goal can still display the Run from its previous generation.
            let expected = body
                .as_ref()
                .and_then(|body| body["expectedRunId"].as_str())
                .ok_or(AppError::InvalidResponse)?;
            if goal.status != "PAUSED"
                || (expected != "none" && goal.current_run_id.as_deref() != Some(expected))
            {
                return Err(AppError::InvalidResponse);
            }
        }
        Ok(result("Goal", vec![goal.item()]))
    }

    async fn goal_stop_response(
        request: reqwest::RequestBuilder,
    ) -> Result<(StatusCode, serde_json::Value)> {
        let response = Self::send(request.timeout(Duration::from_secs(30))).await?;
        let status = response.status();
        match status {
            StatusCode::OK | StatusCode::ACCEPTED | StatusCode::CONFLICT => {}
            other if other.is_success() => return Err(AppError::InvalidResponse),
            other => return Err(http_error(other.as_u16(), Operation::Resource)),
        }
        let is_json = response
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|header| header.to_str().ok())
            .and_then(|value| value.split(';').next())
            .is_some_and(|media_type| media_type.trim().eq_ignore_ascii_case("application/json"));
        if !is_json {
            return Err(AppError::InvalidResponse);
        }
        Ok((
            status,
            Self::decode_json(response, RESOURCE_JSON_LIMIT).await?,
        ))
    }
}
