-- SYNTHETIC TEST FIXTURES ONLY. Never use these rows as real users, prices, labels, or model results.
-- ON CONFLICT DO NOTHING makes reruns safe and leaves any existing row unchanged.
-- Apply all V1–V8 migrations first. Reruns do not refresh old fixture values; use a fresh
-- disposable database to test a changed fixture set. These are not production upserts.
BEGIN;

INSERT INTO users (id,email,locale,timezone,default_currency) VALUES
('00000000-0000-4000-8000-000000000001','synthetic.alice@example.test','en','Africa/Casablanca','MAD'),
('00000000-0000-4000-8000-000000000002','synthetic.bilal@example.test','fr','Europe/Paris','EUR')
ON CONFLICT DO NOTHING;

INSERT INTO devices (id,user_id,platform,last_seen_at) VALUES
('10000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','ANDROID','2026-11-20T12:00:00Z'),
('10000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000002','IOS','2026-11-19T09:00:00Z')
ON CONFLICT DO NOTHING;

INSERT INTO consents (id,user_id,source_type,purpose,scope_json,policy_version) VALUES
('11000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','ANDROID_USAGE','USAGE_MONITORING','{"packages":["com.synthetic.stream"]}','synthetic-policy-v1'),
('11000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000001','EMAIL_RECEIPT','DISCOVERY','{"fixture":true}','synthetic-policy-v1')
ON CONFLICT DO NOTHING;

INSERT INTO connections (id,user_id,provider,status,scopes,encrypted_token_ref,last_sync_at) VALUES
('12000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','synthetic-receipt-import','ACTIVE','["receipt_metadata"]','vault://synthetic/no-secret','2026-11-20T12:00:00Z'),
('12000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000002','synthetic-fixture','STALE','[]',NULL,'2026-10-01T00:00:00Z')
ON CONFLICT DO NOTHING;

INSERT INTO merchants (id,normalized_name,aliases,known_app_package_ids,category) VALUES
('20000000-0000-4000-8000-000000000001','synthetic-stream','["Synthetic Stream"]','["com.synthetic.stream"]','Entertainment'),
('20000000-0000-4000-8000-000000000002','synthetic-cloud','["Synthetic Cloud"]','[]','Productivity'),
('20000000-0000-4000-8000-000000000003','synthetic-weekly-box','["Synthetic Weekly Box"]','[]','Lifestyle')
ON CONFLICT DO NOTHING;

INSERT INTO subscriptions (id,user_id,merchant_id,plan,amount,currency,billing_cycle,next_renewal,state,confidence,last_verified_at) VALUES
('30000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','20000000-0000-4000-8000-000000000001','Demo Monthly',79.9900,'MAD','MONTHLY','2026-12-15','LIKELY',0.8200,'2026-11-12T10:00:00Z'),
('30000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000001','20000000-0000-4000-8000-000000000002','Demo Annual',899.5000,'MAD','ANNUAL','2027-04-01','TRIAL',0.6700,'2026-11-10T10:00:00Z'),
('30000000-0000-4000-8000-000000000003','00000000-0000-4000-8000-000000000002','20000000-0000-4000-8000-000000000003','Demo Weekly',12.2500,'EUR','WEEKLY',NULL,'POSSIBLE',0.5100,NULL),
('30000000-0000-4000-8000-000000000004','00000000-0000-4000-8000-000000000002','20000000-0000-4000-8000-000000000001','Former Demo',5.0000,'EUR','MONTHLY',NULL,'CANCELLED_CONFIRMED',1.0000,'2026-10-02T00:00:00Z')
ON CONFLICT DO NOTHING;

INSERT INTO evidence (id,user_id,subscription_id,connection_id,source_type,external_id_hash,event_type,captured_at,document_quality,evidence_ref,extraction_version,provenance) VALUES
('40000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000001','12000000-0000-4000-8000-000000000001','EMAIL_RECEIPT','sha256:synthetic-alice-001','RENEWAL_INVOICE','2026-11-12T10:00:00Z','HIGH','object://synthetic/receipt-001','extractor-fixture-v1','{"fixture":true,"label":"synthetic"}'),
('40000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000002',NULL,'DOCUMENT_UPLOAD','sha256:synthetic-alice-002','TRIAL_NOTICE','2026-11-10T10:00:00Z','MEDIUM','object://synthetic/receipt-002','extractor-fixture-v1','{"fixture":true,"label":"synthetic"}'),
('40000000-0000-4000-8000-000000000003','00000000-0000-4000-8000-000000000002','30000000-0000-4000-8000-000000000003','12000000-0000-4000-8000-000000000002','EMAIL_RECEIPT','sha256:synthetic-bilal-001','SUBSCRIPTION_CLAIM','2026-10-01T10:00:00Z','LOW','object://synthetic/receipt-003','extractor-fixture-v1','{"fixture":true,"label":"synthetic"}')
ON CONFLICT DO NOTHING;

