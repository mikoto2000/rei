use axum::{
    http::StatusCode,
    routing::{get, post},
    Json, Router,
};
use rei_client_lib::{application::*, domain::*, ports::*};
use serde_json::{json, Value};
use std::sync::Arc;
struct Sink;
impl RunObserver for Sink {
    fn changed(&self, _: RunView) {}
}
impl NotificationPort for Sink {
    fn notify(&self, _: &RunView) -> Result<()> {
        Ok(())
    }
}
fn app(path: &std::path::Path) -> Application {
    Application::open(path.into(), Arc::new(Sink), Arc::new(Sink)).unwrap()
}

#[tokio::test]
async fn guidance_lookup_and_fixed_run_input_use_the_selected_owner() {
    let routes = Router::new()
        .route(
            "/api/v1/runs/input-targets",
            get(
                |uri: axum::http::Uri, headers: axum::http::HeaderMap| async move {
                    assert_eq!(headers["authorization"], "Bearer fixture");
                    assert_eq!(uri.query(), Some("projectId=project&sessionId=session"));
                    Json(json!(["live"]))
                },
            ),
        )
        .route(
            "/api/v1/runs/{id}/input",
            post(
                |axum::extract::Path(id): axum::extract::Path<String>,
                 uri: axum::http::Uri,
                 Json(body): Json<Value>| async move {
                    assert_eq!(
                        uri.query(),
                        if id == "full" {
                            Some("automatic=true")
                        } else {
                            None
                        }
                    );
                    assert_eq!(body["projectId"], "project");
                    assert_eq!(body["sessionId"], "session");
                    assert_eq!(body["message"], "guidance");
                    match id.as_str() {
                        "live" => StatusCode::ACCEPTED,
                        "full" => StatusCode::TOO_MANY_REQUESTS,
                        "finished" => StatusCode::CONFLICT,
                        "another-session" => StatusCode::NOT_FOUND,
                        "uncertain" => StatusCode::SERVICE_UNAVAILABLE,
                        "timeout" => StatusCode::REQUEST_TIMEOUT,
                        "unexpected-success" => StatusCode::OK,
                        _ => panic!("unexpected guidance target: {id}"),
                    }
                },
            ),
        );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let endpoint = format!("http://{}", listener.local_addr().unwrap());
    let server = tokio::spawn(async move { axum::serve(listener, routes).await.unwrap() });
    let api =
        rei_client_lib::api::HttpReiClient::new(&endpoint, Some(Secret::new("fixture".into())))
            .unwrap();
    assert_eq!(
        api.intervention_targets("project", "session")
            .await
            .unwrap(),
        ["live"]
    );
    for (run, result) in [
        ("live", Ok(())),
        ("full", Err(AppError::GuidanceMailboxFull)),
        ("finished", Err(AppError::GuidanceUnavailable)),
        ("another-session", Err(AppError::GuidanceUnavailable)),
        ("uncertain", Err(AppError::GuidanceAcceptanceUnconfirmed)),
        ("timeout", Err(AppError::GuidanceAcceptanceUnconfirmed)),
        (
            "unexpected-success",
            Err(AppError::GuidanceAcceptanceUnconfirmed),
        ),
    ] {
        let actual = if run == "full" {
            api.automatic_input(run, "project", "session", "guidance")
                .await
        } else {
            api.input(run, "project", "session", "guidance").await
        };
        assert_eq!(actual, result);
    }
    server.abort();
}

