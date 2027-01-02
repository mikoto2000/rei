use axum::{
    extract::Query,
    http::{HeaderMap, Method, StatusCode},
    routing::{get, post},
    Json, Router,
};
use rei_client_lib::{
    api::HttpReiClient,
    domain::{AppError, Secret, WorkflowDefinition, WorkflowRun},
    ports::ReiClient,
};
use serde_json::json;
use std::collections::HashMap;

async fn serve(router: Router) -> String {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}", listener.local_addr().unwrap());
    tokio::spawn(async move {
        axum::serve(listener, router).await.unwrap();
    });
    url
}

#[tokio::test]
async fn workflow_api_uses_authenticated_endpoints_and_returns_persisted_results() {
    let url = serve(Router::new()
        .route("/api/v1/workflows/definitions", get(|headers: HeaderMap, Query(query): Query<HashMap<String, String>>| async move {
            assert_eq!(headers["authorization"], "Bearer fixture-key");
            assert_eq!(query["projectId"], "p");
            Json(vec![json!({"id":"d1","projectId":"p","sessionId":null,"title":"Review","sourceJson":"{}","status":"PROPOSED","createdBy":"llm","createdAt":"2027-01-02T00:00:00Z","updatedAt":"2027-01-02T00:00:00Z","approvedBy":null,"approvedAt":null})])
        }))
        .route("/api/v1/workflows/definitions", post(|method: Method, headers: HeaderMap| async move {
            assert_eq!(method, Method::POST);
            assert_eq!(headers["authorization"], "Bearer fixture-key");
            (StatusCode::OK, Json(json!({"id":"d1","projectId":"p","sessionId":null,"title":"Review","sourceJson":"{}","status":"PROPOSED","createdBy":"llm","createdAt":"2027-01-02T00:00:00Z","updatedAt":"2027-01-02T00:00:00Z","approvedBy":null,"approvedAt":null})))
        }))
        .route("/api/v1/workflows/runs", get(|headers: HeaderMap| async move {
            assert_eq!(headers["authorization"], "Bearer fixture-key");
            Json(vec![json!({"id":"r1","definitionId":"d1","projectId":"p","sessionId":null,"title":"Review","sourceJson":"{}","status":"SUCCEEDED","runId":"owner","ownerRunId":"owner","planHash":"1","checkpointJson":"a=SUCCEEDED","attemptCount":0,"createdAt":"2027-01-02T00:00:00Z","updatedAt":"2027-01-02T00:00:00Z","completedAt":"2027-01-02T00:00:00Z","steps":[]})])
        }))
    ).await;
    let anonymous = HttpReiClient::new(&url, None).unwrap();
    assert_eq!(
        anonymous.workflow_definitions("p", None).await.unwrap_err(),
        AppError::AuthenticationFailed
    );
    let client = HttpReiClient::new(&url, Some(Secret::new("fixture-key".into()))).unwrap();
    let defs: Vec<WorkflowDefinition> = client.workflow_definitions("p", None).await.unwrap();
    assert_eq!(defs[0].id, "d1");
    let run: WorkflowRun = client
        .workflow_runs("p", None)
        .await
        .unwrap()
        .into_iter()
        .next()
        .unwrap();
    assert_eq!(run.status, "SUCCEEDED");
}
