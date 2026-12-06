package com.fortis.usage;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import com.fortis.common.ai.AiServiceHttp;
import com.fortis.common.ai.AiServiceException;
@Component
public class HttpUsageClient implements UsageClient {
    private final AiServiceHttp http;
    public HttpUsageClient(@Value("${fortis.ai.base-url}") String base,
            @Value("${fortis.ai.service-token:}") String token,
            @Value("${fortis.ai.timeout:PT30S}") Duration timeout) {
        http=new AiServiceHttp(base,token,timeout);
    }
    @Override @SuppressWarnings("unchecked")
    public Map<String,Object> summarize(Map<String,Object> request) {
        Map<String,Object> response=http.post("/v1/usage/summarize",request,Map.class);
        if(!"ai-api-v1".equals(response.get("schema_version"))
                || !request.get("request_id").equals(response.get("request_id"))
                || !(response.get("services") instanceof java.util.List<?>)) throw new AiServiceException("AI_BAD_RESPONSE");
        return response;
    }
}
