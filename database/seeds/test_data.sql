-- SYNTHETIC TEST FIXTURES ONLY. Never use these rows as real users, prices, labels, or model results.
-- ON CONFLICT DO NOTHING makes reruns safe and leaves any existing row unchanged.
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

INSERT INTO subscription_features (id,user_id,subscription_id,window_start,window_end,monthly_equivalent_price,monthly_usage_hours,weekly_usage,usage_frequency,price_change_indicator,interest_relevance_score,subscription_duration,feature_json,missingness_mask,coverage,feature_version,evidence_refs) VALUES
('60000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000001','2026-10-20','2026-11-19',79.990000,8.5000,2.0000,9,'UNCHANGED',0.7000,180,'{"fixture":true}','{"monthly_usage_hours":false}','PARTIAL','features-fixture-v1','["40000000-0000-4000-8000-000000000001"]'),
('60000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000002','2026-10-20','2026-11-19',74.958333,NULL,NULL,NULL,'UNKNOWN',0.3000,60,'{"fixture":true}','{"monthly_usage_hours":true,"weekly_usage":true,"usage_frequency":true}','NONE_CONNECTED','features-fixture-v1','["40000000-0000-4000-8000-000000000002"]'),
('60000000-0000-4000-8000-000000000003','00000000-0000-4000-8000-000000000002','30000000-0000-4000-8000-000000000003','2026-10-01','2026-10-31',52.675000,NULL,NULL,NULL,'UNKNOWN',NULL,NULL,'{"fixture":true}','{"monthly_usage_hours":true,"weekly_usage":true,"usage_frequency":true}','UNKNOWN','features-fixture-v1','["40000000-0000-4000-8000-000000000003"]')
ON CONFLICT DO NOTHING;

INSERT INTO classification_predictions (
    id, user_id, subscription_id, feature_snapshot_id, model_version,
    prediction_status, predicted_class, scores, coverage, abstention_reason, inferred_at
) VALUES
('70000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000001','60000000-0000-4000-8000-000000000001','synthetic-pipeline-fixture-v1','CLASSIFIED','MODERATE_VALUE_USAGE','{"HIGH_VALUE_USAGE":0.2,"MODERATE_VALUE_USAGE":0.6,"LOW_VALUE_USAGE":0.2}','PARTIAL',NULL,'2026-11-20T12:30:00Z'),
('70000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000002','60000000-0000-4000-8000-000000000002','synthetic-pipeline-fixture-v1','ABSTAINED',NULL,NULL,'NONE_CONNECTED','INSUFFICIENT_USAGE_COVERAGE','2026-11-20T12:31:00Z')
ON CONFLICT DO NOTHING;

INSERT INTO recommendations (id,user_id,subscription_id,feature_snapshot_id,prediction_id,type,rationale,evidence_refs,status) VALUES
('80000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000001','60000000-0000-4000-8000-000000000001','70000000-0000-4000-8000-000000000001','REVIEW','Synthetic fixture: review activity and price with partial device coverage.','["40000000-0000-4000-8000-000000000001"]','PRESENTED'),
('80000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000002','60000000-0000-4000-8000-000000000002','70000000-0000-4000-8000-000000000002','OTHER','Synthetic fixture: insufficient usage coverage; no class assigned.','["40000000-0000-4000-8000-000000000002"]','DRAFT')
ON CONFLICT DO NOTHING;

INSERT INTO recommendation_feedback (id,user_id,recommendation_id,helpfulness,corrected_class,user_reported_action,comments) VALUES
('81000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','80000000-0000-4000-8000-000000000001',4,NULL,'REVIEWED','Synthetic feedback fixture.')
ON CONFLICT DO NOTHING;

INSERT INTO service_catalog (id,merchant_id,category,supported_regions,descriptions,source,verified_at,availability_status) VALUES
('90000000-0000-4000-8000-000000000001','20000000-0000-4000-8000-000000000002','Productivity','["MA"]','{"en":"Synthetic catalog entry"}','synthetic-fixture', '2026-11-01T00:00:00Z','AVAILABLE')
ON CONFLICT DO NOTHING;
INSERT INTO service_prices (id,service_id,plan_id,amount,currency,billing_cycle,region,source_ref,verified_at) VALUES
('91000000-0000-4000-8000-000000000001','90000000-0000-4000-8000-000000000001','demo-monthly',39.9900,'MAD','MONTHLY','MA','fixture://synthetic/price-001','2026-11-01T00:00:00Z')
ON CONFLICT DO NOTHING;

INSERT INTO notifications (id,user_id,type,due_at,dedup_key,delivery_status,payload) VALUES
('a0000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','RENEWAL','2026-12-08T09:00:00Z','synthetic-renewal-001','PENDING','{"fixture":true}')
ON CONFLICT DO NOTHING;
INSERT INTO action_approvals (id,user_id,action_type,target_id,status) VALUES
('b0000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','CANCEL_SUBSCRIPTION_GUIDANCE','30000000-0000-4000-8000-000000000001','PENDING')
ON CONFLICT DO NOTHING;
INSERT INTO agent_runs (id,user_id,task_type,model_version,input_ref,result_status,duration_ms,audit_ref) VALUES
('c0000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000001','CLASSIFICATION','synthetic-pipeline-fixture-v1','fixture://synthetic/input-001','SUCCEEDED',18,'fixture://synthetic/audit-001')
ON CONFLICT DO NOTHING;
INSERT INTO outbox_events (id,idempotency_key,event_type,aggregate_id,payload) VALUES
('d0000000-0000-4000-8000-000000000001','synthetic-fixture-created-001','SyntheticFixtureCreated','30000000-0000-4000-8000-000000000001','{"fixture":true,"source":"test_data.sql"}')
ON CONFLICT DO NOTHING;

COMMIT;