-- One measured positive, one measured zero, and one unknown/partial day demonstrate NULL semantics.
INSERT INTO usage_daily (id,user_id,device_id,merchant_id,day,observed_seconds,coverage,quality,event_id) VALUES
('50000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','10000000-0000-4000-8000-000000000001','20000000-0000-4000-8000-000000000001','2026-11-18',3600,'PARTIAL','MEDIUM','synthetic-usage-001'),
('50000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000001','10000000-0000-4000-8000-000000000001','20000000-0000-4000-8000-000000000001','2026-11-19',0,'ADEQUATE_FOR_WINDOW','HIGH','synthetic-usage-002'),
('50000000-0000-4000-8000-000000000003','00000000-0000-4000-8000-000000000002','10000000-0000-4000-8000-000000000002','20000000-0000-4000-8000-000000000003','2026-11-18',NULL,'UNKNOWN','UNKNOWN','synthetic-usage-003')
ON CONFLICT DO NOTHING;

INSERT INTO user_preferences (user_id,declared_interests,context_json,preference_version) VALUES
('00000000-0000-4000-8000-000000000001','["synthetic:film"]','{"work":"synthetic example"}','preferences-fixture-v1'),
('00000000-0000-4000-8000-000000000002','["synthetic:learning"]','{}','preferences-fixture-v1')
ON CONFLICT DO NOTHING;

INSERT INTO service_catalog (id,merchant_id,category,supported_regions,descriptions,source,verified_at,availability_status) VALUES
('90000000-0000-4000-8000-000000000001','20000000-0000-4000-8000-000000000002','Productivity','["MA"]','{"en":"Synthetic catalog entry"}','synthetic-fixture', '2026-11-01T00:00:00Z','AVAILABLE')
ON CONFLICT DO NOTHING;
INSERT INTO research_findings (id,service_id,merchant_id,provider,plan,country,claim_type,claimed_amount,currency,billing_cycle,tax_treatment,claim_json,source_url,source_domain,source_kind,retrieved_at,verified_at,expires_at,status) VALUES
('91000000-0000-4000-8000-000000000001','90000000-0000-4000-8000-000000000001','20000000-0000-4000-8000-000000000002','synthetic-cloud','demo-monthly','MA','PLAN_PRICE',39.9900,'MAD','MONTHLY','INCLUDED','{"fixture":true}','https://synthetic-cloud.example/pricing','synthetic-cloud.example','OFFICIAL_PROVIDER','2026-11-01T00:00:00Z','2026-11-01T01:00:00Z','2026-12-01T00:00:00Z','VERIFIED'),
('91000000-0000-4000-8000-000000000002',NULL,'20000000-0000-4000-8000-000000000001','synthetic-stream',NULL,'MA','COMMUNITY_CONTEXT',NULL,NULL,NULL,'UNKNOWN','{"fixture":true,"note":"context only"}','https://forum.example/t/synthetic-stream','forum.example','COMMUNITY','2026-11-02T00:00:00Z',NULL,'2026-11-16T00:00:00Z','PENDING_VERIFICATION')
ON CONFLICT DO NOTHING;

INSERT INTO notifications (id,user_id,type,due_at,dedup_key,delivery_status,payload) VALUES
('a0000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','RENEWAL','2026-12-08T09:00:00Z','synthetic-renewal-001','PENDING','{"fixture":true}')
ON CONFLICT DO NOTHING;
INSERT INTO action_approvals (id,user_id,action_type,subscription_id,status) VALUES
('b0000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','CANCEL_SUBSCRIPTION_GUIDANCE','30000000-0000-4000-8000-000000000001','PENDING')
ON CONFLICT DO NOTHING;
INSERT INTO agent_runs (id,user_id,agent_role,request_id,model_id,prompt_version,agent_version,tool_names_json,status,latency_ms,input_ref,audit_ref,input_evidence_id,output_ref) VALUES
('c0000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','DISCOVERY','synthetic-req-001','openai/gpt-oss-120b','discovery-prompt-fixture-v1','discovery-agent-fixture-v1','[]','SUCCEEDED',1070,'fixture://synthetic/input-001','fixture://synthetic/audit-001','40000000-0000-4000-8000-000000000001','fixture://synthetic/discovery-output-001'),
('c0000000-0000-4000-8000-000000000002',NULL,'RESEARCH','synthetic-req-002','openai/gpt-oss-120b','research-prompt-fixture-v1','research-agent-fixture-v1','["web_search","web_search"]','SUCCEEDED',7150,NULL,'fixture://synthetic/audit-002',NULL,'fixture://synthetic/research-output-002'),
('c0000000-0000-4000-8000-000000000003','00000000-0000-4000-8000-000000000001','CHATBOT','synthetic-req-003','openai/gpt-oss-20b','chat-prompt-fixture-v1','chat-agent-fixture-v1','["get_value_assessment"]','SUCCEEDED',460,'fixture://synthetic/chat-input-003','fixture://synthetic/audit-003',NULL,'fixture://synthetic/chat-output-003')
ON CONFLICT DO NOTHING;
INSERT INTO outbox_events (id,idempotency_key,event_type,aggregate_id,payload,user_id) VALUES
('d0000000-0000-4000-8000-000000000001','synthetic-fixture-created-001','SyntheticFixtureCreated','30000000-0000-4000-8000-000000000001','{"fixture":true,"source":"test_data.sql"}','00000000-0000-4000-8000-000000000001')
ON CONFLICT DO NOTHING;

