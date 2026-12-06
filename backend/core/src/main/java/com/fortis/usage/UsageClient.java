package com.fortis.usage;
import java.util.Map;
public interface UsageClient {
    Map<String,Object> summarize(Map<String,Object> request);
}