async fn check_outstanding_new_chat(receipt_available: bool, tracked_turn: Option<&'static str>) {
    use std::sync::{
        atomic::{AtomicUsize, Ordering},
        Mutex,
    };
    let posts = Arc::new(Mutex::new(Vec::<(String, Value)>::new()));
    let lookups = Arc::new(AtomicUsize::new(0));
    let guidance = Arc::new(AtomicUsize::new(0));
    let receipts = Arc::new(AtomicUsize::new(0));
    let streams = Arc::new(AtomicUsize::new(0));
    let receipt_started = Arc::new(tokio::sync::Notify::new());
    let continue_receipt = Arc::new(tokio::sync::Notify::new());
    let receipt_gate = (receipt_started.clone(), continue_receipt.clone());
    let event_streams = streams.clone();
    let counters = (
        posts.clone(),
        lookups.clone(),
        guidance.clone(),
        receipts.clone(),
    );
    let receipt_posts = posts.clone();
    let routes = Router::new()
        .route("/api/v1/projects", get(|| async {
            Json(json!([{"id":"p","name":"Project","path":"."}]))
        }))
        .route("/api/v1/projects/p/checkpoints/checkpoint", get(|| async {
            Json(json!({"schemaVersion":1,"revision":1,"taskId":"checkpoint",
                "projectId":"p","sessionId":"s","runId":"admitted",
                "request":"first request","status":"RUNNING","blockers":[],"operations":[]}))
        }))
        .route("/api/v1/runs/admitted", get(move || async move {
            Json(json!({"runId":"admitted","sessionId":"s","turnId":tracked_turn.unwrap_or("t"),
                "projectId":"p","status":"RUNNING"}))
        }))
        .route("/api/v1/sessions/s", get(|| async {
            Json(json!({"sessionId":"s","projectId":"p","title":"title",
                        "createdAt":"2026-09-16T08:00:00Z","updatedAt":"2026-09-16T08:00:00Z"}))
        }))
        .route("/api/v1/chat", post(move |headers: axum::http::HeaderMap, Json(body): Json<Value>| {
            let posts = counters.0.clone();
            async move {
                let mut requests = posts.lock().unwrap();
                requests.push((headers["idempotency-key"].to_str().unwrap().into(), body));
                if requests.len() == 1 {
                    // Committed, but the acceptance response is unusable.
                    (StatusCode::OK, Json(json!({})))
                } else {
                    assert!(!receipt_available, "a recorded receipt needs no second POST");
                    assert_eq!(requests.len(), 2);
                    assert_eq!(requests[0], requests[1]);
                    (StatusCode::ACCEPTED, Json(json!({"runId":"admitted","sessionId":"s","turnId":"t"})))
                }
            }
        }))
        .route("/api/v1/chat/receipts/{key}", get(move |axum::extract::Path(key): axum::extract::Path<String>| {
            let attempt = counters.3.fetch_add(1, Ordering::SeqCst);
            let posts = receipt_posts.clone();
            let (started, resume) = receipt_gate.clone();
            async move {
                assert_eq!(posts.lock().unwrap()[0].0, key);
                if tracked_turn.is_some() && attempt == 1 {
                    started.notify_one();
                    resume.notified().await;
                }
                if attempt == 0 {
                    (StatusCode::SERVICE_UNAVAILABLE, Json(json!({})))
                } else if !receipt_available {
                    (StatusCode::NOT_FOUND, Json(json!({})))
                } else {
                    (StatusCode::OK, Json(json!({"runId":"admitted","sessionId":"s","turnId":"t",
                        "projectId":"p","status":"RUNNING"})))
                }
            }
        }))
        .route("/api/v1/runs/input-targets", get(move || {
            counters.1.fetch_add(1, Ordering::SeqCst);
            async { Json(json!(["admitted"])) }
        }))
        .route("/api/v1/runs/admitted/input", post(move || {
            counters.2.fetch_add(1, Ordering::SeqCst);
            async { StatusCode::ACCEPTED }
        }))
        .route("/api/v1/runs/admitted/events", get(move || {
            event_streams.fetch_add(1, Ordering::SeqCst);
            async {
                use axum::body::{Body, Bytes};
                use futures_util::{stream, StreamExt};
                let bytes = Bytes::from_static(b"id: 1\nevent: agent.run.started\ndata: {\"type\":\"agent.run.started\",\"sequence\":1,\"version\":1,\"runId\":\"admitted\",\"payload\":{}}\n\n");
                let stream = stream::iter([Ok::<_, std::convert::Infallible>(bytes)])
                    .chain(stream::pending());
                ([("content-type","text/event-stream")], Body::from_stream(stream))
            }
        }));
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}", listener.local_addr().unwrap());
    let server = tokio::spawn(async move { axum::serve(listener, routes).await.unwrap() });
    let dir = tempfile::tempdir().unwrap();
    let app = app(dir.path());
    app.unlock(Secret::new("a long passphrase".into())).unwrap();
    let server_id = app.save_server(None, "Home", &url).unwrap();
    app.set_credential(&server_id, Secret::new("key".into()))
        .unwrap();
    let c = app.conversations.create(&server_id, "p", "").unwrap();
    let message = "first request";
    assert!(matches!(
        app.submit(&c.local_id, message).await,
        Err(AppError::ChatAcceptanceUnconfirmed)
    ));
    assert_eq!(receipts.load(Ordering::SeqCst), 1);
    let tracked = if tracked_turn.is_some() {
        let view = app
            .checkpoint(&server_id, "p", "checkpoint", false)
            .await
            .unwrap();
        assert_eq!(view.run_id, "admitted");
        assert!(view.conversation_id.is_empty());
        Some(
            tokio::time::timeout(std::time::Duration::from_secs(5), async {
                loop {
                    let view = app.runs.get(&server_id, "admitted").unwrap();
                    if view.last_sequence.as_deref() == Some("1") {
                        break view;
                    }
                    tokio::task::yield_now().await;
                }
            })
            .await
            .unwrap(),
        )
    } else {
        None
    };
    // Local discovery can bind the accepted Session before the original response is recovered.
    app.conversations
        .record_turn(&c.local_id, "s", message)
        .unwrap();
    assert!(app
        .intervention_targets(&c.local_id)
        .await
        .unwrap()
        .is_empty());
    assert_eq!(lookups.load(Ordering::SeqCst), 0);
    assert_eq!(
        app.intervene_selected(&c.local_id, "admitted", message, true)
            .await,
        Err(AppError::ChatAcceptanceUnconfirmed)
    );
    let recovered = if tracked.is_some() {
        let (result, ()) = tokio::time::timeout(std::time::Duration::from_secs(5), async {
            tokio::join!(app.submit(&c.local_id, message), async {
                receipt_started.notified().await;
                assert!(matches!(
                    app.submit(&c.local_id, message).await,
                    Err(AppError::Busy)
                ));
                continue_receipt.notify_one();
            })
        })
        .await
        .unwrap();
        result
    } else {
        app.submit(&c.local_id, message).await
    };
    if tracked_turn.is_some_and(|turn| turn != "t") {
        assert!(matches!(recovered, Err(AppError::Busy)));
        assert!(app
            .intervention_targets(&c.local_id)
            .await
            .unwrap()
            .is_empty());
        let untouched = app.runs.get(&server_id, "admitted").unwrap();
        assert_eq!(untouched.turn_id, tracked_turn.unwrap());
        assert!(untouched.conversation_id.is_empty());
        assert_eq!(untouched.revision, tracked.unwrap().revision);
        assert_eq!(posts.lock().unwrap().len(), 1);
        assert_eq!(guidance.load(Ordering::SeqCst), 0);
        assert_eq!(receipts.load(Ordering::SeqCst), 2);
        assert_eq!(streams.load(Ordering::SeqCst), 1);
        assert_eq!(lookups.load(Ordering::SeqCst), 0);
        server.abort();
        return;
    }
    let recovered = recovered.unwrap();
    assert_eq!(recovered.run_id, "admitted");
    assert_eq!(recovered.conversation_id, c.local_id);
    if let Some(tracked) = tracked {
        assert_eq!(recovered.last_sequence, tracked.last_sequence);
        assert_eq!(recovered.status, tracked.status);
        assert_eq!(recovered.stream_state, tracked.stream_state);
        assert_eq!(recovered.revision, tracked.revision + 1);
        assert_eq!(recovered.prompt, message);
        assert_eq!(streams.load(Ordering::SeqCst), 1);
        assert_eq!(app.runs.all().len(), 1);
    }
    let requests = posts.lock().unwrap().clone();
    assert_eq!(requests.len(), if receipt_available { 1 } else { 2 });
    assert_eq!(receipts.load(Ordering::SeqCst), 2);
    assert!(requests[0].1.get("sessionId").is_none());
    assert_eq!(guidance.load(Ordering::SeqCst), 0);
    assert_eq!(
        app.intervention_targets(&c.local_id).await.unwrap(),
        ["admitted"]
    );
    assert_eq!(lookups.load(Ordering::SeqCst), 1);
    server.abort();
}

