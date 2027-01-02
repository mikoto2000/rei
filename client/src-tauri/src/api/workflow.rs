use super::*;
use serde_json::json;
impl HttpReiClient {
    pub(super) async fn workflow_definitions(
        &self,
        project: &str,
        session: Option<&str>,
    ) -> Result<Vec<WorkflowDefinition>> {
        let mut request = self
            .request(Method::GET, "/api/v1/workflows/definitions", true)?
            .query(&[("projectId", project)]);
        if let Some(session) = session {
            request = request.query(&[("sessionId", session)]);
        }
        Self::json(request, Operation::Resource).await
    }
    pub(super) async fn workflow_propose(
        &self,
        project: &str,
        session: Option<&str>,
        purpose: &str,
    ) -> Result<WorkflowDefinition> {
        Self::json(self.request(Method::POST, "/api/v1/workflows/definitions", true)?.json(&json!({"projectId":project,"sessionId":session,"purpose":purpose,"createdBy":"llm"})), Operation::Resource).await
    }
    pub(super) async fn workflow_save(
        &self,
        project: &str,
        session: Option<&str>,
        source_json: &str,
    ) -> Result<WorkflowDefinition> {
        Self::json(self.request(Method::POST, "/api/v1/workflows/definitions", true)?.json(&json!({"projectId":project,"sessionId":session,"sourceJson":source_json,"createdBy":"user"})), Operation::Resource).await
    }
    pub(super) async fn workflow_approve(&self, id: &str, by: &str) -> Result<WorkflowDefinition> {
        let path = format!("/api/v1/workflows/definitions/{id}/approve");
        Self::json(
            self.request(Method::POST, &path, true)?
                .json(&json!({"by":by})),
            Operation::Resource,
        )
        .await
    }
    pub(super) async fn workflow_reject(&self, id: &str, by: &str) -> Result<WorkflowDefinition> {
        let path = format!("/api/v1/workflows/definitions/{id}/reject");
        Self::json(
            self.request(Method::POST, &path, true)?
                .json(&json!({"by":by})),
            Operation::Resource,
        )
        .await
    }
    pub(super) async fn workflow_run(
        &self,
        id: &str,
        session: Option<&str>,
    ) -> Result<WorkflowRun> {
        let path = format!("/api/v1/workflows/definitions/{id}/run");
        Self::json(
            self.request(Method::POST, &path, true)?
                .json(&json!({"sessionId":session})),
            Operation::Resource,
        )
        .await
    }
    pub(super) async fn workflow_runs(
        &self,
        project: &str,
        session: Option<&str>,
    ) -> Result<Vec<WorkflowRun>> {
        let mut request = self
            .request(Method::GET, "/api/v1/workflows/runs", true)?
            .query(&[("projectId", project)]);
        if let Some(session) = session {
            request = request.query(&[("sessionId", session)]);
        }
        Self::json(request, Operation::Resource).await
    }
    pub(super) async fn workflow_run_get(&self, id: &str) -> Result<WorkflowRun> {
        let path = format!("/api/v1/workflows/runs/{id}");
        Self::json(self.request(Method::GET, &path, true)?, Operation::Resource).await
    }
    pub(super) async fn workflow_retry(&self, id: &str) -> Result<WorkflowRun> {
        let path = format!("/api/v1/workflows/runs/{id}/retry");
        Self::json(
            self.request(Method::POST, &path, true)?,
            Operation::Resource,
        )
        .await
    }
    pub(super) async fn workflow_cancel(&self, id: &str) -> Result<WorkflowRun> {
        let path = format!("/api/v1/workflows/runs/{id}/cancel");
        Self::json(
            self.request(Method::POST, &path, true)?,
            Operation::Resource,
        )
        .await
    }
}
