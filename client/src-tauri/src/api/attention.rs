use super::workspace::{result, segment};
use super::*;
use serde::Deserialize;
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Notice {
    id: String,
    project_id: String,
    session_id: String,
    run_id: Option<String>,
    kind: String,
    reference: String,
    message: String,
    status: String,
    created_at: String,
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Approval {
    id: String,
    project_id: String,
    session_id: String,
    run_id: String,
    tool: String,
    arguments_preview: String,
    status: String,
    expires_at: String,
    #[serde(default)]
    continuation_state: String,
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct InferenceReview {
    approval_id: String,
    #[serde(default)]
    inspection_verified: bool,
    destination: std::collections::BTreeMap<String, String>,
    messages: Vec<serde_json::Value>,
    tools: Vec<serde_json::Value>,
    content_fingerprint: String,
}

fn decision(approved: bool, continued: bool, reviewed: Option<String>) -> serde_json::Value {
    let mut body = serde_json::json!({"approved": approved});
    if continued {
        body["continueRun"] = true.into();
    }
    if let Some(digest) = reviewed {
        body["reviewedContentFingerprint"] = digest.into();
    }
    body
}

impl Notice {
    fn item(self, project: &str) -> Result<WorkspaceItem> {
        if self.project_id != project || self.id.is_empty() || self.session_id.is_empty() {
            return Err(AppError::InvalidResponse);
        }
        Ok(WorkspaceItem {
            id: Some(self.id),
            title: self.kind,
            fields: vec![
                ("Message".into(), self.message),
                ("Status".into(), self.status),
                ("Project".into(), self.project_id),
                ("Session".into(), self.session_id),
                ("Run".into(), self.run_id.unwrap_or_default()),
                ("Reference".into(), self.reference),
                ("Created".into(), self.created_at),
            ],
        })
    }
}
impl Approval {
    fn item(self, project: &str) -> Result<WorkspaceItem> {
        if self.project_id != project
            || self.id.is_empty()
            || self.session_id.is_empty()
            || self.run_id.is_empty()
        {
            return Err(AppError::InvalidResponse);
        }
        Ok(WorkspaceItem {
            id: Some(self.id),
            title: self.tool,
            fields: vec![
                ("Arguments".into(), self.arguments_preview),
                ("Status".into(), self.status),
                ("Project".into(), self.project_id),
                ("Session".into(), self.session_id),
                ("Run".into(), self.run_id),
                ("Expires".into(), self.expires_at),
                ("Continuation".into(), self.continuation_state),
            ],
        })
    }
}
impl HttpReiClient {
    pub(super) async fn attention_operation(
        &self,
        op: WorkspaceOperation,
    ) -> Result<WorkspaceResult> {
        match op {
            WorkspaceOperation::Attention { project_id } => {
                let rows: Vec<Notice> = Self::json(
                    self.request(
                        Method::GET,
                        &format!("/api/v1/projects/{}/attention", segment(&project_id)?),
                        true,
                    )?,
                    Operation::Resource,
                )
                .await?;
                if rows.len() > 256 {
                    return Err(AppError::InvalidResponse);
                }
                Ok(result(
                    "Inbox",
                    rows.into_iter()
                        .map(|row| row.item(&project_id))
                        .collect::<Result<Vec<_>>>()?,
                ))
            }
            WorkspaceOperation::AttentionAck { project_id, id } => {
                let row: Notice = Self::json(
                    self.request(
                        Method::POST,
                        &format!(
                            "/api/v1/projects/{}/attention/{}/ack",
                            segment(&project_id)?,
                            segment(&id)?
                        ),
                        true,
                    )?,
                    Operation::Resource,
                )
                .await?;
                if row.id != id || row.status != "ACKNOWLEDGED" {
                    return Err(AppError::InvalidResponse);
                }
                Ok(result(
                    "Notification acknowledged",
                    vec![row.item(&project_id)?],
                ))
            }
            WorkspaceOperation::Approvals { project_id } => {
                let rows: Vec<Approval> = Self::json(
                    self.request(
                        Method::GET,
                        &format!("/api/v1/projects/{}/approvals", segment(&project_id)?),
                        true,
                    )?,
                    Operation::Resource,
                )
                .await?;
                if rows.len() > 256 {
                    return Err(AppError::InvalidResponse);
                }
                Ok(result(
                    "Approvals",
                    rows.into_iter()
                        .map(|row| row.item(&project_id))
                        .collect::<Result<Vec<_>>>()?,
                ))
            }
            WorkspaceOperation::ApprovalInference { project_id, id } => {
                let response = Self::checked(
                    self.request(
                        Method::GET,
                        &format!(
                            "/api/v1/projects/{}/approvals/{}/inference",
                            segment(&project_id)?,
                            segment(&id)?,
                        ),
                        true,
                    )?
                    .timeout(Duration::from_secs(30)),
                    Operation::Resource,
                )
                .await?;
                let view: InferenceReview = Self::decode_json(response, 128 * 1024).await?;
                if !view.inspection_verified
                    || view.approval_id != id
                    || view.messages.is_empty()
                    || ![
                        "endpoint",
                        "provider",
                        "api",
                        "authentication",
                        "base_url",
                        "model",
                    ]
                    .iter()
                    .all(|k| view.destination.get(*k).is_some_and(|v| !v.is_empty()))
                    || view.content_fingerprint.len() != 64
                    || !view
                        .content_fingerprint
                        .bytes()
                        .all(|c| c.is_ascii_hexdigit())
                {
                    return Err(AppError::InvalidResponse);
                }
                let fields = vec![
                    ("Project".into(), project_id),
                    (
                        "Destination".into(),
                        serde_json::to_string_pretty(&view.destination)
                            .map_err(|_| AppError::InvalidResponse)?,
                    ),
                    (
                        "Input".into(),
                        serde_json::to_string_pretty(&view.messages)
                            .map_err(|_| AppError::InvalidResponse)?,
                    ),
                    (
                        "Tools".into(),
                        serde_json::to_string_pretty(&view.tools)
                            .map_err(|_| AppError::InvalidResponse)?,
                    ),
                    ("ContentFingerprint".into(), view.content_fingerprint),
                ];
                Ok(result(
                    "Inference export",
                    vec![WorkspaceItem {
                        id: Some(view.approval_id),
                        title: "Inference export".into(),
                        fields,
                    }],
                ))
            }
            WorkspaceOperation::ApprovalContinue {
                project_id,
                id,
                reviewed_content_fingerprint,
            } => {
                let row: Approval = Self::json(
                    self.request(
                        Method::POST,
                        &format!(
                            "/api/v1/projects/{}/approvals/{}/decision",
                            segment(&project_id)?,
                            segment(&id)?
                        ),
                        true,
                    )?
                    .json(&decision(true, true, reviewed_content_fingerprint)),
                    Operation::Resource,
                )
                .await?;
                if row.id != id || !matches!(row.status.as_str(), "APPROVED" | "CONSUMED") {
                    return Err(AppError::InvalidResponse);
                }
                Ok(result(
                    "Approval continuation accepted",
                    vec![row.item(&project_id)?],
                ))
            }
            WorkspaceOperation::ApprovalDecision {
                project_id,
                id,
                approved,
                reviewed_content_fingerprint,
            } => {
                let row: Approval = Self::json(
                    self.request(
                        Method::POST,
                        &format!(
                            "/api/v1/projects/{}/approvals/{}/decision",
                            segment(&project_id)?,
                            segment(&id)?
                        ),
                        true,
                    )?
                    .json(&decision(
                        approved,
                        false,
                        reviewed_content_fingerprint,
                    )),
                    Operation::Resource,
                )
                .await?;
                if row.id != id || row.status != (if approved { "APPROVED" } else { "DENIED" }) {
                    return Err(AppError::InvalidResponse);
                }
                Ok(result("Approval decision", vec![row.item(&project_id)?]))
            }
            _ => Err(AppError::InvalidInput),
        }
    }
}
