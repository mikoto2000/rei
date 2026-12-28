use axum::{
    http::HeaderMap,
    routing::{get, post},
    Json, Router,
};
use rei_client_lib::{api::HttpReiClient, domain::*, ports::ReiClient};
use serde_json::json;
#[tokio::test]
async fn approval_continue_sends_the_explicit_decision_without_submitting_a_new_chat() {
    let app = Router::new().route("/api/v1/projects/p/approvals/request/decision",post(|headers:HeaderMap,Json(body):Json<serde_json::Value>|async move {
        assert_eq!(headers["authorization"],"Bearer secret");
        assert_eq!(body,json!({"approved":true,"continueRun":true}));
        Json(json!({"id":"request","projectId":"p","sessionId":"session","runId":"run","tool":"runCommand","argumentsPreview":"npm run textlint","status":"APPROVED","expiresAt":"2026-10-12T07:15:00Z","continuationState":"QUEUED"}))
    }));
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}", listener.local_addr().unwrap());
    let task = tokio::spawn(async move {
        axum::serve(listener, app).await.unwrap();
    });
    let api = HttpReiClient::new(&url, Some(Secret::new("secret".into()))).unwrap();
    let accepted = api
        .workspace(WorkspaceOperation::ApprovalContinue {
            reviewed_content_fingerprint: None,
            project_id: "p".into(),
            id: "request".into(),
        })
        .await
        .unwrap();
    assert_eq!(
        accepted.items[0]
            .fields
            .iter()
            .find(|(name, _)| name == "Continuation")
            .unwrap()
            .1,
        "QUEUED"
    );
    task.abort();
}
#[tokio::test]
async fn inference_preview_requires_server_verification_and_binds_the_decision() {
    let digest = "a".repeat(64);
    let expected = digest.clone();
    let preview = json!({"approvalId":"request","inspectionVerified":true,
        "destination":{"endpoint":"fixture","provider":"OPENAI_COMPATIBLE","api":"RESPONSES",
            "authentication":"NONE","base_url":"https://fixture.invalid/v1","model":"fixture-model"},
        "messages":[{"role":"user","parts":[{"type":"text","text":"Synthetic outbound text"}]}],
        "tools":[],"contentFingerprint":digest});
    let app = Router::new()
        .route("/api/v1/projects/p/approvals/request/inference", get(move |headers: HeaderMap| async move {
            assert_eq!(headers["authorization"], "Bearer secret");
            Json(preview)
        }))
        .route("/api/v1/projects/p/approvals/request/decision", post(move |Json(body): Json<serde_json::Value>| async move {
            assert_eq!(body, json!({"approved":true,"continueRun":true,"reviewedContentFingerprint":expected}));
            Json(json!({"id":"request","projectId":"p","sessionId":"session","runId":"run",
                "tool":"inferenceExport","argumentsPreview":"","status":"APPROVED",
                "expiresAt":"now","continuationState":"QUEUED"}))
        }));
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}", listener.local_addr().unwrap());
    let task = tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
    let api = HttpReiClient::new(&url, Some(Secret::new("secret".into()))).unwrap();
    let review = api
        .workspace(WorkspaceOperation::ApprovalInference {
            project_id: "p".into(),
            id: "request".into(),
        })
        .await
        .unwrap();
    let field = |key: &str| {
        review.items[0]
            .fields
            .iter()
            .find(|(name, _)| name == key)
            .unwrap()
            .1
            .clone()
    };
    assert!(field("Destination").contains("fixture.invalid"));
    assert!(field("Input").contains("Synthetic outbound text"));
    api.workspace(WorkspaceOperation::ApprovalContinue {
        project_id: "p".into(),
        id: "request".into(),
        reviewed_content_fingerprint: Some(field("ContentFingerprint")),
    })
    .await
    .unwrap();
    task.abort();
}

