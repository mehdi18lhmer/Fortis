"""Private, versioned boundary around the existing deterministic Usage Analyzer."""
from datetime import date
from dataclasses import asdict
from enum import Enum
from fractions import Fraction
from typing import Literal
from pydantic import BaseModel, ConfigDict, Field
from fortis_ai.schemas.usage import DailyUsageSummary, SourceCoverage, ObservationWindow, UsageSource, DayCoverage
from fortis_ai.analyzers.usage import analyze_usage

class UsageRow(BaseModel):
    model_config = ConfigDict(extra='forbid')
    event_id: str = Field(pattern=r'^[A-Za-z0-9._:-]{1,128}$')
    device_id: str = Field(pattern=r'^[A-Za-z0-9._:-]{1,128}$')
    service_id: str = Field(pattern=r'^[A-Za-z0-9._:-]{1,128}$')
    day: date
    time_zone: str = Field(max_length=64)
    observed_seconds: int = Field(ge=0, le=86400, strict=True)
    day_coverage: Literal['FULL_DAY','PARTIAL_DAY']

class UsageDevice(BaseModel):
    model_config = ConfigDict(extra='forbid')
    device_id: str = Field(pattern=r'^[A-Za-z0-9._:-]{1,128}$')
    service_id: str = Field(pattern=r'^[A-Za-z0-9._:-]{1,128}$')
    time_zone: str = Field(max_length=64)
    monitoring_started_on: date
    synced_through: date | None = None
    revoked_on: date | None = None

class UsageRequest(BaseModel):
    model_config = ConfigDict(extra='forbid')
    schema_version: Literal['ai-api-v1']
    request_id: str = Field(min_length=1,max_length=100)
    start: date
    end: date
    time_zone: str = Field(max_length=64)
    service_ids: list[str] = Field(max_length=2000)
    devices: list[UsageDevice] = Field(max_length=2000)
    rows: list[UsageRow] = Field(max_length=60000)


def _wire(value):
    if isinstance(value, dict):
        return {k:_wire(v) for k,v in value.items()}
    if isinstance(value, (tuple,list)):
        return [_wire(v) for v in value]
    if isinstance(value, Fraction):
        return {'numerator':value.numerator,'denominator':value.denominator}
    if isinstance(value, Enum):
        return value.value
    return value


def summarize(request: UsageRequest) -> dict:
    # SourceCoverage is keyed by device, so merge explicitly selected apps for each device.
    devices = {}
    for d in request.devices:
        prior=devices.get(d.device_id)
        metadata=(d.time_zone,d.monitoring_started_on,d.synced_through,d.revoked_on)
        if prior and prior[0] != metadata:
            # A later accepted app row establishes a device sync point; absent app rows stay missing, never zero.
            if prior[0][:2] != metadata[:2] or prior[0][3] != metadata[3]:
                raise ValueError('Inconsistent device metadata')
            sync = max((day for day in (prior[0][2],d.synced_through) if day is not None), default=None)
            metadata=(*metadata[:2],sync,metadata[3])
        devices[d.device_id]=(metadata, (prior[1] if prior else set()) | {d.service_id})
    coverage=[SourceCoverage(UsageSource.ANDROID_USAGE_STATS,device,meta[0],frozenset(apps),meta[1],meta[2],meta[3])
              for device,(meta,apps) in devices.items()]
    rows=[DailyUsageSummary(r.event_id,UsageSource.ANDROID_USAGE_STATS,r.device_id,r.service_id,r.day,r.time_zone,
                           r.observed_seconds,DayCoverage(r.day_coverage)) for r in request.rows]
    report=analyze_usage(rows,coverage,ObservationWindow(request.start,request.end,request.time_zone),service_ids=request.service_ids)
    return {'schema_version':'ai-api-v1','request_id':request.request_id,**_wire(asdict(report))}