-- Receipt pasted in the app: evidence row + its raw text (deletable at retention_until).
INSERT INTO evidence (id,user_id,subscription_id,connection_id,source_type,idempotency_key,content_sha256,event_type,status,captured_at,document_quality,evidence_ref,extraction_version,provenance) VALUES
('40000000-0000-4000-8000-000000000004','00000000-0000-4000-8000-000000000001',NULL,NULL,'PASTED_TEXT','synthetic-app-key-001',encode(sha256(convert_to('Synthetic receipt: Synthetic Cloud Demo Monthly, 39.99 MAD per month.','UTF8')),'hex'),'SUBSCRIPTION_CLAIM','EXTRACTED','2026-11-21T08:00:00Z','MEDIUM','evidence_texts:40000000-0000-4000-8000-000000000004','extractor-fixture-v1','{"fixture":true,"label":"synthetic"}')
ON CONFLICT DO NOTHING;
INSERT INTO evidence_texts (evidence_id,user_id,text,retention_until) VALUES
('40000000-0000-4000-8000-000000000004','00000000-0000-4000-8000-000000000001','Synthetic receipt: Synthetic Cloud Demo Monthly, 39.99 MAD per month.','2027-02-21T08:00:00Z')
ON CONFLICT DO NOTHING;

INSERT INTO subscription_charges (id,user_id,subscription_id,amount,currency,charged_at,billing_cycle,evidence_id) VALUES
('42000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000001',79.9900,'MAD','2026-11-12','MONTHLY','40000000-0000-4000-8000-000000000001')
ON CONFLICT DO NOTHING;

INSERT INTO service_identity_map (id,user_id,service_id,subscription_id,mapping_source,status) VALUES
('52000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','com.synthetic.stream','30000000-0000-4000-8000-000000000001','USER_CONFIRMED','ACTIVE')
ON CONFLICT DO NOTHING;

INSERT INTO questionnaire_responses (id,user_id,subscription_id,importance,satisfaction,affordability,replaceability,purpose,notes,questionnaire_version) VALUES
('61000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000001',3,4,'MANAGEABLE','EASY','PERSONAL','Synthetic answers.','questionnaire-fixture-v1')
ON CONFLICT DO NOTHING;

INSERT INTO analysis_runs (id,user_id,request_id,as_of,time_zone,run_status,component_versions,created_at,completed_at) VALUES
('62000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','synthetic-analysis-001','2026-11-20T12:00:00Z','Africa/Casablanca','COMPLETED','{"financial":"fixture-1","usage":"fixture-1","monitoring":"fixture-1"}','2026-11-20T12:00:00Z','2026-11-20T12:00:01Z')
ON CONFLICT DO NOTHING;
INSERT INTO analysis_results (id,user_id,analysis_run_id,subscription_id,component,structured_result_json,completeness) VALUES
('63000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','62000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000001','FINANCIAL','{"monthly_equivalent":"79.99","currency":"MAD"}','COMPLETE'),
('63000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000001','62000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000001','USAGE','{"coverage":"PARTIAL","active_days":1}','PARTIAL'),
('63000000-0000-4000-8000-000000000003','00000000-0000-4000-8000-000000000001','62000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000002','FINANCIAL','{"monthly_equivalent":"74.96","currency":"MAD"}','COMPLETE')
ON CONFLICT DO NOTHING;