#[tokio::test]
async fn attention_and_approval_use_authenticated_project_scoped_endpoints() {
    let attention = json!({"id":"notice","projectId":"p","sessionId":"session","runId":null,"kind":"DECISION_REQUIRED","reference":"dependency","message":"Review question","status":"OPEN","createdAt":"2026-10-04T00:00:00Z"});
    let approval = json!({"id":"request","projectId":"p","sessionId":"session","runId":"run","tool":"writeFile","argumentsPreview":"redacted","status":"PENDING","expiresAt":"2026-10-04T01:00:00Z"});
    let list_attention = attention.clone();
    let list_approval = approval.clone();
    let mut acknowledged = attention.clone();
    acknowledged["status"] = json!("ACKNOWLEDGED");
    let mut denied = approval.clone();
    denied["status"] = json!("DENIED");
    let app = Router::new()
        .route(
            "/api/v1/projects/p/attention",
            get(move |headers: HeaderMap| async move {
                assert_eq!(headers["authorization"], "Bearer secret");
                Json(json!([list_attention]))
            }),
        )
        .route(
            "/api/v1/projects/p/attention/notice/ack",
            post(move || async move { Json(acknowledged) }),
        )
        .route(
            "/api/v1/projects/p/approvals",
            get(move || async move { Json(json!([list_approval])) }),
        )
        .route(
            "/api/v1/projects/p/approvals/request/decision",
            post(
                move |headers: HeaderMap, Json(body): Json<serde_json::Value>| async move {
                    assert_eq!(headers["authorization"], "Bearer secret");
                    assert_eq!(body, json!({"approved":false}));
                    Json(denied)
                },
            ),
        );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}", listener.local_addr().unwrap());
    let task = tokio::spawn(async move {
        axum::serve(listener, app).await.unwrap();
    });
    let api = HttpReiClient::new(&url, Some(Secret::new("secret".into()))).unwrap();
    assert_eq!(
        api.workspace(WorkspaceOperation::Attention {
            project_id: "p".into()
        })
        .await
        .unwrap()
        .items[0]
            .title,
        "DECISION_REQUIRED"
    );
    assert_eq!(
        api.workspace(WorkspaceOperation::AttentionAck {
            project_id: "p".into(),
            id: "notice".into()
        })
        .await
        .unwrap()
        .items
        .len(),
        1
    );
    assert_eq!(
        api.workspace(WorkspaceOperation::Approvals {
            project_id: "p".into()
        })
        .await
        .unwrap()
        .items[0]
            .title,
        "writeFile"
    );
    assert_eq!(
        api.workspace(WorkspaceOperation::ApprovalDecision {
            reviewed_content_fingerprint: None,
            project_id: "p".into(),
            id: "request".into(),
            approved: false
        })
        .await
        .unwrap()
        .items
        .len(),
        1
    );
    task.abort();
}

#[tokio::test]
async fn cross_project_dtos_and_unconfirmed_mutation_receipts_are_rejected() {
    let foreign = json!({"id":"notice","projectId":"other","sessionId":"session","kind":"RUN_FAILED","reference":"run","message":"other-project","status":"OPEN","createdAt":"now"});
    let app=Router::new().route("/api/v1/projects/p/attention",get(move||async move{Json(json!([foreign]))}))
 .route("/api/v1/projects/p/attention/notice/ack",post(||async{Json(json!({"id":"notice","projectId":"p","sessionId":"session","kind":"RUN_FAILED","reference":"run","message":"not confirmed","status":"OPEN","createdAt":"now"}))}));
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}", listener.local_addr().unwrap());
    let task = tokio::spawn(async move {
        axum::serve(listener, app).await.unwrap();
    });
    let api = HttpReiClient::new(&url, Some(Secret::new("secret".into()))).unwrap();
    assert!(matches!(
        api.workspace(WorkspaceOperation::Attention {
            project_id: "p".into()
        })
        .await,
        Err(AppError::InvalidResponse)
    ));
    assert!(matches!(
        api.workspace(WorkspaceOperation::AttentionAck {
            project_id: "p".into(),
            id: "notice".into()
        })
        .await,
        Err(AppError::InvalidResponse)
    ));
    let missing = HttpReiClient::new(&url, None).unwrap();
    assert!(matches!(
        missing
            .workspace(WorkspaceOperation::Attention {
                project_id: "p".into()
            })
            .await,
        Err(AppError::AuthenticationFailed) | Err(AppError::InvalidCredential)
    ));
    assert!(matches!(
        api.workspace(WorkspaceOperation::Attention {
            project_id: "..".into()
        })
        .await,
        Err(AppError::InvalidInput)
    ));
    task.abort();
}
