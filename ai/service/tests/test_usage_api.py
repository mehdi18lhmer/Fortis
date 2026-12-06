from fastapi.testclient import TestClient
from fortis_ai.api.app import create_app


def test_usage_summary_keeps_missing_distinct_from_measured_zero(monkeypatch):
    monkeypatch.setenv('FORTIS_AI_SERVICE_TOKEN', 'usage-test')
    client = TestClient(create_app())
    body = {'schema_version':'ai-api-v1','request_id':'usage-1','start':'2026-12-01','end':'2026-12-02',
            'time_zone':'UTC','service_ids':['com.test.music'], 'devices':[
                {'device_id':'phone-1','service_id':'com.test.music','time_zone':'UTC',
                 'monitoring_started_on':'2026-12-01','synced_through':'2026-12-02','revoked_on':None}],
            'rows':[{'event_id':'event-1','device_id':'phone-1','service_id':'com.test.music',
                     'day':'2026-12-01','time_zone':'UTC','observed_seconds':0,'day_coverage':'FULL_DAY'}]}
    r = client.post('/v1/usage/summarize',json=body,headers={'X-Fortis-Service-Token':'usage-test'})
    assert r.status_code == 200
    device=r.json()['services'][0]['devices'][0]
    assert device['verified_zero_days'] == 1
    assert device['missing_days'] == 1
    assert device['observed_seconds_total'] == 0
    body['rows']=[]
    r=client.post('/v1/usage/summarize',json=body,headers={'X-Fortis-Service-Token':'usage-test'})
    assert r.status_code==200
    assert r.json()['services'][0]['devices'][0]['observed_seconds_total'] is None


def test_usage_summary_requires_private_auth(monkeypatch):
    monkeypatch.setenv('FORTIS_AI_SERVICE_TOKEN','usage-test')
    assert TestClient(create_app()).post('/v1/usage/summarize',json={}).status_code==401


def payload():
    return {'schema_version':'ai-api-v1','request_id':'usage-cases','start':'2026-12-01','end':'2026-12-02',
            'time_zone':'UTC','service_ids':['com.test.music'], 'devices':[
                {'device_id':'phone-1','service_id':'com.test.music','time_zone':'UTC',
                 'monitoring_started_on':'2026-12-01','synced_through':'2026-12-02','revoked_on':None}],
            'rows':[{'event_id':'event-1','device_id':'phone-1','service_id':'com.test.music',
                     'day':'2026-12-01','time_zone':'UTC','observed_seconds':0,'day_coverage':'PARTIAL_DAY'}]}


def test_partial_zero_is_not_verified_zero_and_overlapping_devices_are_not_summed(monkeypatch):
    monkeypatch.setenv('FORTIS_AI_SERVICE_TOKEN','usage-test')
    client=TestClient(create_app())
    body=payload()
    r=client.post('/v1/usage/summarize',json=body,headers={'X-Fortis-Service-Token':'usage-test'})
    assert r.status_code == 200
    d=r.json()['services'][0]['devices'][0]
    assert d['verified_zero_days']==0 and d['partial_zero_days']==1
    body['devices'].append({**body['devices'][0],'device_id':'phone-2'})
    body['rows']=[{**body['rows'][0],'observed_seconds':100},
                  {**body['rows'][0],'event_id':'event-2','device_id':'phone-2','observed_seconds':100}]
    r=client.post('/v1/usage/summarize',json=body,headers={'X-Fortis-Service-Token':'usage-test'})
    assert r.status_code==200
    cross=r.json()['services'][0]['cross_device']
    assert cross['total_is_exact'] is False and cross['exact_seconds'] is None
    assert cross['lower_bound_seconds']==100 and cross['upper_bound_seconds']==200


def test_invalid_data_and_revoked_sources(monkeypatch):
    monkeypatch.setenv('FORTIS_AI_SERVICE_TOKEN','usage-test')
    client=TestClient(create_app())
    body=payload()
    body['devices'][0]['revoked_on']='2026-12-02'
    r=client.post('/v1/usage/summarize',json=body,headers={'X-Fortis-Service-Token':'usage-test'})
    assert r.status_code==200
    assert r.json()['services'][0]['coverage_state']=='REVOKED'
    body['rows'][0]['day']='2026-12-02'
    assert client.post('/v1/usage/summarize',json=body,headers={'X-Fortis-Service-Token':'usage-test'}).status_code==422
    body=payload()
    body['rows'][0]['observed_seconds']=False
    assert client.post('/v1/usage/summarize',json=body,headers={'X-Fortis-Service-Token':'usage-test'}).status_code==422
    body=payload()
    body['start']='2026-12-03'
    assert client.post('/v1/usage/summarize',json=body,headers={'X-Fortis-Service-Token':'usage-test'}).status_code==422


def test_backend_time_zone_contract_matches_the_pinned_analyzer_database():
    from pathlib import Path
    import re
    from fortis_ai.schemas.time_zones import available_time_zones, time_zone_database_version
    path=Path(__file__).resolve().parents[3] / 'backend/core/src/main/resources/usage/time-zones.txt'
    lines=path.read_text().splitlines()
    assert time_zone_database_version() in lines[0]
    pattern=re.compile(r'UTC|[A-Z][A-Za-z]*(?:_[A-Za-z]+)*(?:/[A-Za-z0-9]+(?:[_+-][A-Za-z0-9]+)*){1,2}')
    assert set(lines[1:]) == {z for z in available_time_zones() if pattern.fullmatch(z)}


def test_account_overview_handles_different_sync_days_for_selected_apps(monkeypatch):
    monkeypatch.setenv('FORTIS_AI_SERVICE_TOKEN','usage-test')
    body=payload()
    body['service_ids'].append('com.test.video')
    body['devices'].append({**body['devices'][0], 'service_id':'com.test.video','synced_through':'2026-12-01'})
    body['rows'][0]['day']='2026-12-02'
    body['rows'].append({**body['rows'][0],'event_id':'video-1','service_id':'com.test.video','day':'2026-12-01'})
    r=TestClient(create_app()).post('/v1/usage/summarize',json=body,headers={'X-Fortis-Service-Token':'usage-test'})
    assert r.status_code==200
    assert len(r.json()['services'])==2
    video=next(s for s in r.json()['services'] if s['service_id']=='com.test.video')['devices'][0]
    assert video['missing_days']==1
    assert video['verified_zero_days']==0
    assert video['partial_zero_days']==1