-- One provisional label (usage partial) and one INSUFFICIENT_EVIDENCE: never a forced low label.
INSERT INTO value_assessments (id,user_id,subscription_id,analysis_run_id,questionnaire_response_id,level,evidence_quality,usage_missing,policy_version,reasons_json,assessed_at) VALUES
('7a000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000001','62000000-0000-4000-8000-000000000001','61000000-0000-4000-8000-000000000001','MODERATE','PARTIAL',false,'value-v1','["LOW_OBSERVED_USAGE","COVERAGE_PARTIAL"]','2026-11-20T12:00:02Z'),
('7a000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000002','62000000-0000-4000-8000-000000000001',NULL,'INSUFFICIENT_EVIDENCE','INSUFFICIENT',true,'value-v1','["NO_USAGE","NO_QUESTIONNAIRE"]','2026-11-20T12:00:02Z')
ON CONFLICT DO NOTHING;

INSERT INTO agent_runs (id,user_id,agent_role,request_id,model_id,prompt_version,agent_version,status,
                        subscription_id,analysis_run_id,assessment_id,input_ref,output_ref,input_evidence_id) VALUES
('c0000000-0000-4000-8000-000000000004','00000000-0000-4000-8000-000000000001','RECOMMENDATION','synthetic-req-004',
 'openai/gpt-oss-120b','recommendation-prompt-fixture-v1','recommendation-agent-fixture-v1','SUCCEEDED',
 '30000000-0000-4000-8000-000000000001','62000000-0000-4000-8000-000000000001','7a000000-0000-4000-8000-000000000001',
 'fixture://synthetic/recommendation-input-004','fixture://synthetic/recommendation-output-004',NULL),
('c0000000-0000-4000-8000-000000000005','00000000-0000-4000-8000-000000000001','DISCOVERY','synthetic-req-005',
 'openai/gpt-oss-120b','discovery-prompt-fixture-v1','discovery-agent-fixture-v1','SUCCEEDED',NULL,NULL,NULL,
 'fixture://synthetic/discovery-input-005','fixture://synthetic/discovery-output-005','40000000-0000-4000-8000-000000000004'),
('c0000000-0000-4000-8000-000000000006','00000000-0000-4000-8000-000000000001','RECOMMENDATION','synthetic-req-006',
 'openai/gpt-oss-120b','recommendation-prompt-fixture-v1','recommendation-agent-fixture-v1','FALLBACK_USED',
 '30000000-0000-4000-8000-000000000002','62000000-0000-4000-8000-000000000001','7a000000-0000-4000-8000-000000000002',
 'fixture://synthetic/recommendation-input-006','fixture://synthetic/recommendation-output-006',NULL)
ON CONFLICT DO NOTHING;

INSERT INTO recommendations (id,user_id,subscription_id,assessment_id,action,explanation,reason_codes,evidence_refs,requires_user_approval,model_version,prompt_version,policy_version,status,agent_run_id) VALUES
('80000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000001','7a000000-0000-4000-8000-000000000001','REVIEW','Synthetic fixture: review this plan; usage was observed on one device only.','["LOW_OBSERVED_USAGE","COVERAGE_PARTIAL"]','["40000000-0000-4000-8000-000000000001"]',true,'openai/gpt-oss-120b','recommendation-prompt-fixture-v1','value-v1','PRESENTED','c0000000-0000-4000-8000-000000000004'),
('80000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000002','7a000000-0000-4000-8000-000000000002','KEEP','Synthetic fixture: not enough evidence yet; deterministic template, no model used.','["INSUFFICIENT_EVIDENCE"]','["40000000-0000-4000-8000-000000000002"]',true,NULL,NULL,'value-v1','DRAFT','c0000000-0000-4000-8000-000000000006')
ON CONFLICT DO NOTHING;

INSERT INTO recommendation_sources (user_id,recommendation_id,evidence_id) VALUES
('00000000-0000-4000-8000-000000000001','80000000-0000-4000-8000-000000000001','40000000-0000-4000-8000-000000000001'),
('00000000-0000-4000-8000-000000000001','80000000-0000-4000-8000-000000000002','40000000-0000-4000-8000-000000000002')
ON CONFLICT DO NOTHING;

INSERT INTO action_approvals (id,user_id,action_type,subscription_id,recommendation_id,status,created_at,decided_at,approval_at) VALUES
('b0000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000001','CANCEL_SUBSCRIPTION_GUIDANCE',
 '30000000-0000-4000-8000-000000000001','80000000-0000-4000-8000-000000000001','APPROVED',
 '2026-11-20T14:00:00Z','2026-11-20T14:01:00Z','2026-11-20T14:01:00Z')
ON CONFLICT DO NOTHING;