#[tokio::test]
async fn outstanding_new_chat_recovers_its_receipt_without_a_second_post() {
    check_outstanding_new_chat(true, None).await;
}

#[tokio::test]
async fn missing_receipt_replays_the_same_key_and_original_session_binding() {
    check_outstanding_new_chat(false, None).await;
}

#[tokio::test]
async fn outstanding_new_chat_recovers_after_checkpoint_tracking() {
    check_outstanding_new_chat(true, Some("t")).await;
}

#[tokio::test]
async fn outstanding_new_chat_rejects_checkpoint_tracking_of_a_different_turn() {
    check_outstanding_new_chat(true, Some("other-turn")).await;
}

#[tokio::test]
async fn connection_test_keeps_http_errors_separate_from_unreachable() {
    for (health, projects, expected, state) in [
        (
            401,
            200,
            AppError::HealthAuthenticationRequired,
            ConnectionState::ConnectionFailed,
        ),
        (
            403,
            200,
            AppError::HealthAuthenticationRequired,
            ConnectionState::ConnectionFailed,
        ),
        (
            404,
            200,
            AppError::EndpointNotFound,
            ConnectionState::ConnectionFailed,
        ),
        (
            503,
            200,
            AppError::UnexpectedServerError,
            ConnectionState::ConnectionFailed,
        ),
        (
            302,
            200,
            AppError::HttpRedirect,
            ConnectionState::ConnectionFailed,
        ),
        (
            200,
            401,
            AppError::AuthenticationFailed,
            ConnectionState::AuthFailed,
        ),
        (
            200,
            403,
            AppError::PermissionDenied,
            ConnectionState::ConnectionFailed,
        ),
        (
            200,
            404,
            AppError::EndpointNotFound,
            ConnectionState::ConnectionFailed,
        ),
        (
            200,
            429,
            AppError::RateLimited,
            ConnectionState::ConnectionFailed,
        ),
        (
            200,
            500,
            AppError::UnexpectedServerError,
            ConnectionState::ConnectionFailed,
        ),
        (
            200,
            400,
            AppError::RequestRejected,
            ConnectionState::ConnectionFailed,
        ),
        (
            200,
            200,
            AppError::InvalidResponse,
            ConnectionState::ConnectionFailed,
        ),
    ] {
        let router = Router::new()
            .route(
                "/actuator/health",
                get(move || async move { StatusCode::from_u16(health).unwrap() }),
            )
            .route(
                "/api/v1/projects",
                get(move || async move {
                    (
                        StatusCode::from_u16(projects).unwrap(),
                        "private-response-must-not-leak",
                    )
                }),
            );
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        let task = tokio::spawn(async move {
            axum::serve(listener, router).await.unwrap();
        });
        let dir = tempfile::tempdir().unwrap();
        let app = app(dir.path());
        app.unlock(Secret::new("a long passphrase".into())).unwrap();
        let id = app.save_server(None, "Home", &url).unwrap();
        app.set_credential(&id, Secret::new("test-key".into()))
            .unwrap();
        let result = app.test_server(&id).await.unwrap();
        assert!(result.reachable, "health={health}, projects={projects}");
        assert!(!result.authenticated);
        assert_eq!(result.error, Some(expected));
        assert_eq!(result.state, state);
        assert!(!serde_json::to_string(&result)
            .unwrap()
            .contains("private-response"));
        task.abort();
    }
}

