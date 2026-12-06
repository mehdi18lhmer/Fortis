package com.fortis.usage;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import com.fortis.common.ai.AiServiceHttp;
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
        UsageSummaryValidation.validate(response,request);
        return response;
    }
}