INSERT INTO recommendation_feedback (id,user_id,recommendation_id,helpfulness,corrected_value_level,user_reported_action,comments) VALUES
('81000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','80000000-0000-4000-8000-000000000001',4,NULL,'REVIEWED','Synthetic feedback fixture.')
ON CONFLICT DO NOTHING;

INSERT INTO reminders (id,user_id,subscription_id,kind,target_date,lead_days,due_at,state) VALUES
('a1000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000001','RENEWAL','2026-12-15',3,'2026-12-12T09:00:00Z','SCHEDULED')
ON CONFLICT DO NOTHING;

INSERT INTO email_scan_runs (id,user_id,connection_id,trigger,cursor_before,cursor_after,status,messages_seen,started_at,completed_at) VALUES
('e0000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','12000000-0000-4000-8000-000000000001','INITIAL',NULL,'synthetic-cursor-1','COMPLETED',2,'2026-11-20T11:00:00Z','2026-11-20T11:00:05Z')
ON CONFLICT DO NOTHING;
INSERT INTO email_message_refs (id,user_id,connection_id,scan_run_id,provider_message_id,received_at,content_sha256,processed_at,outcome) VALUES
('e1000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','12000000-0000-4000-8000-000000000001','e0000000-0000-4000-8000-000000000001','synthetic:msg-001','2026-11-12T09:59:00Z',NULL,'2026-11-20T11:00:03Z','CANDIDATE_CREATED'),
('e1000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000001','12000000-0000-4000-8000-000000000001','e0000000-0000-4000-8000-000000000001','synthetic:msg-002','2026-11-15T09:00:00Z',NULL,'2026-11-20T11:00:04Z','NOT_BILLING')
ON CONFLICT DO NOTHING;

INSERT INTO discovery_candidates (id,user_id,evidence_id,message_ref_id,proposed_fields_json,unknown_fields,quality,extraction_version,model_id,review_status,reviewed_at,subscription_id,agent_run_id) VALUES
('e2000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001',NULL,'e1000000-0000-4000-8000-000000000001','{"merchant":"Synthetic Stream","plan":"Demo Monthly","amount":"79.99","currency":"MAD","billing_cycle":"MONTHLY","renewal_date":"2026-12-15"}','[]','COMPLETE','extractor-fixture-v1','openai/gpt-oss-120b','CONFIRMED','2026-11-20T11:30:00Z','30000000-0000-4000-8000-000000000001','c0000000-0000-4000-8000-000000000001'),
('e2000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000001','40000000-0000-4000-8000-000000000004',NULL,'{"merchant":"Synthetic Cloud","plan":"Demo Monthly","amount":"39.99","currency":"MAD","billing_cycle":"MONTHLY"}','["renewal_date"]','PARTIAL','extractor-fixture-v1','openai/gpt-oss-120b','PENDING_USER_REVIEW',NULL,NULL,'c0000000-0000-4000-8000-000000000005')
ON CONFLICT DO NOTHING;

INSERT INTO chat_sessions (id,user_id,last_message_at,retention_until) VALUES
('f0000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','2026-11-20T13:00:02Z','2027-02-20T13:00:00Z')
ON CONFLICT DO NOTHING;
INSERT INTO chat_messages (id,user_id,session_id,role,content_ref,tool_names_json,agent_run_id,created_at) VALUES
('f1000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','f0000000-0000-4000-8000-000000000001','USER','chat_message_contents:f1000000-0000-4000-8000-000000000001','[]',NULL,'2026-11-20T13:00:00Z'),
('f1000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000001','f0000000-0000-4000-8000-000000000001','ASSISTANT','chat_message_contents:f1000000-0000-4000-8000-000000000002','["get_value_assessment"]','c0000000-0000-4000-8000-000000000003','2026-11-20T13:00:02Z')
ON CONFLICT DO NOTHING;
INSERT INTO chat_message_contents (user_id,message_id,content,retention_until,created_at) VALUES
('00000000-0000-4000-8000-000000000001','f1000000-0000-4000-8000-000000000001','Synthetic question: should I keep Synthetic Stream?','2027-02-20T13:00:00Z','2026-11-20T13:00:00Z'),
('00000000-0000-4000-8000-000000000001','f1000000-0000-4000-8000-000000000002','Synthetic answer citing the stored MODERATE assessment.','2027-02-20T13:00:00Z','2026-11-20T13:00:02Z')
ON CONFLICT DO NOTHING;
INSERT INTO chat_message_sources (user_id,message_id,assessment_id) VALUES
('00000000-0000-4000-8000-000000000001','f1000000-0000-4000-8000-000000000002','7a000000-0000-4000-8000-000000000001')
ON CONFLICT DO NOTHING;

COMMIT;