#[tokio::test]
async fn connection_test_finishes_when_client_cannot_be_created() {
    let dir = tempfile::tempdir().unwrap();
    let app = app(dir.path());
    let result = app.test_server("missing-profile").await.unwrap();
    assert_eq!(result.state, ConnectionState::ConnectionFailed);
    assert_eq!(result.error, Some(AppError::NotFound));
    assert!(!result.reachable);
}

#[tokio::test]
async fn connection_test_success_and_locked_vault_preserve_reachability() {
    let router = Router::new()
        .route("/actuator/health", get(|| async { StatusCode::OK }))
        .route(
            "/api/v1/projects",
            get(|headers: axum::http::HeaderMap| async move {
                assert_eq!(headers["authorization"], "Bearer test-key");
                Json(json!([]))
            }),
        );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}", listener.local_addr().unwrap());
    let task = tokio::spawn(async move {
        axum::serve(listener, router).await.unwrap();
    });
    let dir = tempfile::tempdir().unwrap();
    let app = app(dir.path());
    let id = app.save_server(None, "Home", &url).unwrap();
    let locked = app.test_server(&id).await.unwrap();
    assert!(locked.reachable);
    assert_eq!(locked.error, Some(AppError::VaultLocked));
    app.unlock(Secret::new("a long passphrase".into())).unwrap();
    assert_eq!(
        app.test_server(&id).await.unwrap().error,
        Some(AppError::AuthenticationFailed)
    );
    app.set_credential(&id, Secret::new("test-key".into()))
        .unwrap();
    let connected = app.test_server(&id).await.unwrap();
    assert_eq!(connected.state, ConnectionState::Connected);
    assert!(connected.reachable && connected.authenticated);
    assert_eq!(connected.error, None);
    task.abort();
}
#[test]
fn server_crud_and_credential_dto() {
    let dir = tempfile::tempdir().unwrap();
    let app = app(dir.path());
    app.unlock(Secret::new("a long passphrase".into())).unwrap();
    let id = app
        .save_server(None, "Home", "https://rei.example")
        .unwrap();
    app.set_credential(&id, Secret::new("api-key-private".into()))
        .unwrap();
    app.select_server(&id).unwrap();
    let servers = app.servers().unwrap();
    assert!(servers[0].has_credential);
    assert!(!serde_json::to_string(&servers)
        .unwrap()
        .contains("api-key-private"));
    app.save_server(Some(&id), "Renamed", "https://rei.example")
        .unwrap();
    assert_eq!(app.servers().unwrap()[0].name, "Renamed");
    app.delete_credential(&id).unwrap();
    assert!(!app.servers().unwrap()[0].has_credential);
    app.remove_server(&id).unwrap();
    assert!(app.servers().unwrap().is_empty());
}

#[test]
fn live_activity_is_not_restored_when_application_reopens() {
    let dir = tempfile::tempdir().unwrap();
    let application = app(dir.path());
    let server = application
        .save_server(None, "Home", "https://rei.example")
        .unwrap();
    let mut projection = Projection::new(
        &server,
        "conversation",
        "p",
        ChatReceipt {
            run_id: "r".into(),
            session_id: "s".into(),
            turn_id: "t".into(),
        },
        "hello",
    );
    let data = json!({"type":"llm.request.started","sequence":1,"version":1,"runId":"r",
        "payload":{"requestId":"runtime-request","feature":"runtime-only-activity"}});
    let bytes = format!("event: llm.request.started\nid: 1\ndata: {data}\n\n");
    projection
        .apply(
            SseParser::default()
                .push(bytes.as_bytes())
                .unwrap()
                .remove(0),
        )
        .unwrap();
    application.runs.register(projection).unwrap();
    assert_eq!(application.runs.all()[0].activities.len(), 1);
    application.select_server(&server).unwrap();
    drop(application);
    let reopened = app(dir.path());
    assert_eq!(reopened.servers().unwrap().len(), 1);
    assert!(reopened.runs.all().is_empty());
    for entry in std::fs::read_dir(dir.path()).unwrap() {
        let entry = entry.unwrap();
        if entry.path().is_file() {
            assert!(
                !String::from_utf8_lossy(&std::fs::read(entry.path()).unwrap())
                    .contains("runtime-only-activity")
            );
        }
    }
}
#[tokio::test]
async fn submit_registers_subscribes_resumes_and_expiry_does_not_fork() {
    let router=Router::new().route("/api/v1/sessions/s",get(|| async { Json(json!({"sessionId":"s","projectId":"p","title":"first","createdAt":"2026-09-16T08:00:00Z","updatedAt":"2026-09-16T08:00:00Z"})) }))
    .route("/api/v1/chat",post(|Json(body):Json<Value>| async move {
        if body["message"]=="expired" {return (StatusCode::NOT_FOUND,Json(json!({})));}
        if body["message"]=="second" {assert_eq!(body["sessionId"],"s");}
        (StatusCode::ACCEPTED,Json(json!({"runId":if body["message"]=="second" {"r2"} else {"r"},"sessionId":"s","turnId":"t"})))
    })).route("/api/v1/runs/{id}/events",get(|axum::extract::Path(id):axum::extract::Path<String>|async move {
        ([("content-type","text/event-stream")],format!("event: agent.run.completed\nid: 1\ndata: {}\n\n",json!({"type":"agent.run.completed","sequence":1,"version":1,"runId":id,"payload":{}})))
    }));
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}", listener.local_addr().unwrap());
    tokio::spawn(async move {
        axum::serve(listener, router).await.unwrap();
    });
    let dir = tempfile::tempdir().unwrap();
    let app = app(dir.path());
    app.unlock(Secret::new("a long passphrase".into())).unwrap();
    let id = app.save_server(None, "Home", &url).unwrap();
    app.set_credential(&id, Secret::new("key".into())).unwrap();
    let c = app.conversations.create(&id, "p", "").unwrap();
    let first = app.submit(&c.local_id, "first").await.unwrap();
    assert_eq!(first.run_id, "r");
    assert_eq!(app.conversations.get(&c.local_id).unwrap().title, "first");
    tokio::time::timeout(std::time::Duration::from_secs(3), async {
        while !app.runs.get(&id, "r").unwrap().status.terminal() {
            tokio::task::yield_now().await;
        }
    })
    .await
    .unwrap();
    assert_eq!(
        app.conversations
            .get(&c.local_id)
            .unwrap()
            .session_id
            .as_deref(),
        Some("s")
    );
    assert!(app.submit(&c.local_id, "second").await.is_ok());
    tokio::time::timeout(std::time::Duration::from_secs(3), async {
        while !app.runs.get(&id, "r2").unwrap().status.terminal() {
            tokio::task::yield_now().await;
        }
    })
    .await
    .unwrap();
    assert!(matches!(
        app.submit(&c.local_id, "expired").await,
        Err(AppError::SessionNotFound)
    ));
    assert_eq!(app.conversations.list().len(), 1);
}
